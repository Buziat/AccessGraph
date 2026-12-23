import { useEffect, useRef, useState } from 'react';
import * as api from './api';
import { ApiError } from './api';
import type { Change, Company, JoinRequest, Preview, RoleAssignment } from './api';
import { approval, byPerson, summary } from './effects';
import { byName, type Propose } from './propose';
import { Choices, Documents, formKey, People } from './Records';

type Proposal = { title: string; change: Change };
type Props = { simulation: string; viewAs: string; loaded: number; permissions: string[]; onChanged: () => void };

/** The number in loaded goes up after every change, which loads the company again. */
export function Admin({ simulation, viewAs, loaded, permissions, onChanged }: Props) {
  const [company, setCompany] = useState<Company>();
  const [error, setError] = useState<string>();
  const [proposal, setProposal] = useState<Proposal>();

  useEffect(() => {
    let current = true;
    api.getCompany(simulation, viewAs).then(
      (c) => {
        if (!current) return;
        setCompany(c);
        setError(undefined);
      },
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, viewAs, loaded]);

  if (error) return <p className="error">{error}</p>;
  if (!company) return null;
  const propose: Propose = (title, change) => setProposal({ title, change });
  return (
    <main className="admin">
      <Requests requests={company.requests} propose={propose} />
      {permissions.includes('edit_organization') && <Departments company={company} propose={propose} />}
      {permissions.includes('edit_people') && <People company={company} propose={propose} />}
      {permissions.includes('assign_roles') && <Roles company={company} propose={propose} />}
      {permissions.includes('edit_documents') && <Documents company={company} propose={propose} />}
      {permissions.includes('edit_policies') && <Delegation company={company} propose={propose} />}
      {permissions.includes('edit_policies') && <Policies company={company} propose={propose} />}
      {proposal && (
        <Confirm
          simulation={simulation}
          viewAs={viewAs}
          proposal={proposal}
          onClose={() => setProposal(undefined)}
          onChanged={onChanged}
        />
      )}
    </main>
  );
}

/** People who are waiting to join a department or project. */
function Requests({ requests, propose }: { requests: JoinRequest[]; propose: Propose }) {
  const answer = (type: 'approve_join' | 'decline_join', r: JoinRequest): Change => ({
    type,
    employee: r.employee,
    placeType: r.placeType,
    place: r.place,
  });
  return (
    <section aria-labelledby="requests">
      <h2 id="requests">Requests to join</h2>
      {requests.length === 0 && <p>Nothing is waiting.</p>}
      <ul className="rows">
        {requests.map((r) => {
          const joining = `${r.name} joining ${r.placeName}`;
          return (
            <li key={`${r.employee} ${r.placeType} ${r.place}`}>
              <span>
                {joining}
                <br />
                <span className="detail">
                  {r.canApprove ? `Asked by ${r.requestedBy}` : `Waiting for ${approval(r.approvers)}`}
                </span>
              </span>
              <span className="answers">
                {r.canApprove && (
                  <button aria-label={`Approve ${joining}`} onClick={() => propose(`Approve ${joining}`, answer('approve_join', r))}>
                    Approve
                  </button>
                )}
                <button
                  aria-label={`${r.canApprove ? 'Decline' : 'Take back'} ${joining}`}
                  onClick={() =>
                    propose(`${r.canApprove ? 'Decline' : 'Take back the request for'} ${joining}`, answer('decline_join', r))
                  }
                >
                  {r.canApprove ? 'Decline' : 'Take back'}
                </button>
              </span>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

function Departments({ company, propose }: { company: Company; propose: Propose }) {
  const departments = byName(company.departments);
  const [department, setDepartment] = useState(departments[0]?.[0] ?? '');
  const [parent, setParent] = useState(company.departments[department]?.parent ?? '');
  const name = (id: string) => company.departments[id]?.name ?? id;

  return (
    <section aria-labelledby="departments">
      <h2 id="departments">Departments</h2>
      <Tree company={company} parent={null} />
      <form
        onSubmit={(e) => {
          e.preventDefault();
          propose(parent ? `Move ${name(department)} under ${name(parent)}` : `Move ${name(department)} to the top level`, {
            type: 'move_department',
            department,
            parent: parent || null,
          });
        }}
      >
        <label>
          Move
          <select
            value={department}
            onChange={(e) => {
              setDepartment(e.target.value);
              setParent(company.departments[e.target.value]?.parent ?? '');
            }}
          >
            {departments.map(([id, d]) => (
              <option key={id} value={id}>
                {d.name}
              </option>
            ))}
          </select>
        </label>
        <label>
          Under
          <select value={parent} onChange={(e) => setParent(e.target.value)}>
            <option value="">Nothing (top level)</option>
            {departments
              .filter(([id]) => id !== department)
              .map(([id, d]) => (
                <option key={id} value={id}>
                  {d.name}
                </option>
              ))}
          </select>
        </label>
        <button disabled={parent === (company.departments[department]?.parent ?? '')}>Preview</button>
      </form>
    </section>
  );
}

function Tree({ company, parent }: { company: Company; parent: string | null }) {
  const children = byName(company.departments).filter(([, d]) => d.parent === parent);
  if (children.length === 0) return null;
  return (
    <ul className="tree">
      {children.map(([id, d]) => (
        <li key={id}>
          {d.name}
          <Tree company={company} parent={id} />
        </li>
      ))}
    </ul>
  );
}

function Roles({ company, propose }: { company: Company; propose: Propose }) {
  const people = byName(company.people);
  const roles = roleNames(company).filter(([id]) => company.assignableRoles.includes(id));
  const [chosen, setPerson] = useState(people[0]?.[0] ?? '');
  const person = company.people[chosen] ? chosen : (people[0]?.[0] ?? '');
  const [chosenRole, setRole] = useState('');
  const role = roles.some(([id]) => id === chosenRole) ? chosenRole : (roles[0]?.[0] ?? '');
  const [scope, setScope] = useState('COMPANY');
  const employee = company.people[person];
  const assigned = employee?.roles ?? [];

  const describeRole = (r: RoleAssignment) => {
    const place =
      r.type === 'COMPANY'
        ? 'across the company'
        : `of ${(r.type === 'DEPARTMENT' ? company.departments : company.projects)[r.scope ?? '']?.name ?? r.scope}`;
    return `${company.roles[r.role] ?? r.role} ${place}`;
  };
  const roleChange = (type: 'assign_role' | 'remove_role', r: RoleAssignment): Change => ({
    type,
    employee: person,
    role: r.role,
    scopeType: r.type,
    scope: r.scope,
  });

  return (
    <section aria-labelledby="roles">
      <h2 id="roles">Roles</h2>
      <label>
        Person
        <select value={person} onChange={(e) => setPerson(e.target.value)}>
          {people.map(([id, p]) => (
            <option key={id} value={id}>
              {p.name}
            </option>
          ))}
        </select>
      </label>
      <ul className="rows">
        {assigned.length === 0 && <li>No roles</li>}
        {assigned.map((r) => (
          <li key={describeRole(r)}>
            <span>{describeRole(r)}</span>
            {company.assignableRoles.includes(r.role) && (
              <button
                aria-label={`Remove ${describeRole(r)}`}
                onClick={() => propose(`Remove ${describeRole(r)} from ${employee?.name}`, roleChange('remove_role', r))}
              >
                Remove
              </button>
            )}
          </li>
        ))}
      </ul>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const [type, id] = scope.split(':', 2);
          const added = { role, type: type as RoleAssignment['type'], scope: id ?? null };
          propose(`Make ${employee?.name} ${describeRole(added)}`, roleChange('assign_role', added));
        }}
      >
        <label>
          Add
          <select value={role} onChange={(e) => setRole(e.target.value)}>
            {roles.map(([id, { name }]) => (
              <option key={id} value={id}>
                {name}
              </option>
            ))}
          </select>
        </label>
        <label>
          For
          <select value={scope} onChange={(e) => setScope(e.target.value)}>
            <option value="COMPANY">The whole company</option>
            <optgroup label="Departments">
              {byName(company.departments).map(([id, d]) => (
                <option key={id} value={`DEPARTMENT:${id}`}>
                  {d.name}
                </option>
              ))}
            </optgroup>
            <optgroup label="Projects">
              {byName(company.projects).map(([id, p]) => (
                <option key={id} value={`PROJECT:${id}`}>
                  {p.name}
                </option>
              ))}
            </optgroup>
          </select>
        </label>
        <button>Preview</button>
      </form>
    </section>
  );
}

const roleNames = (company: Company) =>
  byName(Object.fromEntries(Object.entries(company.roles).map(([id, name]) => [id, { name }])));

/** Sets which roles the holders of a role may give out. The administrator role is never offered. */
function Delegation({ company, propose }: { company: Company; propose: Propose }) {
  const delegations = company.delegations ?? {};
  const roles = roleNames(company).filter(([id]) => id in delegations);
  // Starts with a role that can already give out others, because that list is the one worth checking.
  const [role, setRole] = useState(() => (roles.find(([id]) => delegations[id]?.length) ?? roles[0])?.[0] ?? '');
  return (
    <section aria-labelledby="delegation">
      <h2 id="delegation">Who can give out roles</h2>
      <label>
        People with the role
        <select value={role} onChange={(e) => setRole(e.target.value)}>
          {roles.map(([id, { name }]) => (
            <option key={id} value={id}>
              {name}
            </option>
          ))}
        </select>
      </label>
      <DelegationForm key={formKey(role, delegations)} role={role} roles={roles} company={company} propose={propose} />
    </section>
  );
}

type DelegationProps = { role: string; roles: [string, { name: string }][]; company: Company; propose: Propose };

function DelegationForm({ role, roles, company, propose }: DelegationProps) {
  const [assignable, setAssignable] = useState(company.delegations?.[role] ?? []);
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        propose(`Change which roles ${company.roles[role]} can give out`, { type: 'delegate_roles', role, assignable });
      }}
    >
      <Choices title="Can give out and take away" options={roles} chosen={assignable} onChange={setAssignable} />
      <p className="detail">
        This counts only for people who hold the role across the company. They can give these roles to anyone, including
        themselves.
      </p>
      <button>Preview</button>
    </form>
  );
}

function Policies({ company, propose }: { company: Company; propose: Propose }) {
  const group = (kind: 'REQUIREMENT' | 'GRANT', title: string, note: string) => (
    <>
      <h3>
        {title} <span className="detail">{note}</span>
      </h3>
      <ul className="rows">
        {(company.policies ?? [])
          .filter((p) => p.kind === kind)
          .map((p) => (
            <li key={p.id} className={p.enabled ? undefined : 'off'}>
              <span>
                {p.name}
                {!p.enabled && <span className="detail"> (off)</span>}
              </span>
              <button
                aria-label={`Turn ${p.enabled ? 'off' : 'on'} ${p.name}`}
                onClick={() =>
                  propose(`Turn ${p.enabled ? 'off' : 'on'} “${p.name}”`, {
                    type: 'enable_policy',
                    policy: p.id,
                    enabled: !p.enabled,
                  })
                }
              >
                Turn {p.enabled ? 'off' : 'on'}
              </button>
            </li>
          ))}
      </ul>
    </>
  );
  return (
    <section aria-labelledby="policies">
      <h2 id="policies">Policies</h2>
      {group('REQUIREMENT', 'Required rules', 'Everyone must meet the ones that apply.')}
      {group('GRANT', 'Ways to get access', 'One match is enough.')}
    </section>
  );
}

type ConfirmProps = { simulation: string; viewAs: string; proposal: Proposal; onClose: () => void; onChanged: () => void };

/** Nothing can be saved from here until the server has said what the change would do. */
function Confirm({ simulation, viewAs, proposal, onClose, onChanged }: ConfirmProps) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [preview, setPreview] = useState<Preview>();
  const [message, setMessage] = useState<string>();
  const [saving, setSaving] = useState(false);
  const { title, change } = proposal;

  useEffect(() => {
    dialog.current?.showModal();
    let current = true;
    api.previewChange(simulation, viewAs, change).then(
      (p) => current && setPreview(p),
      (e: Error) => current && setMessage(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, viewAs, change]);

  async function confirm(shown: Preview) {
    setSaving(true);
    try {
      await api.confirmChange(simulation, viewAs, change, shown.token);
      dialog.current?.close();
      onChanged();
    } catch (e) {
      setMessage((e as Error).message);
      setPreview(undefined);
      setSaving(false);
      // Someone else changed the company first. Show the new effects and ask again.
      if (!(e instanceof ApiError) || e.status !== 409) return;
      try {
        setPreview(await api.previewChange(simulation, viewAs, change));
        setMessage('The company changed while you were looking. These are the effects now.');
      } catch (again) {
        setMessage((again as Error).message);
      }
    }
  }

  const people = preview && byPerson(preview.effects);
  return (
    <dialog ref={dialog} aria-labelledby="proposal" onClose={onClose}>
      <h2 id="proposal">{title}?</h2>
      {message && (
        <p className="missing" role="alert">
          {message}
        </p>
      )}
      {!preview && !message && <p>Working out the effects…</p>}
      {preview && <p>{summary(preview)}</p>}
      {preview?.waiting.map((w) => (
        <p key={w.place} className="missing">
          Joining {w.place} needs approval from {approval(w.approvers)}. Confirming sends the request.
        </p>
      ))}
      {preview?.partial && (
        <p className="missing">
          You may not inspect everyone’s access, so other effects are never shown to you. There may or may not be any.
        </p>
      )}
      {people && people.length > 0 && (
        <>
          <div className="effects">
            {people.map((p, i) => (
              <div key={i}>
                <h3>{p.person}</h3>
                <ul>
                  {p.lines.map((line) => (
                    <li key={line.text} className={`effect ${line.tone}`}>
                      <span aria-hidden="true">{line.tone === 'good' ? '+' : '−'}</span> {line.text}
                    </li>
                  ))}
                </ul>
              </div>
            ))}
          </div>
        </>
      )}
      <div className="actions">
        <button autoFocus onClick={() => dialog.current?.close()}>
          Cancel
        </button>
        {preview && (
          <button className="primary" disabled={saving} onClick={() => confirm(preview)}>
            Confirm change
          </button>
        )}
      </div>
    </dialog>
  );
}
