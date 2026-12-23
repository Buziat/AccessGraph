import { useEffect, useId, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import * as api from './api';
import type { Result, Step } from './api';
import { describe, interpret, isUnknown } from './explain';
import { Failed, Waiting } from './Status';

/** The employee is whose access this is, and the name is theirs. */
type Props = { simulation: string; viewAs: string; employee: string; name: string; document: string; access: api.Access };

/** Explains one decision. */
export function Decision({ simulation, viewAs, employee, name, document, access }: Props) {
  const [result, setResult] = useState<Result>();
  const [error, setError] = useState<string>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let current = true;
    api.explain(simulation, viewAs, employee, document, access).then(
      (r) => current && setResult(r),
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, viewAs, employee, document, access, attempt]);

  const retry = () => {
    setError(undefined);
    setAttempt(attempt + 1);
  };
  if (error) return <Failed message={error} onRetry={retry} />;
  if (!result) return <Waiting />;
  const { administrator, reason, required, grants } = interpret(name, result);
  const permitted = result.decision === 'PERMIT';
  return (
    <article className={permitted ? 'permit' : 'deny'}>
      <h3>
        {permitted ? '✓' : '✕'} {name} {permitted ? 'can' : 'cannot'} {access.action} this
      </h3>
      <Checks title="Required rules" checks={required} />
      <Checks title="Ways to get access" checks={grants} />
      <Hint label={`Why was this ${permitted ? 'approved' : 'denied'}?`}>
        <p>{reason}</p>
        {!administrator && (
          <>
            <p>
              <strong>Required rules</strong> hold for everyone except admins. If one is not met, or cannot be checked, access is
              denied, unless an approved exception goes past it.
            </p>
            <p>
              <strong>Ways to get access</strong> need only one match. With no match, access is denied.
            </p>
          </>
        )}
      </Hint>
    </article>
  );
}

function Checks({ title, checks }: { title: string; checks: Step[] }) {
  if (checks.length === 0) return null;
  return (
    <>
      <h4>{title}</h4>
      <ul className="checks">
        {checks.map((check, i) => {
          const { symbol, text, tone } = describe(check);
          return (
            <li key={i} className={tone}>
              <span aria-hidden="true">{symbol}</span>
              <span>{check.name}</span>
              {isUnknown(check) ? (
                <Hint label={text}>
                  {check.missing.map((m) => (
                    <p key={m}>{m}</p>
                  ))}
                  <p>{check.kind === 'GRANT' ? 'So this way cannot give access.' : 'So this rule counts as not met.'}</p>
                </Hint>
              ) : (
                // The dash already says that a way does not match.
                <span className={tone === 'neutral' ? 'unseen' : 'outcome'}>{text}</span>
              )}
            </li>
          );
        })}
      </ul>
    </>
  );
}

/** Words that explain themselves when pointed at, focused or tapped. */
function Hint({ label, children }: { label: string; children: ReactNode }) {
  const [open, setOpen] = useState(false);
  const [above, setAbove] = useState<number>();
  const bubble = useRef<HTMLDivElement>(null);
  const touched = useRef(false);
  const id = useId();
  // Goes above the words when it would not fit below them in the window.
  useLayoutEffect(() => {
    const box = bubble.current;
    if (!box) return setAbove(undefined);
    const words = box.parentElement!.getBoundingClientRect();
    const fits = words.bottom + box.offsetHeight <= innerHeight || words.top < box.offsetHeight;
    setAbove(fits ? undefined : box.closest('article')!.getBoundingClientRect().bottom - words.top);
  }, [open]);
  return (
    <div
      className="hint"
      onPointerEnter={(e) => e.pointerType === 'mouse' && setOpen(true)}
      onPointerLeave={(e) => e.pointerType === 'mouse' && setOpen(false)}
      onKeyDown={(e) => e.key === 'Escape' && setOpen(false)}
    >
      <button
        type="button"
        aria-expanded={open}
        aria-describedby={open ? id : undefined}
        onPointerDown={(e) => (touched.current = e.pointerType !== 'mouse')}
        onFocus={(e) => e.currentTarget.matches(':focus-visible') && setOpen(true)}
        onBlur={() => setOpen(false)}
        // A mouse has already opened it by getting here.
        onClick={() => setOpen(!touched.current || !open)}
      >
        {label}
      </button>
      {open && (
        <div className="bubble" id={id} role="tooltip" ref={bubble} style={{ bottom: above }}>
          {children}
        </div>
      )}
    </div>
  );
}
