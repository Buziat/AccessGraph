import { expect, test } from 'vitest';
import type { Outcome, Step } from './api';
import { describe, interpret } from './explain';

const requirement = (name: string, outcome: Outcome): Step => ({ name, kind: 'REQUIREMENT', outcome, missing: [] });
const grant = (name: string, outcome: Outcome): Step => ({ name, kind: 'GRANT', outcome, missing: [] });

test('a permitted request names what gave access', () => {
  const result = interpret('Sally', {
    decision: 'PERMIT',
    trace: [requirement('Training', 'PASSED'), requirement('Budgets', 'NOT_APPLICABLE'), grant('Project', 'PASSED'), grant('Manager', 'FAILED')],
  });
  expect(result.reason).toBe('Every required rule is met, and access comes from “Project”.');
  expect(result.required.map((c) => c.name)).toEqual(['Training']);
  expect(result.grants.map((c) => c.name)).toEqual(['Project', 'Manager']);
});

test('a matching grant does not hide the rule that blocks it', () => {
  const { reason } = interpret('Sally', {
    decision: 'DENY',
    trace: [requirement('Budgets', 'FAILED'), grant('Project', 'PASSED')],
  });
  expect(reason).toBe('Sally does not meet “Budgets”. “Project” would give access, but a required rule always wins.');
});

test('missing information is not reported as a failure', () => {
  const { reason } = interpret('Henry', {
    decision: 'DENY',
    trace: [requirement('Training', 'UNKNOWN_CONDITION'), requirement('Budgets', 'FAILED'), grant('Project', 'FAILED')],
  });
  expect(reason).toBe(
    'Henry does not meet “Budgets”. Information is missing for “Training”, so it does not count as met. No policy gives this access either.',
  );
  expect(describe(requirement('Training', 'UNKNOWN_CONDITION')).text).toBe('Information missing');
});

test('a request that nothing allows is denied by default', () => {
  const { reason } = interpret('Omar', {
    decision: 'DENY',
    trace: [requirement('Training', 'PASSED'), grant('Project', 'FAILED')],
  });
  expect(reason).toBe('No policy gives Omar this access.');
});

test('an exception never makes a rule look met', () => {
  const waived = requirement('Budgets', 'WAIVED');
  const { reason } = interpret('Sally', { decision: 'PERMIT', trace: [requirement('Training', 'PASSED'), waived, grant('Approved exception', 'PASSED')] });
  expect(reason).toBe('Access comes from “Approved exception”. The approved exception goes past “Budgets”.');
  expect(describe(waived).text).toBe('Not met, exception');
});

test('an administrator gets past a rule that stops anyone else', () => {
  const { reason } = interpret('Bob', { decision: 'PERMIT', trace: [requirement('Training', 'UNKNOWN_CONDITION'), grant('Administrators can do everything', 'PASSED')] });
  expect(reason).toBe('Administrators can do everything. “Training” is not met and would stop anyone else.');
});

test('a grant that does not match is neutral, not an error', () => {
  expect(describe(grant('Project', 'FAILED')).tone).toBe('neutral');
  expect(describe(requirement('Training', 'FAILED')).tone).toBe('bad');
});
