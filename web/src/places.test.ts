import { expect, test } from 'vitest';
import { below } from './Places';

test('a department cannot move under itself or anything below it', () => {
  const departments = {
    a: { name: 'A', parent: null },
    b: { name: 'B', parent: 'a' },
    c: { name: 'C', parent: 'b' },
    d: { name: 'D', parent: 'a' },
    e: { name: 'E', parent: null },
  };
  expect([...below(departments, 'a')].sort()).toEqual(['a', 'b', 'c', 'd']);
  expect([...below(departments, 'b')].sort()).toEqual(['b', 'c']);
  expect([...below(departments, 'e')]).toEqual(['e']);
});
