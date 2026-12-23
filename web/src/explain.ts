import type { Check, Result, Step } from './api';

/** Turns the server's trace into plain language. It never changes or second-guesses the decision. */
export type Explanation = {
  reason: string;
  /** Rules everyone must meet. One that is not met blocks access. */
  required: Step[];
  /** Ways to get access. One match is enough. */
  grants: Step[];
};

const quoted = (checks: Check[]) => checks.map((c) => `“${c.name}”`).join(' and ');
export const isUnknown = (c: Check) => c.outcome === 'UNKNOWN_TARGET' || c.outcome === 'UNKNOWN_CONDITION';

export function interpret(name: string, { decision, trace }: Result): Explanation {
  const applicable = trace.filter((c) => c.outcome !== 'NOT_APPLICABLE');
  const required = applicable.filter((c) => c.kind === 'REQUIREMENT');
  const grants = applicable.filter((c) => c.kind === 'GRANT');
  const matching = grants.filter((c) => c.outcome === 'PASSED');
  return {
    reason: decision === 'PERMIT' ? permitted(matching, required) : denied(name, matching, required),
    required,
    grants,
  };
}

function permitted(matching: Check[], required: Check[]): string {
  const waived = required.filter((c) => c.outcome === 'WAIVED');
  // A required rule stops everyone except administrators, so nothing else can explain this.
  const ignored = required.filter((c) => c.outcome === 'FAILED' || isUnknown(c));
  if (ignored.length > 0) return `Administrators can do everything. ${quoted(ignored)} ${ignored.length === 1 ? 'is' : 'are'} not met and would stop anyone else.`;
  if (waived.length > 0) return `Access comes from ${quoted(matching)}. The approved exception goes past ${quoted(waived)}.`;
  const rules = required.length > 0 ? 'Every required rule is met, and access' : 'Access';
  return `${rules} comes from ${quoted(matching)}.`;
}

function denied(name: string, matching: Check[], required: Check[]): string {
  const failed = required.filter((c) => c.outcome === 'FAILED');
  const unknown = required.filter(isUnknown);
  if (failed.length + unknown.length === 0) return `No policy gives ${name} this access.`;

  const parts: string[] = [];
  if (failed.length > 0) parts.push(`${name} does not meet ${quoted(failed)}.`);
  if (unknown.length > 0) parts.push(`Information is missing for ${quoted(unknown)}, so it does not count as met.`);
  if (matching.length > 0) parts.push(`${quoted(matching)} would give access, but a required rule always wins.`);
  else parts.push('No policy gives this access either.');
  return parts.join(' ');
}

export function describe(check: Check): { symbol: string; text: string; tone: 'good' | 'bad' | 'unknown' | 'neutral' } {
  if (isUnknown(check)) return { symbol: '?', text: 'Information missing', tone: 'unknown' };
  if (check.outcome === 'WAIVED') return { symbol: '!', text: 'Not met, exception', tone: 'unknown' };
  if (check.outcome === 'PASSED') return { symbol: '✓', text: check.kind === 'GRANT' ? 'Matches' : 'Met', tone: 'good' };
  if (check.outcome === 'FAILED')
    return check.kind === 'GRANT'
      ? { symbol: '–', text: 'Does not match', tone: 'neutral' }
      : { symbol: '✕', text: 'Not met', tone: 'bad' };
  return { symbol: '–', text: 'Not checked', tone: 'neutral' };
}
