/** Where the visitor is. It is kept in the address, so the back button, a refresh and a bookmark all work. */
export type Place = { at: 'employees' } | { at: 'about' } | { at: 'edit'; page?: string } | { at: 'employee'; id: string; page?: string };

/** How a page of the menu is written in the address. */
export const slug = (page: string) => page.toLowerCase().replaceAll(' ', '-');

export function address(place: Place): string {
  if (place.at === 'employees') return '/';
  const parts = place.at === 'employee' ? ['employee', place.id, place.page] : [place.at, place.at === 'edit' ? place.page : undefined];
  return `/#/${parts.filter((p) => p !== undefined).map(encodeURIComponent).join('/')}`;
}

/** Anything unknown leads to the first page. */
export function read(hash: string): Place {
  let parts: string[];
  try {
    parts = hash.replace(/^#\/?/, '').split('/').map(decodeURIComponent);
  } catch {
    return { at: 'employees' };
  }
  const [at, first, second] = parts.map((p) => p || undefined);
  if (at === 'about') return { at };
  if (at === 'edit') return first ? { at, page: first } : { at };
  if (at === 'employee' && first) return second ? { at, id: first, page: second } : { at, id: first };
  return { at: 'employees' };
}
