import { expect, test } from 'vitest';
import type { Change, Effect, Preview } from './api';
import { approval, byPerson, disclaimer, removal, rights, sentences, summary, withoutEffect } from './effects';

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
  expect(summary({ effects: [], waiting: [], policy: null, blocked: [], bypassed: [], removal: null, edits: [], settled: [], nonce: null, partial: false, token: '' })).toBe('Nobody’s access changes today.');
  expect(summary({ effects: [], waiting: [], policy: null, blocked: [], bypassed: [], removal: null, edits: [], settled: [], nonce: null, partial: true, token: '' })).toBe('Nobody’s access to documents you can see changes today.');
  const effects = [effect('a', 'Alex', 'Plan', ['read'], []), effect('a', 'Alex', 'Budget', ['read'], [])];
  expect(summary({ effects, waiting: [], policy: null, blocked: [], bypassed: [], removal: null, edits: [], settled: [], nonce: null, partial: false, token: '' })).toBe('This changes access for 1 person.');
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

test('rights are short lists', () => {
  expect(rights(['edit_people', 'assign_role:Lead', 'approve_members:Backend', 'approve_members:Kiwi', 'approve_access:Plan: B'])).toEqual([
    { title: 'Can', items: ['manage people'] },
    { title: 'Approves new members', items: ['Backend', 'Kiwi'] },
    { title: 'Answers requests to read', items: ['Plan: B'] },
    { title: 'Gives out roles', items: ['Lead'] },
  ]);
  expect(rights([])).toEqual([]);
});

test('rights to record and to answer read as sentences', () => {
  expect(sentences('Can now', 'and', ['bypass_rules', 'record_fact:Clearance', 'record_fact:Training', 'approve_access:Notes'])).toEqual([
    'Can now let exceptions past required rules',
    'Can now record “Clearance” and “Training”',
    'Can now answer requests to read Notes',
  ]);
});

test('a policy that changes nothing says why', () => {
  const policy = { name: 'P', kind: 'GRANT' as const, applies: '', condition: '' };
  const preview: Preview = { effects: [], waiting: [], policy, blocked: [], bypassed: [], removal: null, edits: [], settled: [], nonce: null, partial: false, token: '' };
  const turn = (enabled: boolean): Change => ({ type: 'enable_policy', policy: 'p', enabled });
  expect(withoutEffect(preview, turn(true))).toContain('already has this access');
  expect(withoutEffect({ ...preview, policy: { ...policy, kind: 'REQUIREMENT' } }, turn(true))).toContain('already meets it');
  expect(withoutEffect(preview, turn(false))).toBeUndefined();
  // The rules that stop it say more, and a limited preview cannot know.
  expect(withoutEffect({ ...preview, blocked: [{ policy: 'Q', people: ['Hana'] }] }, turn(true))).toBeUndefined();
  expect(withoutEffect({ ...preview, partial: true }, turn(true))).toBeUndefined();
  expect(withoutEffect({ ...preview, effects: [effect('hana', 'Hana', 'Notes', ['read'], [])] }, turn(true))).toBeUndefined();
});

test('a disclaimer comes with a right that someone gains', () => {
  const preview: Preview = { effects: [], waiting: [], policy: null, blocked: [], bypassed: [], removal: null, edits: [], settled: [], nonce: null, partial: false, token: '' };
  const giving = (...roles: string[]): Change => ({ type: 'set_giving', employee: 'omar', roles });
  const recording = (...recorders: string[]): Change => ({ type: 'save_fact', fact: null, label: 'Clearance', valueType: 'BOOLEAN', options: [], recorders });
  const gains = (right: string) => ({ ...preview, effects: [effect('omar', 'Omar', null, [right], [])] });
  expect(disclaimer(gains('assign_role:Lead'), giving('lead'))).toContain('take these roles away too');
  expect(disclaimer(gains('record_fact:Clearance'), recording('omar'))).toContain('including themselves');
  // An administrator could already do it, and choosing nobody gives nothing.
  expect(disclaimer(preview, giving('lead'))).toBeUndefined();
  expect(disclaimer(preview, recording('omar'))).toBeUndefined();
  expect(disclaimer(gains('record_fact:Clearance'), recording())).toBeUndefined();
  expect(disclaimer({ ...preview, partial: true }, giving('lead'))).toContain('take these roles away too');
  expect(disclaimer(gains('assign_role:Lead'), { type: 'remove_person', person: 'omar' })).toBeUndefined();
});

test('a removal names only what really goes away', () => {
  expect(removal({ records: 2, policies: ['A', 'B'] })).toBe('This also deletes the records of 2 people and removes “A” and “B”.');
  expect(removal({ records: 1, policies: [] })).toBe('This also deletes one person’s record.');
  // A department has no records.
  expect(removal({ records: 0, policies: ['A'] })).toBe('This also removes “A”.');
});
