import { expect, test } from 'vitest';
import { address, read, slug, type Place } from './route';

test('every place can be read back from its address', () => {
  const places: Place[] = [
    { at: 'employees' },
    { at: 'about' },
    { at: 'edit' },
    { at: 'edit', page: slug('Facts') },
    { at: 'employee', id: 'sally' },
    { at: 'employee', id: 'a/b #%é', page: slug('view documents') },
  ];
  for (const place of places) expect(read(address(place).slice(1))).toEqual(place);
});

test('an address that means nothing leads to the first page', () => {
  for (const hash of ['', '#', '#/', '#nonsense', '#/employee', '#/employee/', '#/%E0%A4%A']) expect(read(hash)).toEqual({ at: 'employees' });
});
