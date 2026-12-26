import type { Readable } from 'node:stream';
import { CONTRACT_LEVELS, validateMessage, welcomeLevel } from '@manga-happiness/runtime-protocol';
import type {
  ContractLevel,
  OperationCommand,
  RunnerDownMessage,
  RunnerSettings,
  RunnerUpMessage,
} from '@manga-happiness/runtime-protocol';
import { sourceContractSupport } from '@manga-happiness/extractor-sdk';
import { FrameDecoder } from './frame-decoder.js';
import { BackendRelay } from '../../infrastructure/relay/backend-relay.js';
import type { ProtocolOutput } from './protocol-output.js';
import { Runner } from '../runner.js';
import type { RunnerOptions } from '../runner-options.js';
import type { ImageChunkSource } from '../../application/models/image-chunk-source.js';
import { publicError } from '../../domain/services/public-error.js';

interface StreamControl {
  paused: boolean;
  resumed?: () => void;
}

/**
 * The runner side of the private channel: handshake, dispatch of backend messages, heartbeat and
 * image chunks with pause/resume. The end of stdin ends the generation.
 */
export class StdioHost {
  private readonly decoder = new FrameDecoder();
  private runner?: Runner;
  private level?: ContractLevel;
  private settings?: RunnerSettings;
  private streams = new Map<string, StreamControl>();
  private heartbeat?: ReturnType<typeof setInterval>;
  private ended = false;
  private readonly relay = new BackendRelay((message) => this.send(message));

  constructor(
    private readonly options: {
      input: Readable;
      output: ProtocolOutput;
      version: string;
      sdkVersion?: string;
      runner: Omit<RunnerOptions, 'events' | 'images' | 'workers' | 'packagesRoot'>;
      /** Creates the generation's runner; tests replace it. */
      create?: (options: RunnerOptions) => Runner;
      exit: (code: number) => void;
    },
  ) {}

  start(): void {
    this.options.input.on('data', (data: Buffer) => this.receive(data));
    this.options.input.on('end', () => void this.end(0));
    this.options.input.on('error', () => void this.end(1));
    this.send({
      t: 'hello',
      role: 'runner',
      version: this.options.version,
      contract: [...CONTRACT_LEVELS],
      manifestVersions: [...sourceContractSupport.manifestVersions],
      ...(this.options.sdkVersion ? { sdkVersion: this.options.sdkVersion } : {}),
    });
  }

  private receive(data: Buffer): void {
    let frames: unknown[];

    try {
      frames = this.decoder.push(data);
    } catch {
      this.options.runner.log('Backend frame outside the protocol format; ending the generation');
      void this.end(1);

      return;
    }

    for (const frame of frames) {
      this.dispatch(frame);
    }
  }

  private dispatch(frame: unknown): void {
    let message: RunnerDownMessage;

    try {
      message = validateMessage<RunnerDownMessage>(this.level ?? welcomeLevel(frame), 'runner', 'down', frame);
    } catch {
      this.options.runner.log('Backend message outside the agreed contract was refused');

      if (!this.level) {
        void this.end(1);

        return;
      }

      this.refuse(frame);

      return;
    }

    if (!this.level) {
      if (message.t !== 'welcome') {
        this.options.runner.log('Backend message before the handshake; ending the generation');
        void this.end(1);

        return;
      }

      this.welcome(message);

      return;
    }

    switch (message.t) {
      case 'submit':
        void this.submit(message);
        break;
      case 'cancel':
        this.runner?.cancel(message.op);
        break;
      case 'cancel-intervention':
        this.runner?.cancelIntervention(message.interventionId);
        break;
      case 'pause':
        this.pause(message.op);
        break;
      case 'resume':
        this.resume(message.op);
        break;
      case 'request':
        void this.runner!.request(message).then(
          (data) => this.send({ t: 'reply', rid: message.rid, of: message.of, data }),
          (error: unknown) => this.send({ t: 'error', rid: message.rid, error: publicError(error) }),
        );
        break;
      default:
        if (!this.relay.receive(message)) {
          this.options.runner.log(`Unsupported backend message ${message.t}`);
        }
    }
  }

  /** A request of an unknown type still gets a structured error when it can be correlated. */
  private refuse(frame: unknown): void {
    const rid = (frame as { rid?: unknown } | null)?.rid;

    if (typeof rid === 'number' && Number.isSafeInteger(rid) && rid > 0) {
      this.send({ t: 'error', rid, error: { code: 'UNKNOWN_MESSAGE', message: 'Message is outside the contract', retryable: false } });
    }
  }

  private welcome(message: Extract<RunnerDownMessage, { t: 'welcome' }>): void {
    this.level = message.level;
    this.relay.level = message.level;
    this.settings = message.settings;
    const create = this.options.create ?? ((options: RunnerOptions) => new Runner(options));

    this.runner = create({
      ...this.options.runner,
      // A development runner in a container sees the store at its own mount point.
      packagesRoot: process.env.MANGA_PACKAGES_ROOT ?? message.packagesRoot,
      workers: message.settings.workers,
      level: message.level,
      ...(message.settings.userAgent ? { userAgent: message.settings.userAgent } : {}),
      ...(message.settings.pageDeliverySources ? { pageDeliverySources: message.settings.pageDeliverySources } : {}),
      relay: this.relay,
      events: { publish: (event) => this.send(event) },
      images: { stream: (operationId, interactive, next, signal) => this.stream(operationId, interactive, next, signal) },
    });
    this.heartbeat = setInterval(() => this.beat(), message.settings.heartbeatMs);
    this.send({ t: 'ready' });
    this.beat();
  }

  private beat(): void {
    this.send({
      t: 'heartbeat',
      at: Date.now(),
      rss: process.memoryUsage.rss(),
      operations: this.runner?.activeOperations ?? 0,
    });
  }

  private async submit(command: OperationCommand): Promise<void> {
    try {
      await this.runner!.submit(command);
    } catch (error) {
      const now = Date.now();

      // An admission refused before a record exists still answers with the operation identity.
      this.send({
        t: 'operation',
        operation: {
          operationId: command.operationId,
          sourceId: command.sourceId,
          sourceRevision: command.sourceRevision,
          method: command.method,
          ...(command.method === 'upstream-identity' && command.input.mode === 'offline'
            ? {}
            : { sessionId: command.sessionId ?? 'unbound', generation: command.generation ?? 1 }),
          revision: 1,
          state: 'FAILED',
          startedAt: now,
          updatedAt: now,
          expiresAt: now,
          error: publicError(error),
        },
      });
    }
  }

  private async stream(operationId: string, interactive: boolean, next: ImageChunkSource, signal: AbortSignal): Promise<number> {
    const control: StreamControl = { paused: false };
    const maximum = this.settings!.maxChunkBytes;
    let bytes = 0;

    this.streams.set(operationId, control);

    try {
      for (;;) {
        signal.throwIfAborted();

        if (control.paused) {
          await new Promise<void>((resolve) => {
            control.resumed = resolve;
            signal.addEventListener('abort', () => resolve(), { once: true });
          });
          continue;
        }

        const chunk = await next();

        if (!chunk) {
          break;
        }

        for (let offset = 0; offset < chunk.byteLength; offset += maximum) {
          signal.throwIfAborted();
          const part = chunk.subarray(offset, offset + maximum);

          await this.options.output.write(
            interactive ? 'interactive' : 'background',
            { t: 'chunk', op: operationId, n: part.byteLength },
            part,
          );
          bytes += part.byteLength;
        }
      }

      await this.options.output.write(interactive ? 'interactive' : 'background', { t: 'stream-end', op: operationId, bytes });

      return bytes;
    } finally {
      this.streams.delete(operationId);
    }
  }

  private pause(operationId: string): void {
    const control = this.streams.get(operationId);

    if (control) {
      control.paused = true;
    }
  }

  private resume(operationId: string): void {
    const control = this.streams.get(operationId);

    if (control) {
      control.paused = false;
      control.resumed?.();
      delete control.resumed;
    }
  }

  private send(message: RunnerUpMessage): void {
    if (!this.ended) {
      this.options.output.send(message);
    }
  }

  private async end(code: number): Promise<void> {
    if (this.ended) {
      return;
    }

    this.ended = true;
    clearInterval(this.heartbeat);
    this.relay.fail();

    try {
      await this.runner?.close();
    } catch {
      code = code || 1;
    } finally {
      this.options.exit(code);
    }
  }
}
