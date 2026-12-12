import type { ProcessLogRecord } from '../../application/models/process-log-record.js';
import type { ProcessLog } from '../../application/ports/process-log.js';
import { processLogLine } from './process-log-lines.js';

/** Writes each record as one `ProcessLogLine` per line to [target] (stderr in production). */
export class StreamProcessLog implements ProcessLog {
  constructor(
    private readonly target: (line: string) => void,
    private readonly now: () => Date = () => new Date(),
  ) {}

  write(record: ProcessLogRecord): void {
    this.target(processLogLine(record, this.now()) + '\n');
  }
}
