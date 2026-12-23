import type { Change } from './api';

/** Opens the preview of a change. No screen can save anything directly. */
export type Propose = (title: string, change: Change) => void;

export const byName = <T extends { name: string }>(records: Record<string, T>) =>
  Object.entries(records).sort(([, a], [, b]) => a.name.localeCompare(b.name));
