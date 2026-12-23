import { expect, test } from 'vitest';
import type { ChartPerson } from './api';
import { here } from './Employees';

const person = (id: string, departments: string[], roles: ChartPerson['roles'] = []): ChartPerson => ({ id, name: id, departments, projects: [], roles });
const manages = (scope: string) => ({ name: 'Manager', type: 'DEPARTMENT' as const, scope, head: true });

test('the heads come first, members or not, and only where they are the head', () => {
  const people = [person('ann', ['sales']), person('ben', ['sales'], [manages('sales')]), person('cat', ['hardware'], [manages('sales'), manages('hardware')]), person('dan', [])];
  expect(here(people, 'DEPARTMENT', 'sales').map((p) => p.id)).toEqual(['ben', 'cat', 'ann']);
  expect(here(people, 'DEPARTMENT', 'hardware').map((p) => p.id)).toEqual(['cat']);
  // A project can have the same id as a department.
  expect(here(people, 'PROJECT', 'sales')).toEqual([]);
});
