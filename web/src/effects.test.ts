import { expect, test } from 'vitest';
import type { Effect } from './api';
import { byPerson, summary } from './effects';

const effect = (employee: string, name: string, documentName: string | null, gained: string[], lost: string[]): Effect => ({
  employee,
  name,
  document: documentName,
  documentName,
  gained,
  lost,
});

test('effects read as sentences', () => {
  expect(
    byPerson([
      effect('sally', 'Sally', 'API Design', [], ['discover', 'read', 'approve']),
      effect('sally', 'Sally', 'Kiwi Prototype', ['read'], []),
      effect('hana', 'Hana', null, ['assign_roles', 'edit_policies'], []),
    ]),
  ).toEqual([
    {
      person: 'Sally',
      lines: [
        { text: 'Can no longer see, read or approve API Design', tone: 'bad' },
        { text: 'Can now read Kiwi Prototype', tone: 'good' },
      ],
    },
    { person: 'Hana', lines: [{ text: 'Can now assign roles and edit policies', tone: 'good' }] },
  ]);
});

test('a partial preview never claims that nothing changes', () => {
  expect(summary({ effects: [], partial: false, token: '' })).toBe('Nobody’s access changes today.');
  expect(summary({ effects: [], partial: true, token: '' })).toBe('Nobody’s access to documents you can see changes today.');
  const effects = [effect('a', 'Alex', 'Plan', ['read'], []), effect('a', 'Alex', 'Budget', ['read'], [])];
  expect(summary({ effects, partial: false, token: '' })).toBe('This changes access for 1 person.');
});

test('people with the same name stay separate, and a mixed effect shows both sides', () => {
  const people = byPerson([effect('a', 'Alex', 'Plan', ['read'], ['approve']), effect('b', 'Alex', 'Plan', ['read'], [])]);
  expect(people.map((p) => p.lines.length)).toEqual([2, 1]);
});
