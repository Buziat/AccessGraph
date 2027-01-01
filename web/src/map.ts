import type { AccessMap, Connection, MapDocument, Route } from './api';
import { list, quoted } from './effects';

/** Allow gives access, block would without a required rule, and see only shows that the document exists. */
export type Tone = 'allow' | 'block' | 'see';
/** A line to a document. The connection is null when it comes straight from the person. */
export type Edge = { id: string; via: string | null; document: MapDocument; routes: Route[]; tone: Tone };
export type Line = { symbol: string; text: string; tone: 'good' | 'bad' | 'neutral' };
export type Why = { title: string; lines: Line[]; note?: string };

/** One text for a screen reader. Some parts already end with a full stop. */
export const spoken = ({ title, lines, note }: Why) =>
  [title, ...lines.map((l) => l.text), note]
    .filter(Boolean)
    .map((part) => part!.replace(/\.$/, '') + '.')
    .join(' ');
type Point = { x: number; y: number };

const VERBS = { discover: 'See', read: 'Read', approve: 'Approve' };

export function edges(map: AccessMap): Edge[] {
  return map.documents.flatMap((document) => {
    const vias = [...new Set(document.routes.map((r) => r.via))];
    return vias.map((via) => {
      const routes = document.routes.filter((r) => r.via === via);
      return { id: `${via} ${document.id}`, via, document, routes, tone: tone(routes) };
    });
  });
}

function tone(routes: Route[]): Tone {
  const uses = routes.filter((r) => r.action !== 'discover');
  if (uses.some((r) => r.allowed)) return 'allow';
  return uses.length === 0 && routes.some((r) => r.allowed) ? 'see' : 'block';
}

/** Says why a line to a document allows something or does not. */
export function why(map: AccessMap, edge: Edge): Why {
  const uses = edge.routes.filter((r) => r.action !== 'discover');
  const relation = edge.routes.find((r) => r.relation)?.relation;
  return {
    title: `${start(map, edge.via)} → ${edge.document.name}`,
    // Whoever can use a document can see it, so seeing is worth a line only when it is all there is.
    lines: (uses.length > 0 ? uses : edge.routes).map((r) => reason(map.name, r)),
    note: edge.via === null ? 'This needs no department, project or role.' : (relation ?? undefined),
  };
}

function reason(name: string, route: Route): Line {
  const policy = quoted([route.policy]) + (route.with.length > 0 ? `, together with ${list(route.with, 'and')},` : '');
  const verb = VERBS[route.action];
  const names = (...outcomes: string[]) => route.rules.filter((c) => outcomes.includes(c.outcome)).map((c) => c.name);
  if (route.allowed) {
    const past = names('WAIVED');
    const text = route.action === 'discover' ? `${policy} shows that it exists. This does not open it.` : `${policy} allows it.`;
    return {
      symbol: route.action === 'discover' ? '–' : '✓',
      text: `${verb}: ${text}${past.length > 0 ? ` The approved exception goes past ${quoted(past)}.` : ''}`,
      tone: route.action === 'discover' ? 'neutral' : 'good',
    };
  }
  const failed = names('FAILED');
  const unknown = names('UNKNOWN_TARGET', 'UNKNOWN_CONDITION');
  const against = [
    ...(failed.length > 0 ? [`${name} does not meet ${quoted(failed)}`] : []),
    ...(unknown.length > 0 ? [`information is missing for ${quoted(unknown)}`] : []),
  ];
  return { symbol: '✕', text: `${verb}: ${policy} would allow it, but ${list(against, 'and')}.`, tone: 'bad' };
}

const HOLDS = {
  DEPARTMENT: (name: string) => `belongs to the department ${name}`,
  PROJECT: (name: string) => `works on the project ${name}`,
  ROLE: (name: string) => `holds the role ${name}`,
  EXCEPTION: () => 'asked for access, and someone approved it',
};

/** Says what a connection does for this person. */
export function what(map: AccessMap, connection: Connection, all: Edge[]): Why {
  const own = all.filter((e) => e.via === connection.id);
  const names = (tone: Tone) => own.filter((e) => e.tone === tone).map((e) => e.document.name);
  const lines: Line[] = [];
  if (names('allow').length > 0) lines.push({ symbol: '✓', text: `Gives access to ${list(names('allow'), 'and')}.`, tone: 'good' });
  if (names('block').length > 0)
    lines.push({ symbol: '✕', text: `A required rule refuses ${list(names('block'), 'and')}.`, tone: 'bad' });
  const seen = names('see');
  if (seen.length > 0)
    lines.push({ symbol: '–', text: `Only shows that ${list(seen, 'and')} ${seen.length > 1 ? 'exist' : 'exists'}.`, tone: 'neutral' });
  if (own.length === 0) lines.push({ symbol: '–', text: 'No policy uses this to give access to a document.', tone: 'neutral' });
  return { title: `${map.name} ${HOLDS[connection.type](connection.name)}`, lines };
}

/** The strongest line that leaves a connection, or none if it leads nowhere. */
export function strongest(connection: string, all: Edge[]): Tone | 'none' {
  const tones = all.filter((e) => e.via === connection).map((e) => e.tone);
  return (['allow', 'block', 'see'] as const).find((t) => tones.includes(t)) ?? 'none';
}

export function start(map: AccessMap, via: string | null): string {
  return map.connections.find((c) => c.id === via)?.name ?? map.name;
}

export const BOX = { width: 168, height: 44 };
/** The space for one box, which leaves a gap around it. */
const SLOT = { width: 182, height: 56 };
const RADIUS = 440;
/** The connections are halfway to the documents, so there each one needs the room of two. */
const INNER = 0.5;
const STEPS = 3600;

export type Layout = {
  width: number;
  /** Where the drawing begins and ends. With documents on one side only, much of the circle is empty. */
  top: number;
  bottom: number;
  person: Point;
  connections: Record<string, Point>;
  documents: Record<string, Point>;
  /** The SVG path of each line to a document. */
  paths: Record<string, string>;
};

type Sector = { connection: string | null; documents: string[]; size: number };

/**
 * Puts the person in the middle, their connections around them and the documents around those. Each connection gets a
 * part of the circle for documents that depend on it most. The documents that need no connection share one part, so
 * their lines run between the connections. The same map always looks the same.
 */
export function layout(map: AccessMap, all: Edge[]): Layout {
  const sectors = arrange(sectorsOf(map, all), all);
  const direct = sectors.find((s) => s.connection === null);
  // The spacing is an estimate, so this looks at the result. It makes the map taller until every box has its own room,
  // and moves the connections further from the lines that pass between them until none runs under a box.
  for (let height = 230; ; height += 10) {
    const found = draw(sectors, all, height);
    if (!found || (overlaps(found) && height < 4000)) continue;
    if (!direct || direct.size > direct.documents.length + 12 || !runsUnder(found, direct.documents)) return found;
    direct.size += 1;
    height -= 10;
  }
}

function draw(sectors: Sector[], all: Edge[], height: number): Layout | undefined {
  const slots = sectors.reduce((n, s) => n + s.size, 0);
  const table = spacing(height);
  if (table.at(-1)! < slots) return undefined;
  const angle = (slot: number) => angleAt(table, (slot / slots) * table.at(-1)!);
  const centre = { x: RADIUS + BOX.width / 2 + 8, y: height + BOX.height / 2 + 8 };
  const at = (a: number, r: number): Point => ({ x: centre.x + RADIUS * r * Math.cos(a), y: centre.y + height * r * Math.sin(a) });

  const { connections: from, documents: to } = positions(sectors);
  const place = (slot: Record<string, number>, r: number) => Object.fromEntries(Object.entries(slot).map(([id, s]) => [id, at(angle(s), r)]));
  const lines = all.map((e) => {
    const end = angle(to[e.document.id]!);
    if (e.via === null) return { id: e.id, points: [centre, at(end, 1)] };
    const begin = angle(from[e.via]!);
    // Around the shorter side, and through the space between the two circles so that it crosses no box.
    const turn = ((end - begin + 3 * Math.PI) % (2 * Math.PI)) - Math.PI;
    return { id: e.id, points: Array.from({ length: 25 }, (_, i) => i / 24).map((t) => at(begin + turn * t * t * (3 - 2 * t), INNER + (1 - INNER) * t)) };
  });
  const connections = place(from, INNER);
  const documents = place(to, 1);
  const used = [centre, ...Object.values(connections), ...Object.values(documents), ...lines.flatMap((l) => l.points)].map((p) => p.y);
  return {
    width: 2 * centre.x,
    top: Math.min(...used) - BOX.height / 2 - 8,
    bottom: Math.max(...used) + BOX.height / 2 + 8,
    person: centre,
    connections,
    documents,
    paths: Object.fromEntries(lines.map((l) => [l.id, path(l.points)])),
  };
}

function overlaps({ person, connections, documents }: Layout): boolean {
  const boxes = [person, ...Object.values(connections), ...Object.values(documents)];
  return boxes.some((a, i) => boxes.slice(i + 1).some((b) => Math.abs(a.x - b.x) < BOX.width + 6 && Math.abs(a.y - b.y) < BOX.height + 6));
}

/** Whether a line straight from the person runs under a connection. It would seem to belong to it. */
function runsUnder({ person, connections, documents }: Layout, direct: string[]): boolean {
  return direct.some((id) => Object.values(connections).some((box) => crosses(person, documents[id]!, box)));
}

/** Whether the line between two points runs through a box. It does if part of it is inside both ways at once. */
function crosses(a: Point, b: Point, box: Point): boolean {
  let from = 0;
  let to = 1;
  for (const [start, step, middle, half] of [
    [a.x, b.x - a.x, box.x, BOX.width / 2 + 3],
    [a.y, b.y - a.y, box.y, BOX.height / 2 + 3],
  ] as const) {
    if (step === 0) {
      if (Math.abs(start - middle) >= half) return false;
      continue;
    }
    const ends = [(middle - half - start) / step, (middle + half - start) / step];
    from = Math.max(from, Math.min(...ends));
    to = Math.min(to, Math.max(...ends));
  }
  return from < to;
}

const path = (points: Point[]) => 'M' + points.map((p) => `${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join('L');

function sectorsOf(map: AccessMap, all: Edge[]): Sector[] {
  const order = { allow: 0, block: 1, see: 2 };
  const degree = (via: string) => all.filter((e) => e.via === via).length;
  const parent = (document: string) => {
    const own = all.filter((e) => e.document.id === document);
    if (own.length === 0 || own.some((e) => e.via === null)) return null;
    // The connection that does the most for it and, of those, the one with the fewest other documents.
    return own.sort((a, b) => order[a.tone] - order[b.tone] || degree(a.via!) - degree(b.via!))[0]!.via;
  };
  const parents = map.documents.map((d) => ({ id: d.id, parent: parent(d.id) }));
  const direct = parents.filter((p) => p.parent === null).map((p) => p.id);
  return [
    ...map.connections.map((c) => {
      const documents = parents.filter((p) => p.parent === c.id).map((p) => p.id);
      return { connection: c.id, documents, size: Math.max(documents.length, 1 / INNER) };
    }),
    ...(direct.length > 0 ? [{ connection: null, documents: direct, size: direct.length }] : []),
  ];
}

/** Swaps parts of the circle for as long as that makes the lines shorter. */
function arrange(sectors: Sector[], all: Edge[]): Sector[] {
  const linked = all.filter((e) => e.via !== null);
  const total = sectors.reduce((n, s) => n + s.size, 0);
  const cost = (order: Sector[]) => {
    const { connections, documents } = positions(order);
    return linked.reduce((sum, e) => {
      const apart = Math.abs(connections[e.via!]! - documents[e.document.id]!);
      return sum + Math.min(apart, total - apart);
    }, 0);
  };
  const best = [...sectors];
  let lowest = cost(best);
  for (let improved = true, round = 0; improved && round < 8; round++) {
    improved = false;
    for (let i = 0; i < best.length; i++)
      for (let j = i + 1; j < best.length; j++) {
        [best[i], best[j]] = [best[j]!, best[i]!];
        const next = cost(best);
        if (next < lowest - 1e-9) {
          lowest = next;
          improved = true;
        } else [best[i], best[j]] = [best[j]!, best[i]!];
      }
  }
  return best;
}

/** The middle of each box, counted in slots around the circle. */
function positions(sectors: Sector[]) {
  const connections: Record<string, number> = {};
  const documents: Record<string, number> = {};
  let from = 0;
  for (const { connection, documents: own, size } of sectors) {
    if (connection !== null) connections[connection] = from + size / 2;
    own.forEach((id, i) => (documents[id] = from + size / 2 + i - (own.length - 1) / 2));
    from += size;
  }
  return { connections, documents };
}

/**
 * How many boxes fit from the top of the ellipse to each angle. Boxes are wide, so more of them fit at the sides, where
 * they are stacked, than at the top and the bottom.
 */
function spacing(height: number): number[] {
  const fits = [0];
  for (let i = 0; i < STEPS; i++) {
    const a = ((i + 0.5) / STEPS) * 2 * Math.PI - Math.PI / 2;
    const beside = (RADIUS * Math.abs(Math.sin(a))) / SLOT.width;
    // Two boxes on either side of the top are equally high, so close to it only the distance beside each other counts.
    const nearEnd = height * (1 - Math.abs(Math.sin(a))) < SLOT.height;
    const density = nearEnd ? beside : Math.max(beside, (height * Math.abs(Math.cos(a))) / SLOT.height);
    fits.push(fits[i]! + (density * 2 * Math.PI) / STEPS);
  }
  return fits;
}

function angleAt(table: number[], value: number): number {
  let low = 0;
  let high = STEPS;
  while (low < high) {
    const middle = (low + high) >> 1;
    if (table[middle]! < value) low = middle + 1;
    else high = middle;
  }
  return (low / STEPS) * 2 * Math.PI - Math.PI / 2;
}
