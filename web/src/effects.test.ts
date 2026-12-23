import { expect, test } from 'vitest';
import type { Effect } from './api';
import { approval, byPerson, sentences, summary } from './effects';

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
      effect('hana', 'Hana', null, ['edit_people', 'edit_policies', 'assign_role:Lead', 'assign_role:Manager', 'approve_members:Backend'], ['assign_role:Contributor']),
    ]),
  ).toEqual([
    {
      person: 'Sally',
      lines: [
        { text: 'Can no longer see, read or approve API Design', tone: 'bad' },
        { text: 'Can now read Kiwi Prototype', tone: 'good' },
      ],
    },
    {
      person: 'Hana',
      lines: [
        { text: 'Can now manage people and edit policies', tone: 'good' },
        { text: 'Can now give out the roles Lead and Manager', tone: 'good' },
        { text: 'Can now approve new members of Backend', tone: 'good' },
        { text: 'Can no longer give out the role Contributor', tone: 'bad' },
      ],
    },
  ]);
});

test('a partial preview never claims that nothing changes', () => {
  expect(summary({ effects: [], waiting: [], policy: null, partial: false, token: '' })).toBe('Nobody’s access changes today.');
  expect(summary({ effects: [], waiting: [], policy: null, partial: true, token: '' })).toBe('Nobody’s access to documents you can see changes today.');
  const effects = [effect('a', 'Alex', 'Plan', ['read'], []), effect('a', 'Alex', 'Budget', ['read'], [])];
  expect(summary({ effects, waiting: [], policy: null, partial: false, token: '' })).toBe('This changes access for 1 person.');
});

test('people with the same name stay separate, and a mixed effect shows both sides', () => {
  const people = byPerson([effect('a', 'Alex', 'Plan', ['read'], ['approve']), effect('b', 'Alex', 'Plan', ['read'], [])]);
  expect(people.map((p) => p.lines.length)).toEqual([2, 1]);
});

test('a request says who can approve it', () => {
  expect(approval(['Omar'])).toBe('Omar');
  expect(approval(['Omar', 'Sally'])).toBe('Omar or Sally');
  expect(approval([])).toBe('an administrator');
});

test('rights read as sentences without a start', () => {
  const rights = ['edit_people', 'assign_role:Lead', 'approve_members:Backend', 'approve_members:Kiwi'];
  expect(sentences('', 'and', rights).map((s) => s.trim())).toEqual([
    'manage people',
    'give out the role Lead',
    'approve new members of Backend and Kiwi',
  ]);
});
