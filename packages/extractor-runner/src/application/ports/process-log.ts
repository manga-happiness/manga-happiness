import type { ProcessLogRecord } from '../models/process-log-record.js';

/** Where the process writes its log records; never the protocol descriptor. */
export interface ProcessLog {
  write(record: ProcessLogRecord): void;
}
