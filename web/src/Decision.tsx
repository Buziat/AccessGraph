import { useEffect, useState } from 'react';
import * as api from './api';
import type { Check, Result } from './api';
import { describe, interpret } from './explain';

/** The employee is whose access this is, and the name is theirs. */
type Props = { simulation: string; viewAs: string; employee: string; name: string; document: string; access: api.Access };

/** Explains one decision. */
export function Decision({ simulation, viewAs, employee, name, document, access }: Props) {
  const [result, setResult] = useState<Result>();
  const [error, setError] = useState<string>();

  useEffect(() => {
    let current = true;
    api.explain(simulation, viewAs, employee, document, access).then(
      (r) => current && setResult(r),
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, viewAs, employee, document, access]);

  if (error) return <p className="error">{error}</p>;
  if (!result) return null;
  const { reason, required, grants, notApplicable } = interpret(name, result);
  const permitted = result.decision === 'PERMIT';
  return (
    <article className={permitted ? 'permit' : 'deny'}>
      <h3>
        {permitted ? '✓' : '✕'} {name} {permitted ? 'can' : 'cannot'} {access.action} this
      </h3>
      <p>{reason}</p>
      <Checks title="Required rules" note="All of these must be met." checks={required} />
      <Checks title="Ways to get access" note="One match is enough." checks={grants} />
      {notApplicable.length > 0 && (
        <details>
          <summary>Policies that do not apply here ({notApplicable.length})</summary>
          <ul>
            {notApplicable.map((c, i) => (
              <li key={i}>{c.name}</li>
            ))}
          </ul>
        </details>
      )}
    </article>
  );
}

function Checks({ title, note, checks }: { title: string; note: string; checks: Check[] }) {
  if (checks.length === 0) return null;
  return (
    <>
      <h4>
        {title} <span className="detail">{note}</span>
      </h4>
      <ul className="checks">
        {checks.map((check, i) => {
          const { symbol, text, tone } = describe(check);
          return (
            <li key={i} className={tone}>
              <span aria-hidden="true">{symbol}</span>
              <span>{check.name}</span>
              <span className="outcome">{text}</span>
            </li>
          );
        })}
      </ul>
    </>
  );
}
