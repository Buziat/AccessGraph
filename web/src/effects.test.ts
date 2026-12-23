import { expect, test } from 'vitest';
import type { Change, Effect, Preview } from './api';
import { approval, byPerson, givesRoles, sentences, summary, withoutEffect } from './effects';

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
  expect(summary({ effects: [], waiting: [], policy: null, blocked: [], bypassed: [], removal: null, partial: false, token: '' })).toBe('Nobody’s access changes today.');
  expect(summary({ effects: [], waiting: [], policy: null, blocked: [], bypassed: [], removal: null, partial: true, token: '' })).toBe('Nobody’s access to documents you can see changes today.');
  const effects = [effect('a', 'Alex', 'Plan', ['read'], []), effect('a', 'Alex', 'Budget', ['read'], [])];
  expect(summary({ effects, waiting: [], policy: null, blocked: [], bypassed: [], removal: null, partial: false, token: '' })).toBe('This changes access for 1 person.');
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
  expect(sentences('Can now', 'and', ['bypass_rules', 'record_fact:Clearance', 'record_fact:Training', 'approve_access:Notes'])).toEqual([
    'Can now let exceptions past required rules',
    'Can now record “Clearance” and “Training”',
    'Can now answer requests to read Notes',
  ]);
});

test('a policy that changes nothing says why', () => {
  const policy = { name: 'P', kind: 'GRANT' as const, applies: '', condition: '' };
  const preview: Preview = { effects: [], waiting: [], policy, blocked: [], bypassed: [], removal: null, partial: false, token: '' };
  const turn = (enabled: boolean): Change => ({ type: 'enable_policy', policy: 'p', enabled });
  expect(withoutEffect(preview, turn(true))).toContain('already has this access');
  expect(withoutEffect({ ...preview, policy: { ...policy, kind: 'REQUIREMENT' } }, turn(true))).toContain('already meets it');
  expect(withoutEffect(preview, turn(false))).toBeUndefined();
  // The rules that stop it say more, and a limited preview cannot know.
  expect(withoutEffect({ ...preview, blocked: [{ policy: 'Q', people: ['Hana'] }] }, turn(true))).toBeUndefined();
  expect(withoutEffect({ ...preview, partial: true }, turn(true))).toBeUndefined();
  expect(withoutEffect({ ...preview, effects: [effect('hana', 'Hana', 'Notes', ['read'], [])] }, turn(true))).toBeUndefined();
});

test('the note about giving out roles needs someone who gains that right', () => {
  const preview: Preview = { effects: [], waiting: [], policy: null, blocked: [], bypassed: [], removal: null, partial: false, token: '' };
  const giving = (...roles: string[]): Change => ({ type: 'set_giving', employee: 'omar', roles });
  const gained = { ...preview, effects: [effect('omar', 'Omar', null, ['assign_role:Lead'], [])] };
  expect(givesRoles(gained, giving('lead'))).toBe(true);
  // An administrator could already do it, and taking the right away gives nothing.
  expect(givesRoles(preview, giving('lead'))).toBe(false);
  expect(givesRoles({ ...preview, effects: [effect('omar', 'Omar', null, [], ['assign_role:Lead'])] }, giving())).toBe(false);
  expect(givesRoles({ ...preview, partial: true }, giving('lead'))).toBe(true);
  expect(givesRoles(gained, { type: 'remove_person', person: 'omar' })).toBe(false);
});
