import { useEffect, useState } from 'react';
import { AccessMap } from './AccessMap';
import { Admin, SECTIONS, type Section } from './Admin';
import * as api from './api';
import type { Company, Doc, Person, Profile } from './api';
import { Avatar } from './Avatar';
import { Documents } from './Documents';
import { Reset } from './Reset';
import { CurrentAccess, History } from './Review';
import { slug } from './route';
import { Failed, Waiting } from './Status';

/** Without an employee, this is for the visitor, who may change everything and has no documents of their own. */
type Props = {
  simulation: string;
  employee?: string;
  /** The part of the menu to show, as in the address. */
  page?: string;
  onPage: (page: string) => void;
  loaded: number;
  onChanged: () => void;
  onGone?: () => void;
};
type Page = 'view documents' | 'map' | 'access' | 'history' | Section;
type Item = { page: Page; text: string; count?: number };

/** Loaded together, so that the page never mixes two moments. The company is null for someone who can change nothing. */
type View = { loaded: number; people: Person[]; profile: Profile | null; permissions: string[]; documents: Doc[]; company: Company | null };

const VISITOR = 'visitor';

/** One page with a menu of everything that this employee can view and change. */
export function Workspace({ simulation, employee, page, onPage, loaded, onChanged, onGone }: Props) {
  const viewAs = employee ?? VISITOR;
  const [view, setView] = useState<View>();
  const [resetting, setResetting] = useState(false);
  const [error, setError] = useState<string>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let current = true;
    async function load() {
      const people = await api.getPeople(simulation);
      if (!current) return;
      // This person was removed, perhaps by themselves.
      if (employee && !people.some((p) => p.id === employee)) return onGone?.();
      const [profile, permissions, documents] = await Promise.all([
        employee ? api.getProfile(simulation, employee) : null,
        api.getPermissions(simulation, viewAs),
        employee ? api.getDocuments(simulation, employee) : [],
      ]);
      // Inspecting access is not a change, so on its own it needs none of this.
      const company = permissions.some((p) => p !== 'inspect_access') ? await api.getCompany(simulation, viewAs) : null;
      // Ignores a slow answer from before the latest change.
      if (!current) return;
      setView({ loaded, people, profile, permissions, documents, company });
      setError(undefined);
    }
    load().catch((e: Error) => current && setError(e.message));
    return () => {
      current = false;
    };
    // onGone only leaves this page, so a new one is no reason to load again.
  }, [simulation, employee, viewAs, loaded, attempt]);

  const retry = () => {
    setError(undefined);
    setAttempt(attempt + 1);
  };
  if (error) return <Failed message={error} onRetry={retry} />;
  if (!view) return <Waiting />;
  const { people, profile, permissions, documents, company } = view;

  const inspects = permissions.includes('inspect_access');
  const everyone: Item[] = [
    { page: 'access', text: 'Current access' },
    { page: 'history', text: 'History' },
  ];
  const canView: Item[] = [
    ...(employee ? ([{ page: 'view documents', text: 'Documents' }, { page: 'map', text: 'Access map' }] satisfies Item[]) : []),
    ...(inspects ? everyone : []),
  ];
  // Requests are for the employees to answer. The visitor can still end what came of one.
  const sections = employee
    ? SECTIONS
    : SECTIONS.map((s): (typeof SECTIONS)[number] => (s.section === 'Requests' ? { section: 'Exceptions', text: 'Exceptions' } : s))
        .filter((s) => s.section !== 'Exceptions' || !!company?.exceptions.length);
  const canChange: Item[] = company
    ? sections.filter(({ needs }) => !needs || needs.some((p) => permissions.includes(p))).map(({ section, text }) => ({
        page: section,
        text,
        count: section === 'Requests' ? company.requests.length : 0,
      }))
    : [];
  // A change can take away the page that someone is on.
  const shown = [...canView, ...canChange].find((i) => slug(i.page) === page)?.page ?? (employee ? 'view documents' : 'Departments');
  const list = (items: Item[]) =>
    items.map(({ page, text, count }) => (
      <button key={page} aria-pressed={page === shown} onClick={() => onPage(slug(page))}>
        {text}
        {!!count && <span className="count">{count}</span>}
      </button>
    ));
  const props = { simulation, viewAs, loaded: view.loaded, onChanged };
  return (
    <main className={employee ? 'workspace' : 'workspace editing'} aria-busy={view.loaded !== loaded}>
      {!employee && <p className="note">This menu is outside the company simulation. No employee rules apply here.</p>}
      <section className="menu" aria-label={profile ? profile.name : 'Edit company'}>
        {!profile && <h2 className="unseen">Edit company</h2>}
        {profile && (
          <div className="who">
            <Avatar name={profile.name} large />
            <h2 id="whose">{profile.name}</h2>
          </div>
        )}
        <nav className="sections" aria-label={profile ? `What ${profile.name} can do` : 'What you can edit'}>
          {employee && <h3>Can view</h3>}
          {employee && list(canView)}
          {employee && canChange.length > 0 && <h3>Can change</h3>}
          {list(canChange)}
          {!employee && <h3>Overview</h3>}
          {!employee && list(canView)}
          {!employee && <button onClick={() => setResetting(true)}>Reset company</button>}
        </nav>
      </section>
      {resetting && <Reset simulation={simulation} onClose={() => setResetting(false)} onDone={onChanged} />}
      {profile && <ProfileCard profile={profile} />}
      <div className="content">
        {shown === 'view documents' && employee && profile && (
          <Documents {...props} name={profile.name} documents={documents} />
        )}
        {shown === 'map' && <AccessMap {...props} people={inspects ? people : []} />}
        {shown === 'access' && <CurrentAccess {...props} />}
        {shown === 'history' && <History {...props} />}
        {company && shown !== 'view documents' && shown !== 'map' && shown !== 'access' && shown !== 'history' && (
          <Admin key={shown} {...props} company={company} permissions={permissions} section={shown} />
        )}
      </div>
    </main>
  );
}

function ProfileCard({ profile }: { profile: Profile }) {
  // One entry for each role, with every place it applies to.
  const roles = new Map<string, string[]>();
  for (const { role, scope } of profile.roles) roles.set(role, [...(roles.get(role) ?? []), scope ?? 'Whole company']);
  return (
    <section className="profile" aria-labelledby="profile">
      <h2 id="profile">About {profile.name}</h2>
      <dl>
        <Names title="Departments" names={profile.departments} />
        <Names title="Projects" names={profile.projects} />
        <div>
          <dt>Roles</dt>
          {roles.size === 0 && <dd>None</dd>}
          {[...roles].map(([role, places]) => (
            <dd key={role}>
              {role} <span>{places.join(', ')}</span>
            </dd>
          ))}
        </div>
        {profile.attributes.map((a) => (
          <div key={a.label}>
            <dt>{a.label}</dt>
            <dd className={a.value === null ? 'missing' : undefined}>{format(a.value)}</dd>
          </div>
        ))}
      </dl>
    </section>
  );
}

function Names({ title, names }: { title: string; names: string[] }) {
  return (
    <div>
      <dt>{title}</dt>
      <dd>{names.join(', ') || 'None'}</dd>
    </div>
  );
}

function format(value: unknown): string {
  if (value === null) return 'No record';
  if (typeof value === 'boolean') return value ? 'Yes' : 'No';
  return Array.isArray(value) ? value.map(format).join(', ') || 'None' : String(value);
}
