import { expect, test } from 'vitest';
import type { AccessMap, Check, Connection, MapDocument, Route } from './api';
import { BOX, edges, layout, spoken, strongest, what, why } from './map';

const connection = (id: string, type: Connection['type'] = 'PROJECT'): Connection => ({ id, type, name: id.toUpperCase() });
const route = (via: string | null, action: Route['action'], more: Partial<Route> = {}): Route => ({ action, policy: 'P', via, with: [], relation: null, allowed: true, rules: [], ...more });
const document = (id: string, ...routes: Route[]): MapDocument => ({ id, name: `Doc ${id}`, type: 'plan', sensitivity: 'internal', access: [], routes });
const map = (connections: Connection[], documents: MapDocument[]): AccessMap => ({ employee: 'sally', name: 'Sally', connections, documents, hidden: null });
const rule = (name: string, outcome: Check['outcome']): Check => ({ name, kind: 'REQUIREMENT', outcome });

const only = (...routes: Route[]) => {
  const m = map([connection('a'), connection('b')], [document('x', ...routes)]);
  return { edge: edges(m)[0]!, lines: why(m, edges(m)[0]!).lines.map((l) => `${l.symbol} ${l.text}`), why: why(m, edges(m)[0]!) };
};

test('a line says which policy allows something', () => {
  const { edge, lines, why } = only(route('a', 'discover'), route('a', 'read', { relation: 'A owns it.' }));
  expect(edge.tone).toBe('allow');
  expect(why.title).toBe('A → Doc x');
  expect(lines).toEqual(['✓ Read: “P” allows it.']);
  expect(why.note).toBe('A owns it.');
});

test('a refused line names the rule in the way, and missing information is not a failure', () => {
  const refused = { allowed: false, rules: [rule('Leads only', 'FAILED'), rule('Training', 'UNKNOWN_CONDITION')] };
  const { edge, lines } = only(route('a', 'discover'), route('a', 'read', refused));
  expect(edge.tone).toBe('block');
  expect(lines).toEqual(['✕ Read: “P” would allow it, but Sally does not meet “Leads only” and information is missing for “Training”.']);
});

test('seeing is not opening', () => {
  const { edge, lines } = only(route('a', 'discover'));
  expect(edge.tone).toBe('see');
  expect(lines).toEqual(['– See: “P” shows that it exists. This does not open it.']);
});

test('one line can allow one thing and refuse another', () => {
  const { edge, lines } = only(route('a', 'read'), route('a', 'approve', { allowed: false, rules: [rule('R', 'FAILED')] }));
  expect(edge.tone).toBe('allow');
  expect(lines).toEqual(['✓ Read: “P” allows it.', '✕ Approve: “P” would allow it, but Sally does not meet “R”.']);
});

test('combinations, exceptions and access that needs no connection are said', () => {
  expect(only(route('a', 'read', { with: ['B'] })).lines).toEqual(['✓ Read: “P”, together with B, allows it.']);
  expect(only(route('a', 'read', { rules: [rule('R', 'WAIVED')] })).lines).toEqual(['✓ Read: “P” allows it. The approved exception goes past “R”.']);
  const direct = only(route(null, 'read'));
  expect(direct.why.title).toBe('Sally → Doc x');
  expect(direct.why.note).toBe('This needs no department, project or role.');
});

test('a connection says what it does, and one that does nothing stays on the map', () => {
  const m = map([connection('a'), connection('b', 'ROLE')], [
    document('x', route('a', 'read')),
    document('y', route('a', 'read', { allowed: false, rules: [rule('R', 'FAILED')] })),
    document('z', route('a', 'discover')),
  ]);
  const all = edges(m);
  expect(what(m, m.connections[0]!, all).title).toBe('Sally works on the project A');
  expect(what(m, m.connections[0]!, all).lines.map((l) => l.text)).toEqual([
    'Gives access to Doc x.',
    'A required rule refuses Doc y.',
    'Only shows that Doc z exists.',
  ]);
  expect(strongest('a', all)).toBe('allow');
  expect(strongest('b', all)).toBe('none');
  expect(what(m, m.connections[1]!, all).lines.map((l) => l.text)).toEqual(['No policy uses this to give access to a document.']);
  expect(layout(m, all).connections.b).toBeDefined();
});

/** A small generator, so that a failure can be repeated. */
function generator(seed: number) {
  let state = seed;
  return (below: number) => {
    state = (state * 48271) % 2147483647;
    return state % below;
  };
}

test('no boxes overlap, and lines to connections stay clear of other boxes', () => {
  const problems: string[] = [];
  for (let seed = 1; seed <= 150; seed++) {
    const next = generator(seed);
    const connections = Array.from({ length: next(14) }, (_, i) => connection(`c${i}`));
    const documents = Array.from({ length: next(61) }, (_, i) => {
      const own = connections.filter(() => next(5) === 0).map((c) => route(c.id, next(2) === 0 ? 'read' : 'discover'));
      return document(`d${i}`, ...(own.length === 0 || next(6) === 0 ? [...own, route(null, 'read')] : own));
    });
    const m = map(connections, documents);
    const all = edges(m);
    const shown = layout(m, all);
    const boxes = [shown.person, ...Object.values(shown.connections), ...Object.values(shown.documents)];
    expect(boxes).toHaveLength(1 + connections.length + documents.length);
    boxes.forEach((a, i) => {
      if (Math.min(a.x, shown.width - a.x) < BOX.width / 2 || Math.min(a.y - shown.top, shown.bottom - a.y) < BOX.height / 2) problems.push(`${seed}: outside`);
      for (const b of boxes.slice(i + 1))
        if (Math.abs(a.x - b.x) < BOX.width && Math.abs(a.y - b.y) < BOX.height) problems.push(`${seed}: overlap`);
    });
    // A line may only touch the boxes it joins. Otherwise it would seem to belong to another one.
    for (const e of all.filter((e) => e.via === null)) {
      const end = shown.documents[e.document.id]!;
      for (const c of Object.values(shown.connections))
        for (let t = 0; t <= 1; t += 0.02) {
          const p = { x: shown.person.x + (end.x - shown.person.x) * t, y: shown.person.y + (end.y - shown.person.y) * t };
          if (Math.abs(p.x - c.x) < BOX.width / 2 && Math.abs(p.y - c.y) < BOX.height / 2) problems.push(`${seed}: line ${e.id}`);
        }
    }
    expect(layout(m, all)).toEqual(shown);
  }
  expect(problems).toEqual([]);
});

test('a spoken line has one full stop after each part', () => {
  const line = { symbol: '✓', text: 'Can read: “Team” allows it.', tone: 'good' } as const;
  expect(spoken({ title: 'Backend to API Design', lines: [line], note: 'Backend owns it.' })).toBe(
    'Backend to API Design. Can read: “Team” allows it. Backend owns it.',
  );
  expect(spoken({ title: 'Backend', lines: [] })).toBe('Backend.');
});
