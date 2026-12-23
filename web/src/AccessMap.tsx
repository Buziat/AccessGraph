import { useEffect, useMemo, useRef, useState, type KeyboardEvent, type PointerEvent, type SVGProps } from 'react';
import * as api from './api';
import type { AccessMap as Data, Person } from './api';
import { Decision } from './Decision';
import { BOX, edges, layout, strongest, what, why, type Edge, type Line, type Tone, type Why } from './map';
import { Failed, Waiting } from './Status';

/** The people are the choices for whose map to show. Without any, this person sees only their own. */
type Props = { simulation: string; viewAs: string; loaded: number; people: Person[] };
/** What the visitor picked to look at on its own. */
type Selected = { type: 'connection' | 'document'; id: string };
type Tip = Why & { x: number; y: number; above: boolean };

const KINDS = { DEPARTMENT: 'Department', PROJECT: 'Project', ROLE: 'Role', EXCEPTION: 'Exceptions' };
const LEGEND: { tone: Tone | 'none'; text: string }[] = [
  { tone: 'allow', text: 'Gives access' },
  { tone: 'block', text: 'A required rule refuses it' },
  { tone: 'see', text: 'Only shows that it exists' },
  { tone: 'none', text: 'Leads to no document' },
];

/** A map with one person in the middle and a line for every way they reach a document. */
export function AccessMap({ simulation, viewAs, loaded, people }: Props) {
  const [chosen, setChosen] = useState(viewAs);
  const [data, setData] = useState<Data>();
  const [error, setError] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  const [selected, setSelected] = useState<Selected>();
  // Resetting the company can remove the person whose map this is.
  const employee = people.some((p) => p.id === chosen) ? chosen : viewAs;

  useEffect(() => {
    let current = true;
    api.getMap(simulation, viewAs, employee).then(
      (map) => {
        if (!current) return;
        setData(map);
        setSelected(undefined);
        setError(undefined);
      },
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, viewAs, employee, loaded, attempt]);

  const retry = () => {
    setError(undefined);
    setAttempt(attempt + 1);
  };
  if (error) return <Failed message={error} onRetry={retry} />;
  if (!data) return <Waiting />;
  return (
    <div className="map" aria-busy={data.employee !== employee}>
      <section aria-labelledby="map">
        <h2 id="map" className="unseen">
          How {data.name} gets access
        </h2>
        {people.length > 0 && (
          <div className="filters">
            <label>
              Show the map of
              <select value={employee} onChange={(e) => setChosen(e.target.value)}>
                {people.map((p) => (
                  <option key={p.id} value={p.id}>
                    {p.name}
                  </option>
                ))}
              </select>
            </label>
          </div>
        )}
        <Drawing key={data.employee} map={data} selected={selected} onSelect={setSelected} />
        <ul className="legend">
          {LEGEND.map(({ tone, text }) => (
            <li key={tone}>
              <svg width="36" height="10" aria-hidden="true">
                <path className={`line ${tone}`} d="M0 5H36" />
              </svg>
              {text}
            </li>
          ))}
        </ul>
        {data.documents.length === 0 && <p>There are no documents that {data.name} can see.</p>}
        {data.hidden !== null && data.hidden > 0 && (
          <p className="detail">
            {data.hidden} other {data.hidden === 1 ? 'document is' : 'documents are'} hidden from {data.name}.
          </p>
        )}
      </section>
      {selected && <Details map={data} selected={selected} simulation={simulation} viewAs={viewAs} loaded={loaded} />}
    </div>
  );
}

function Drawing({ map, selected, onSelect }: { map: Data; selected?: Selected; onSelect: (selected?: Selected) => void }) {
  const [tip, setTip] = useState<Tip>();
  const frame = useRef<HTMLDivElement>(null);
  const scroll = useRef<HTMLDivElement>(null);
  const all = useMemo(() => edges(map), [map]);
  const { width, top, bottom, person, connections, documents, paths } = useMemo(() => layout(map, all), [map, all]);

  // On a narrow screen the map is wider than the page, so begin with the person in view.
  useEffect(() => {
    const box = scroll.current;
    if (box) box.scrollLeft = (box.scrollWidth - box.clientWidth) / 2;
  }, [map]);

  // A connection is shown with only its person. A document is shown with everything that leads to it.
  const shown = all.filter((e) => !selected || (selected.type === 'document' && e.document.id === selected.id));
  const showsConnection = (id: string) => !selected || (selected.type === 'connection' && selected.id === id) || shown.some((e) => e.via === id);
  const showsDocument = (id: string) => !selected || (selected.type === 'document' && selected.id === id);
  const select = (type: Selected['type'], id: string) => {
    setTip(undefined);
    onSelect(selected?.type === type && selected.id === id ? undefined : { type, id });
  };
  const showAll = () => {
    setTip(undefined);
    onSelect(undefined);
  };
  const show = (text: Why, x: number, y: number) => {
    const box = frame.current!.getBoundingClientRect();
    // Stays inside the map, and goes above the pointer in the lower half of the window so that it is not cut off.
    setTip({ ...text, x: Math.max(150, Math.min(x - box.left, box.width - 150)), y: y - box.top, above: y > innerHeight / 2 });
  };
  const line = (key: string, d: string, tone: Tone | 'none', text: Why) => (
    <g
      key={key}
      className="edge"
      role="img"
      tabIndex={0}
      aria-label={[text.title, ...text.lines.map((l) => l.text), text.note].filter(Boolean).join('. ')}
      onPointerMove={(e: PointerEvent) => show(text, e.clientX, e.clientY)}
      onPointerDown={(e: PointerEvent) => show(text, e.clientX, e.clientY)}
      onPointerLeave={(e: PointerEvent) => e.pointerType === 'mouse' && setTip(undefined)}
      onFocus={(e) => {
        const box = e.currentTarget.getBoundingClientRect();
        if (e.currentTarget.matches(':focus-visible')) show(text, box.left + box.width / 2, box.top + box.height / 2);
      }}
      onBlur={() => setTip(undefined)}
    >
      <path className="reach" d={d} />
      <path className={`line ${tone}`} d={d} />
    </g>
  );

  return (
    <div className="drawing" ref={frame} onKeyDown={(e) => e.key === 'Escape' && setTip(undefined)}>
      <div className="scroll" ref={scroll} onScroll={() => setTip(undefined)}>
        <svg
          viewBox={`0 ${top} ${width} ${bottom - top}`}
          role="group"
          aria-label={`Map of the access of ${map.name}`}
          // The empty space around the boxes leads back to the whole map.
          onClick={(e) => e.target === e.currentTarget && showAll()}
        >
          {map.connections.filter((c) => showsConnection(c.id)).map((c) => {
            const to = connections[c.id]!;
            return line(c.id, `M${person.x} ${person.y}L${to.x} ${to.y}`, strongest(c.id, all), what(map, c, all));
          })}
          {shown.map((e) => line(e.id, paths[e.id]!, e.tone, why(map, e)))}
          <Box className="box person" at={person} name={map.name} detail="Person" onPick={showAll} />
          {map.connections.filter((c) => showsConnection(c.id)).map((c) => (
            <Box
              key={c.id}
              className="box connection"
              at={connections[c.id]!}
              // The line to it says where the role applies. In the box, this would only push out the role itself.
              name={c.name.replace(/ across the company$/, '')}
              detail={KINDS[c.type]}
              pressed={selected?.type === 'connection' && selected.id === c.id}
              onPick={() => select('connection', c.id)}
            />
          ))}
          {map.documents.filter((d) => showsDocument(d.id)).map((d) => {
            const open = d.access.some((a) => a.action === 'read' && a.allowed);
            return (
              <Box
                key={d.id}
                className={open ? 'box document' : 'box document locked'}
                at={documents[d.id]!}
                name={d.name}
                detail={open ? 'Open' : 'Locked'}
                pressed={selected?.type === 'document' && selected.id === d.id}
                onPick={() => select('document', d.id)}
              />
            );
          })}
        </svg>
      </div>
      {tip && (
        <div className={tip.above ? 'tip above' : 'tip'} style={{ left: tip.x, top: tip.y }}>
          <strong>{tip.title}</strong>
          <Lines lines={tip.lines} />
          {tip.note && <p className="detail">{tip.note}</p>}
        </div>
      )}
    </div>
  );
}

const FONT = '600 13.5px Inter, system-ui, sans-serif';
const pen = window.document.createElement('canvas').getContext('2d')!;
const fitted = new Map<string, string>();

/** Shortens a name to the width of a box. Counting letters is not enough, because a Chinese one is twice as wide as an i. */
function fit(name: string): string {
  const known = fitted.get(name);
  if (known !== undefined) return known;
  pen.font = FONT;
  const fits = (text: string) => pen.measureText(text).width <= BOX.width - 14;
  let text = name;
  if (!fits(name)) {
    const letters = [...new Intl.Segmenter().segment(name)].map((s) => s.segment);
    while (letters.length > 0 && !fits(`${letters.join('').trimEnd()}…`)) letters.pop();
    text = `${letters.join('').trimEnd()}…`;
  }
  // Until the font has loaded, this measures another one.
  if (window.document.fonts.check(FONT)) fitted.set(name, text);
  return text;
}

type BoxProps = { className: string; at: { x: number; y: number }; name: string; detail: string; pressed?: boolean; onPick: () => void };

function Box({ className, at, name, detail, pressed, onPick }: BoxProps) {
  const button: SVGProps<SVGGElement> = {
    role: 'button',
    tabIndex: 0,
    'aria-pressed': pressed,
    'aria-label': `${name}, ${detail}`,
    onClick: onPick,
    onKeyDown: (e: KeyboardEvent) => {
      if (e.key !== 'Enter' && e.key !== ' ') return;
      e.preventDefault();
      onPick();
    },
  };
  return (
    <g {...button} className={className} transform={`translate(${at.x} ${at.y})`}>
      <title>{name}</title>
      <rect x={-BOX.width / 2} y={-BOX.height / 2} width={BOX.width} height={BOX.height} rx="8" />
      <text y="-3">{fit(name)}</text>
      <text className="small" y="14">
        {detail}
      </text>
    </g>
  );
}

function Lines({ lines }: { lines: Line[] }) {
  return (
    <ul className="checks">
      {lines.map((l, i) => (
        <li key={i} className={l.tone}>
          <span aria-hidden="true">{l.symbol}</span>
          <span>{l.text}</span>
        </li>
      ))}
    </ul>
  );
}

type DetailsProps = { map: Data; selected: Selected; simulation: string; viewAs: string; loaded: number };

/** One sentence about a connection. For a document, the same reasons as on the lines and the full decisions. */
function Details({ map, selected, simulation, viewAs, loaded }: DetailsProps) {
  const all = edges(map);
  const document = selected.type === 'document' ? map.documents.find((d) => d.id === selected.id) : undefined;
  const connection = selected.type === 'connection' ? map.connections.find((c) => c.id === selected.id) : undefined;
  if (!document && !connection) return null;
  if (!document)
    return (
      <section aria-live="polite">
        <p>{what(map, connection!, all).title}</p>
      </section>
    );
  const own: { edge: Edge; text: Why }[] = all.filter((e) => e.document.id === document.id).map((edge) => ({ edge, text: why(map, edge) }));
  return (
    <section aria-labelledby="path" aria-live="polite">
      <h2 id="path">
        {map.name} and {document.name}
      </h2>
      <ul className="routes">
        {own.map(({ edge, text }) => (
          <li key={edge.id}>
            <h3>{edge.via === null ? text.title : `${map.name} → ${text.title}`}</h3>
            <Lines lines={text.lines} />
            {text.note && <p className="detail">{text.note}</p>}
          </li>
        ))}
      </ul>
      <div className="decisions">
        {document.access.map((access) => (
          <Decision
            key={`${map.employee} ${document.id} ${access.action} ${loaded}`}
            simulation={simulation}
            viewAs={viewAs}
            employee={map.employee}
            name={map.name}
            document={document.id}
            access={access}
          />
        ))}
      </div>
    </section>
  );
}
