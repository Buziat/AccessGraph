import { expect, test } from 'vitest';
import type { Company } from './api';
import { describe } from './Records';

const policy = (id: string, enabled = true) => ({ id, enabled }) as NonNullable<Company['policies']>[number];

test('a sensitivity is described only while the policies behind it are on', () => {
  const all = [policy('public-read'), policy('department-read'), policy('project-read'), policy('restricted')];
  expect(describe('internal', all)).toBe('internal – its department and project can open it');
  expect(describe('restricted', [...all.slice(0, 3), policy('restricted', false)])).toBe('restricted');
  expect(describe('public', [])).toBe('public');
  // Someone who may not see the policies still gets the usual meaning.
  expect(describe('public', null)).toBe('public – anyone can open it');
  expect(describe('secret', all)).toBe('secret');
});
