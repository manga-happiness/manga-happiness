import { Ajv2020 } from 'ajv/dist/2020.js';
import { messages, schemas } from './schemas.js';
import { CONTRACT_LEVELS, FRAME_MAX_BYTES } from './types.js';
import type { ContractLevel, OperationCommand, OperationSnapshot } from './types.js';

export class ProtocolError extends Error {
  constructor(
    readonly code: 'INVALID_PAYLOAD' | 'INCOMPATIBLE_VERSION' | 'UNKNOWN_MESSAGE',
    message: string,
  ) {
    super(message);
    this.name = 'ProtocolError';
  }
}
const ajv = new Ajv2020({ allErrors: true, strict: true });
const validators = new Map(Object.entries(schemas).map(([name, schema]) => [name, ajv.compile(schema)]));

function safeJson(value: unknown, depth = 0, seen = new Set<object>()): void {
  if (depth > 32) {
    throw new ProtocolError('INVALID_PAYLOAD', 'JSON nesting exceeds protocol bounds');
  }

  if (typeof value === 'number' && (!Number.isFinite(value) || (Number.isInteger(value) && !Number.isSafeInteger(value)))) {
    throw new ProtocolError('INVALID_PAYLOAD', 'Unsafe numeric value; source identifiers must be text');
  }

  if (value === null || ['string', 'number', 'boolean'].includes(typeof value)) {
    return;
  }

  if (typeof value !== 'object' || seen.has(value)) {
    throw new ProtocolError('INVALID_PAYLOAD', 'Payload must be plain JSON');
  }

  if (!Array.isArray(value) && ![Object.prototype, null].includes(Object.getPrototypeOf(value))) {
    throw new ProtocolError('INVALID_PAYLOAD', 'Payload must be plain JSON');
  }

  const children = Array.isArray(value) ? value : Object.values(value);

  if (children.length > 10000) {
    throw new ProtocolError('INVALID_PAYLOAD', 'JSON collection exceeds protocol bounds');
  }

  seen.add(value);

  for (const child of children) {
    safeJson(child, depth + 1, seen);
  }

  seen.delete(value);
}

/** Validates [value] against the named schema and returns a detached copy. */
export function validate<T>(name: string, value: unknown): T {
  safeJson(value);

  // An `evaluate` result of up to 1 MiB travels with its envelope, so the bound is the frame's.
  if (new TextEncoder().encode(JSON.stringify(value)).byteLength > FRAME_MAX_BYTES) {
    throw new ProtocolError('INVALID_PAYLOAD', 'Payload exceeds protocol size limit');
  }

  const validator = validators.get(name);

  if (!validator) {
    throw new ProtocolError('INVALID_PAYLOAD', 'Unknown protocol schema');
  }

  if (!validator(value)) {
    throw new ProtocolError('INVALID_PAYLOAD', `Invalid ${name} payload`);
  }

  return structuredClone(value) as T;
}

export type ProcessRole = 'runner' | 'solver';
export type Direction = 'up' | 'down';

/** Name of the schema that declares message type [type], or undefined when the level lacks it. */
export function messageSchema(level: ContractLevel, role: ProcessRole, direction: Direction, type: string): string | undefined {
  const table: Record<string, string> = messages[level][role][direction];

  return Object.hasOwn(table, type) ? table[type] : undefined;
}

/**
 * Validates one JSON frame header by its type tag `t`, in the catalogue of the agreed contract
 * [level]. A type the level does not declare is `UNKNOWN_MESSAGE`.
 */
export function validateMessage<T extends { t: string }>(level: ContractLevel, role: ProcessRole, direction: Direction, value: unknown): T {
  const type = value && typeof value === 'object' && !Array.isArray(value) ? (value as { t?: unknown }).t : undefined;
  const schema = typeof type === 'string' ? messageSchema(level, role, direction, type) : undefined;

  if (!schema) {
    throw new ProtocolError('UNKNOWN_MESSAGE', 'Message type is not declared at the agreed contract level');
  }

  return validate<T>(schema, value);
}

/** The highest level both sides declare, or undefined when they share none. */
export function agreeLevel(offered: readonly string[]): ContractLevel | undefined {
  return [...CONTRACT_LEVELS].reverse().find((level) => offered.includes(level));
}

/** The level a `welcome` names, which the process that receives it validates it by; the first level for any other frame. */
export function welcomeLevel(frame: unknown): ContractLevel {
  const named = frame && typeof frame === 'object' && 't' in frame && frame.t === 'welcome' && 'level' in frame ? frame.level : undefined;

  return CONTRACT_LEVELS.find((level) => level === named) ?? CONTRACT_LEVELS[0];
}

/** Validates a submission by the newest level: frames were already checked against the agreed one. */
export const parseCommand = (value: unknown) =>
  validate<OperationCommand>(messages[CONTRACT_LEVELS[CONTRACT_LEVELS.length - 1]!].runner.down.submit, value);
/** Validates an operation snapshot by the newest level, whose methods include every earlier one. */
export const parseOperation = (value: unknown) => validate<OperationSnapshot>('Operation12', value);

/** Whether [level] is [minimum] or a later level this definition declares; an unknown level is not. */
export function levelAtLeast(level: string, minimum: ContractLevel): boolean {
  const index = (CONTRACT_LEVELS as readonly string[]).indexOf(level);

  return index >= 0 && index >= CONTRACT_LEVELS.indexOf(minimum);
}
