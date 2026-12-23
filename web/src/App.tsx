import { useEffect, useState } from 'react';
import * as api from './api';
import { Admin, Confirm, type Proposal } from './Admin';
import { Review } from './Review';
import type { Check, Doc, Person, Profile, Result } from './api';
import { approval } from './effects';
import { describe, interpret } from './explain';
import { Start, type Go, type Section } from './Start';

const ADMINISTRATION: Record<string, string> = {
  approve_access: 'Answer access requests',
  approve_members: 'Approve new members',
  approve_roles: 'Approve new roles',
  assign_roles: 'Assign roles',
  bypass_rules: 'Let exceptions past required rules',
  define_facts: 'Define facts about people',
  edit_attributes: 'Record facts about people',
  edit_documents: 'Manage documents',
  edit_organization: 'Change departments',
  edit_people: 'Manage people',
  edit_policies: 'Edit policies',
  inspect_access: "Inspect other people's access",
};

/** Everything one person sees, loaded together so that the page never mixes two people. */
type View = { viewAs: string; loaded: number; profile: Profile; permissions: string[]; documents: Doc[] };

type Screen = 'Start' | 'Documents' | 'Administration' | 'Review';

const canOpen = (doc: Doc) => doc.access.some((a) => a.action === 'read' && a.allowed);

const firstChoice = (people: Person[]) => (people.find((p) => p.id === 'sally') ?? people[0])?.id ?? '';

export function App({ simulation, people: initial }: { simulation: string; people: Person[] }) {
  const [people, setPeople] = useState(initial);
  const [viewAs, setViewAs] = useState(() => firstChoice(initial));
  const [version, setVersion] = useState(0);
  const [chosen, setScreen] = useState<Screen>('Start');
  const [section, setSection] = useState<Section>();
  const [view, setView] = useState<View>();
  const [selected, setSelected] = useState<string>();
  const [proposal, setProposal] = useState<Proposal>();
  const [error, setError] = useState<string>();

  useEffect(() => {
    let current = true;
    async function load() {
      const everyone = await api.getPeople(simulation);
      if (!everyone.some((p) => p.id === viewAs)) {
        // This person was removed, perhaps by themselves.
        if (!current) return;
        setPeople(everyone);
        setViewAs(firstChoice(everyone));
        return;
      }
      const [profile, permissions, documents] = await Promise.all([
        api.getProfile(simulation, viewAs),
        api.getPermissions(simulation, viewAs),
        api.getDocuments(simulation, viewAs),
      ]);
      // Ignores a slow answer about someone who is no longer selected.
      if (!current) return;
      setPeople(everyone);
      setView({ viewAs, loaded: version, profile, permissions, documents });
      setError(undefined);
    }
    load().catch((e: Error) => {
      if (!current) return;
      setView(undefined);
      setError(e.message);
    });
    return () => {
      current = false;
    };
  }, [simulation, viewAs, version]);

  async function reset() {
    try {
      await api.reset(simulation);
      setVersion((v) => v + 1);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const go: Go = (person, to) => {
    setViewAs(person);
    setSelected(to?.document);
    setSection(to?.section);
    setScreen(to?.section ? 'Administration' : 'Documents');
  };

  const document = view?.documents.find((d) => d.id === selected);
  const screens: Screen[] = ['Start', 'Documents'];
  // Inspecting access is not a change, so on its own it opens only the review.
  if (view?.permissions.some((p) => p !== 'inspect_access')) screens.push('Administration');
  if (view?.permissions.includes('inspect_access')) screens.push('Review');
  const screen = screens.includes(chosen) ? chosen : 'Documents';
  return (
    <>
      <header>
        <h1>AccessGraph</h1>
        <nav aria-label="Screens">
          {screens.map((s) => (
            <button key={s} aria-pressed={s === screen} onClick={() => setScreen(s)}>
              {s}
            </button>
          ))}
        </nav>
        <label>
          View as
          <select
            value={viewAs}
            onChange={(e) => {
              setViewAs(e.target.value);
              // The opening screen looks the same for everyone, so go where the choice can be seen.
              if (screen === 'Start') setScreen('Documents');
            }}
          >
            {people.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name}
              </option>
            ))}
          </select>
        </label>
        <button onClick={reset}>Reset company</button>
      </header>
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}
      {view && screen === 'Start' && <Start simulation={simulation} loaded={view.loaded} onGo={go} />}
      {view && screen === 'Administration' && (
        <Admin
          key={view.viewAs}
          loaded={view.loaded}
          simulation={simulation}
          viewAs={view.viewAs}
          permissions={view.permissions}
          section={section}
          onSection={setSection}
          onChanged={() => setVersion((v) => v + 1)}
        />
      )}
      {view && screen === 'Review' && (
        <Review
          key={view.viewAs}
          loaded={view.loaded}
          simulation={simulation}
          viewAs={view.viewAs}
          onChanged={() => setVersion((v) => v + 1)}
        />
      )}
      {view && screen === 'Documents' && (
        <main aria-busy={view.viewAs !== viewAs}>
          <ProfileCard profile={view.profile} permissions={view.permissions} />
          <section aria-labelledby="documents">
            <h2 id="documents">Documents {view.profile.name} can see</h2>
            {view.documents.length === 0 && <p>There are no documents to show.</p>}
            <ul className="documents">
              {view.documents.map((d) => (
                <li key={d.id}>
                  <button
                    className={canOpen(d) ? 'document' : 'document locked'}
                    aria-pressed={d.id === selected}
                    onClick={() => setSelected(d.id)}
                  >
                    <span className="name">{d.name}</span>
                    <span className="detail">
                      {d.type}, {d.sensitivity}
                    </span>
                    <span className="status">{canOpen(d) ? 'Open' : '🔒 Locked'}</span>
                  </button>
                </li>
              ))}
            </ul>
          </section>
          <section aria-labelledby="access" aria-live="polite">
            <h2 id="access">{document ? document.name : 'Access details'}</h2>
            {document && !canOpen(document) && <Ask name={view.profile.name} document={document} onAsk={setProposal} />}
            {document ? (
              document.access.map((access) => (
                <Decision
                  key={`${view.viewAs} ${document.id} ${access.action} ${version}`}
                  simulation={simulation}
                  viewAs={view.viewAs}
                  name={view.profile.name}
                  document={document.id}
                  access={access}
                />
              ))
            ) : (
              <p>Choose a document to see what {view.profile.name} can do with it, and why.</p>
            )}
          </section>
          {proposal && (
            <Confirm
              simulation={simulation}
              viewAs={view.viewAs}
              proposal={proposal}
              onClose={() => setProposal(undefined)}
              onChanged={() => setVersion((v) => v + 1)}
            />
          )}
        </main>
      )}
    </>
  );
}

/** Asks for an exception to read a locked document, or shows who the request waits for. */
function Ask({ name, document, onAsk }: { name: string; document: Doc; onAsk: (proposal: Proposal) => void }) {
  const { request } = document;
  if (!request)
    return (
      <button
        onClick={() =>
          onAsk({ title: `Ask for ${name} to read ${document.name}`, change: { type: 'request_access', document: document.id } })
        }
      >
        Request access
      </button>
    );
  const { employee, role, scopeType, scope } = request;
  return (
    <p>
      {name} asked to read this. Waiting for {approval(request.approvers)}.{' '}
      <button
        onClick={() =>
          onAsk({
            title: `Take back ${request.text}`,
            change: { type: 'decline', employee, role, scopeType, scope, document: document.id },
          })
        }
      >
        Take back
      </button>
    </p>
  );
}

function ProfileCard({ profile, permissions }: { profile: Profile; permissions: string[] }) {
  return (
    <section aria-labelledby="profile">
      <h2 id="profile">{profile.name}</h2>
      <dl>
        <dt>Departments</dt>
        <dd>{profile.departments.join(', ') || 'None'}</dd>
        <dt>Projects</dt>
        <dd>{profile.projects.join(', ') || 'None'}</dd>
        <dt>Roles</dt>
        {profile.roles.length === 0 && <dd>None</dd>}
        {profile.roles.map((r) => (
          <dd key={`${r.role} ${r.scope}`}>
            {r.role} <span className="detail">{r.scope ? `of ${r.scope}` : 'across the company'}</span>
          </dd>
        ))}
        {profile.attributes.map((a) => [
          <dt key={a.label}>{a.label}</dt>,
          <dd key={`${a.label} value`} className={a.value === null ? 'missing' : undefined}>
            {format(a.value)}
          </dd>,
        ])}
        <dt>Administration</dt>
        {permissions.length === 0 && <dd>None</dd>}
        {permissions.map((p) => (
          <dd key={p}>{ADMINISTRATION[p] ?? p}</dd>
        ))}
      </dl>
    </section>
  );
}

function format(value: unknown): string {
  if (value === null) return 'No record';
  if (typeof value === 'boolean') return value ? 'Yes' : 'No';
  return Array.isArray(value) ? value.map(format).join(', ') || 'None' : String(value);
}

type DecisionProps = { simulation: string; viewAs: string; name: string; document: string; access: api.Access };

function Decision({ simulation, viewAs, name, document, access }: DecisionProps) {
  const [result, setResult] = useState<Result>();
  const [error, setError] = useState<string>();

  useEffect(() => {
    let current = true;
    api.explain(simulation, viewAs, document, access).then(
      (r) => current && setResult(r),
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, viewAs, document, access]);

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
            {notApplicable.map((c) => (
              <li key={c.name}>{c.name}</li>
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
        {checks.map((check) => {
          const { symbol, text, tone } = describe(check);
          return (
            <li key={check.name} className={tone}>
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
