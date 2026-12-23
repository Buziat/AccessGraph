import { useEffect, useState } from 'react';
import { Confirm, type Proposal } from './Admin';
import * as api from './api';
import type { Change, HistoryEvent, Report } from './api';
import { approval, rights } from './effects';
import { Failed, Waiting } from './Status';

type Props = { simulation: string; viewAs: string; loaded: number; onChanged: () => void };

/** Loads something again after every change. The old answer stays until the new one is there. */
function useLatest<T>(load: () => Promise<T>, simulation: string, viewAs: string, loaded: number) {
  const [data, setData] = useState<T>();
  const [error, setError] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let current = true;
    load().then(
      (d) => {
        if (!current) return;
        setData(d);
        setError(undefined);
      },
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
    // What to load depends only on these.
  }, [simulation, viewAs, loaded, attempt]);
  const retry = () => {
    setError(undefined);
    setAttempt(attempt + 1);
  };
  return { data, error, setError, retry };
}

/** Shows what everyone holds. */
export function CurrentAccess({ simulation, viewAs, loaded }: Omit<Props, 'onChanged'>) {
  const { data, error, retry } = useLatest(() => api.getReport(simulation, viewAs), simulation, viewAs, loaded);
  if (error) return <Failed message={error} onRetry={retry} />;
  if (!data) return <Waiting />;
  return (
    <div className="review">
      <Everyone report={data} />
    </div>
  );
}

/** Shows how it came about. Undoing something is a normal change with its own preview. */
export function History({ simulation, viewAs, loaded, onChanged }: Props) {
  const { data, error, setError, retry } = useLatest(() => api.getHistory(simulation, viewAs), simulation, viewAs, loaded);
  const [proposal, setProposal] = useState<Proposal>();

  if (error) return <Failed message={error} onRetry={retry} />;
  if (!data) return <Waiting />;

  async function undo(event: HistoryEvent) {
    const { person, role, scopeType, scope } = event;
    if (!person || !role || !scopeType) return;
    try {
      const change: Change =
        event.kind === 'ROLE_GIVEN'
          ? { type: 'remove_role', employee: person, role, scopeType, scope }
          : {
              type: 'set_giving',
              employee: person,
              // Everything they may give out now, except this one.
              roles: ((await api.getCompany(simulation, viewAs)).people[person]?.mayGive ?? []).filter((r) => r !== role),
            };
      setProposal({ title: `Undo “${event.text}”`, change });
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <div className="review">
      <Events events={data} onUndo={undo} />
      {proposal && (
        <Confirm
          simulation={simulation}
          viewAs={viewAs}
          proposal={proposal}
          onClose={() => setProposal(undefined)}
          onChanged={onChanged}
        />
      )}
    </div>
  );
}

function access(actions: string[]): string {
  if (actions.length === 0) return 'Hidden';
  const uses = actions.filter((a) => a !== 'discover');
  return uses.length === 0 ? 'Locked' : uses.map((u) => u[0]?.toUpperCase() + u.slice(1)).join(', ');
}

function Everyone({ report }: { report: Report }) {
  return (
    <section aria-labelledby="everyone">
      <h2 id="everyone" className="unseen">
        Current access
      </h2>
      {/* Can be focused, so that the arrow keys can scroll it. */}
      <div className="scroll" role="region" aria-label="Table of everyone’s access" tabIndex={0}>
        <table>
          <thead>
            <tr>
              <th scope="col">Person</th>
              <th scope="col">Roles</th>
              <th scope="col">Departments and projects</th>
              {report.documents.map((d) => (
                <th key={d.id} scope="col">
                  {d.name}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {report.people.map((p) => (
              <tr key={p.id}>
                <th scope="row">{p.name}</th>
                <td>{p.roles.map((r) => <div key={r}>{r}</div>)}</td>
                <td>{[...p.departments, ...p.projects].join(', ')}</td>
                {p.access.map((actions, i) => (
                  <td key={report.documents[i]?.id} className={actions.length > 1 ? 'open' : 'closed'}>
                    {access(actions)}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {report.people.some((p) => p.exceptions.length > 0) && <h3>Exceptions</h3>}
      <ul>
        {report.people.flatMap((p) =>
          p.exceptions.map((e) => (
            <li key={`${p.id} ${e}`}>
              <strong>{p.name}</strong> can read {e}.
            </li>
          )),
        )}
      </ul>
      <h3>Administrative rights</h3>
      <ul className="rights">
        {report.people
          .filter((p) => p.administrator || p.rights.length > 0)
          .map((p) => (
            <li key={p.id}>
              <h4>{p.name}</h4>
              <dl>
                {(p.administrator ? [{ title: 'Can', items: ['do everything'] }] : rights(p.rights)).map(({ title, items }) => (
                  <div key={title}>
                    <dt>{title}</dt>
                    <dd>{items.join(', ')}</dd>
                  </div>
                ))}
              </dl>
            </li>
          ))}
      </ul>
    </section>
  );
}

function Events({ events, onUndo }: { events: HistoryEvent[]; onUndo: (event: HistoryEvent) => void }) {
  const [by, setBy] = useState('');
  // Asking for something counts too. Otherwise a role someone asked for would show only under whoever approved it.
  const names = [...new Set(events.flatMap((e) => [e.actor, ...(e.askedBy ? [e.askedBy] : [])]))].sort();
  const person = names.includes(by) ? by : '';
  const shown = events.filter((e) => !person || e.actor === person || e.askedBy === person);
  return (
    <section aria-labelledby="history">
      <h2 id="history" className="unseen">
        History
      </h2>
      <div className="filters">
        <label>
          Done or asked for by
          <select value={person} onChange={(e) => setBy(e.target.value)}>
            <option value="">Anyone</option>
            {names.map((n) => (
              <option key={n}>{n}</option>
            ))}
          </select>
        </label>
      </div>
      {shown.length === 0 && <p>Nothing has changed yet.</p>}
      <ul className="rows">
        {shown.map((e, i) => (
          <li key={events.length - i}>
            <span>
              {e.text}
              <br />
              <span className="detail">
                {new Date(e.at).toLocaleString()} by {e.actor}
                {e.askedBy && `, asked for by ${e.askedBy}`}
                {e.steppedInFor.length > 0 && <strong>, stepping in for {approval(e.steppedInFor)}</strong>}
              </span>
            </span>
            {e.inEffect && (
              <button aria-label={`Undo ${e.text}`} onClick={() => onUndo(e)}>
                Undo
              </button>
            )}
          </li>
        ))}
      </ul>
    </section>
  );
}
