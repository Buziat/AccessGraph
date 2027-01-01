import { expect, test } from 'vitest';
import type { Company } from './api';
import { describe, owned, parse } from './Records';

const policy = (id: string, enabled = true) => ({ id, enabled }) as NonNullable<Company['policies']>[number];

test('a sensitivity is described only while the policies behind it are on', () => {
  const all = [policy('public-read'), policy('department-read'), policy('project-read'), policy('restricted')];
  expect(describe('internal', all)).toBe('internal – for its department and project');
  expect(describe('restricted', [...all.slice(0, 3), policy('restricted', false)])).toBe('restricted');
  expect(describe('public', [])).toBe('public');
  // Someone who may not see the policies still gets the usual meaning.
  expect(describe('public', null)).toBe('public – for everyone in the company');
  expect(describe('secret', all)).toBe('secret');
});

test('a number that JavaScript would round or lose is not sent as another one', () => {
  const fact = { label: 'Level', type: 'NUMBER', options: [] } as unknown as Parameters<typeof parse>[0];
  for (const text of ['5', '-5.50', '0.000001', '0', '0.00', '123456789012345', '100000000000000', '1e2']) expect(parse(fact, text)).toBe(Number(text));
  // The server refuses this one and says which numbers it takes.
  for (const text of ['1.0000000000000001', '1234567890123456', '1e400', '1e-400']) expect(parse(fact, text)).toBe(Number.MAX_VALUE);
  expect(parse(fact, '')).toBe(null);
});

test('choosing a project as owner ticks it, and only the chosen one', () => {
  const first = owned('PROJECT:banana', ['hermes']);
  expect(first).toEqual({ projects: ['hermes', 'banana'], ticked: 'banana' });
  // Going through the list with the arrow keys chooses every project on the way.
  const second = owned('PROJECT:kiwi', first.projects, first.ticked);
  expect(second).toEqual({ projects: ['hermes', 'kiwi'], ticked: 'kiwi' });
  expect(owned('DEPARTMENT:sales', second.projects, second.ticked)).toEqual({ projects: ['hermes'] });
  // One that was ticked already stays when the owner changes again.
  const own = owned('PROJECT:hermes', ['hermes']);
  expect(own).toEqual({ projects: ['hermes'] });
  expect(owned('PERSON:bob', own.projects, own.ticked)).toEqual({ projects: ['hermes'] });
});
