import type { RoleAssignment, ScopeType } from './api';

/** A place as the value of a menu, such as "COMPANY" or "PROJECT:kiwi". */
export const placeKey = (type: ScopeType, scope: string | null) => (scope === null ? type : `${type}:${scope}`);

/**
 * The roles that can still be given out in the chosen place, and the places where any are left. A role belongs to a place,
 * so someone who leads one project can be made the lead of another.
 */
export function open(roles: string[], places: string[], taken: RoleAssignment[], role: string, place: string) {
  const has = new Set(taken.map((r) => `${r.role} ${placeKey(r.type, r.scope)}`));
  // Administrators run the whole company, so being one of a single place would mean nothing.
  const left = (p: string) => roles.filter((r) => !has.has(`${r} ${p}`) && (r !== 'administrator' || p === 'COMPANY'));
  const offered = places.filter((p) => left(p).length > 0);
  const at = offered.includes(place) ? place : (offered[0] ?? '');
  const free = at ? left(at) : [];
  return { place: at, places: offered, role: free.includes(role) ? role : (free[0] ?? ''), roles: free };
}
