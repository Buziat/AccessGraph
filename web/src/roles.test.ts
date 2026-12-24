import { expect, test } from 'vitest';
import type { RoleAssignment } from './api';
import { open } from './roles';

const PLACES = ['COMPANY', 'DEPARTMENT:sales', 'PROJECT:kiwi'];
const ROLES = ['administrator', 'engineer', 'lead'];
const engineer: RoleAssignment = { role: 'engineer', type: 'COMPANY', scope: null };
const lead: RoleAssignment = { role: 'lead', type: 'PROJECT', scope: 'kiwi' };

test('a role that someone has is not offered for the same place', () => {
  expect(open(ROLES, PLACES, [engineer, lead], '', 'COMPANY').roles).toEqual(['administrator', 'lead']);
  expect(open(ROLES, PLACES, [engineer, lead], 'lead', 'PROJECT:kiwi')).toMatchObject({ role: 'engineer', roles: ['engineer'] });
});

test('it is still offered for another place, and stays chosen', () => {
  expect(open(ROLES, PLACES, [engineer, lead], 'lead', 'DEPARTMENT:sales')).toMatchObject({ role: 'lead', roles: ['engineer', 'lead'] });
});

test('an administrator is always one of the whole company', () => {
  expect(PLACES.filter((p) => open(ROLES, PLACES, [], '', p).roles.includes('administrator'))).toEqual(['COMPANY']);
});

test('a place where nothing is left is not offered', () => {
  expect(open(['engineer'], PLACES, [engineer], '', 'COMPANY')).toMatchObject({ place: 'DEPARTMENT:sales', places: PLACES.slice(1) });
  expect(open(['lead'], ['PROJECT:kiwi'], [lead], 'lead', 'PROJECT:kiwi')).toEqual({ role: '', place: '', roles: [], places: [] });
});
