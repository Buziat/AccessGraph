import { useEffect, useRef, useState } from 'react';
import * as api from './api';
import { ApiError } from './api';
import type { Change, Company, PendingRequest, Preview, RoleAssignment } from './api';
import { approval, byPerson, disclaimer, list, quoted, removal, summary, withoutEffect } from './effects';
import { Facts } from './Facts';
import { Logic, Policies } from './Policies';
import { Places } from './Places';
import { byName, type Propose } from './propose';
import { Choices, Documents, formKey, People } from './Records';
import { open, placeKey } from './roles';

export type Proposal = { title: string; change: Change };
export type Section = 'Name' | 'Departments' | 'Projects' | 'People' | 'Roles' | 'Documents' | 'Policies' | 'Facts' | 'Requests' | 'Exceptions';
type Props = {
  simulation: string;
  viewAs: string;
  company: Company;
  permissions: string[];
  section: Section;
  onChanged: () => void;
};

/** What can be changed, in the order of the menu. One of the permissions is enough. Anyone who can change something can have requests. */
export const SECTIONS: { section: Section; text: string; needs?: string[] }[] = [
  { section: 'Requests', text: 'Requests' },
  { section: 'Departments', text: 'Departments', needs: ['edit_organization'] },
  { section: 'Projects', text: 'Projects', needs: ['edit_organization'] },
  { section: 'People', text: 'People', needs: ['edit_people', 'edit_attributes'] },
  { section: 'Roles', text: 'Roles', needs: ['assign_roles'] },
  { section: 'Documents', text: 'Manage documents', needs: ['edit_documents'] },
  { section: 'Policies', text: 'Policies', needs: ['edit_policies'] },
  { section: 'Facts', text: 'Facts about people', needs: ['define_facts'] },
  { section: 'Name', text: 'Company name', needs: ['edit_organization'] },
];

/** The controls for one part of the company. */
export function Admin({ simulation, viewAs, company, permissions, section, onChanged }: Props) {
  const [proposal, setProposal] = useState<Proposal>();
  const propose: Propose = (title, change) => setProposal({ title, change });
  return (
    <>
      <div className="admin panel">
        {section === 'Requests' && <Requests requests={company.requests} propose={propose} />}
        {(section === 'Requests' || section === 'Exceptions') && company.exceptions.length > 0 && (
          <Exceptions exceptions={company.exceptions} propose={propose} alone={section === 'Exceptions'} />
        )}
        {section === 'Name' && <Name key={company.name} name={company.name} propose={propose} />}
        {section === 'Departments' && <Places key="departments" type="DEPARTMENT" company={company} propose={propose} />}
        {section === 'Projects' && <Places key="projects" type="PROJECT" company={company} propose={propose} />}
        {section === 'People' && <People company={company} propose={propose} canEdit={permissions.includes('edit_people')} />}
        {section === 'Facts' && <Facts company={company} propose={propose} />}
        {section === 'Roles' && <Roles company={company} propose={propose} />}
        {section === 'Roles' && <Giving company={company} propose={propose} />}
        {section === 'Documents' && <Documents company={company} propose={propose} />}
        {section === 'Policies' && <Policies company={company} propose={propose} />}
      </div>
      {proposal && (
        <Confirm
          simulation={simulation}
          viewAs={viewAs}
          proposal={proposal}
          onClose={() => setProposal(undefined)}
          onChanged={onChanged}
        />
      )}
    </>
  );
}

/** Normal requests come first. The ones that someone nearer should answer are kept apart. */
function Requests({ requests, propose }: { requests: PendingRequest[]; propose: Propose }) {
  const stepIns = requests.filter((r) => r.steppingIn);
  return (
    <section aria-labelledby="requests">
      <h2 id="requests" className="unseen">
        Requests
      </h2>
      {requests.length === stepIns.length && <p>Nothing is waiting for you.</p>}
      <RequestList requests={requests.filter((r) => !r.steppingIn)} propose={propose} />
      {stepIns.length > 0 && (
        <>
          <h3>Normally someone else’s</h3>
          <p className="detail">Step in only when they cannot answer, such as during a vacation. The history will show it.</p>
          <RequestList requests={stepIns} propose={propose} />
        </>
      )}
    </section>
  );
}

/** Exceptions stay until someone ends them, even when their holder changes jobs. */
function Exceptions({ exceptions, propose, alone }: { exceptions: Company['exceptions']; propose: Propose; alone: boolean }) {
  return (
    <section aria-labelledby="exceptions">
      <h2 id="exceptions" className={alone ? 'unseen' : undefined}>
        Exceptions in effect
      </h2>
      <p className="detail">Each lets one person read one document until someone ends it.</p>
      <ul className="rows">
        {exceptions.map((e) => {
          const title = `End the exception that lets ${e.name} read ${e.documentName}`;
          return (
            <li key={`${e.employee} ${e.document}`}>
              <span>
                {e.name} reading {e.documentName}
                <br />
                <span className="detail">{e.bypassed.length > 0 ? `Goes past ${quoted(e.bypassed)}` : 'Bypasses no required rule'}</span>
              </span>
              <button aria-label={title} onClick={() => propose(title, { type: 'end_exception', employee: e.employee, document: e.document })}>
                End
              </button>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

function RequestList({ requests, propose }: { requests: PendingRequest[]; propose: Propose }) {
  const answer = (type: 'approve' | 'decline', r: PendingRequest): Change => ({
    type,
    employee: r.employee,
    role: r.role,
    scopeType: r.scopeType,
    scope: r.scope,
    document: r.document,
  });
  return (
    <ul className="rows">
      {requests.map((r) => {
        const instead = r.steppingIn ? `Step in for ${approval(r.approvers)} and ` : '';
        const title = (verb: string) => (instead ? instead + verb.toLowerCase() : verb) + ` ${r.text}`;
        const decline = r.canApprove ? 'Decline' : 'Take back';
        return (
          <li key={`${r.employee} ${r.role} ${r.scopeType} ${r.scope} ${r.document}`}>
            <span>
              {r.text}
              <br />
              <span className="detail">
                Asked by {r.requestedBy}
                {!r.hidden && (!r.canApprove || r.steppingIn) && `, waiting for ${approval(r.approvers)}`}
                {r.bypassed.length > 0 && `. Goes past ${quoted(r.bypassed)}`}
              </span>
            </span>
            <span className="answers">
              {r.canApprove && !r.needless && (
                <button aria-label={title('Approve')} onClick={() => propose(title('Approve'), answer('approve', r))}>
                  Approve
                </button>
              )}
              <button aria-label={title(decline)} onClick={() => propose(title(decline), answer('decline', r))}>
                {decline}
              </button>
            </span>
          </li>
        );
      })}
    </ul>
  );
}

function Name({ name, propose }: { name: string; propose: Propose }) {
  const [next, setNext] = useState(name);
  return (
    <section aria-labelledby="name">
      <h2 id="name" className="unseen">
        Company name
      </h2>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          propose(`Rename the company to ${next.trim()}`, { type: 'rename_company', name: next });
        }}
      >
        <label>
          Name
          <input value={next} required maxLength={100} onChange={(e) => setNext(e.target.value)} />
        </label>
        <button disabled={!next.trim() || next.trim() === name}>Preview</button>
      </form>
    </section>
  );
}

function Roles({ company, propose }: { company: Company; propose: Propose }) {
  const people = byName(company.people);
  const roles = roleNames(company).filter(([id]) => company.assignableRoles.includes(id));
  const [chosen, setPerson] = useState(people[0]?.[0] ?? '');
  const person = company.people[chosen] ? chosen : (people[0]?.[0] ?? '');
  const [chosenRole, setRole] = useState('');
  const [chosenPlace, setPlace] = useState('COMPANY');
  const employee = company.people[person];
  const assigned = employee?.roles ?? [];
  const places = {
    departments: byName(company.departments).map(([id, d]) => [placeKey('DEPARTMENT', id), d.name] as const),
    projects: byName(company.projects).map(([id, p]) => [placeKey('PROJECT', id), p.name] as const),
  };
  // Someone who waits for a role cannot be given it a second time either.
  const waiting = company.requests.flatMap((r): RoleAssignment[] =>
    r.employee === person && r.role && r.scopeType ? [{ role: r.role, type: r.scopeType, scope: r.scope }] : [],
  );
  const left = open(
    roles.map(([id]) => id),
    ['COMPANY', ...[...places.departments, ...places.projects].map(([key]) => key)],
    [...assigned, ...waiting],
    chosenRole,
    chosenPlace,
  );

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
      <h2 id="roles">Who has which role</h2>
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
          const [type, id] = left.place.split(':', 2);
          const added = { role: left.role, type: type as RoleAssignment['type'], scope: id ?? null };
          propose(`Make ${employee?.name} ${describeRole(added)}`, roleChange('assign_role', added));
        }}
      >
        <label>
          For
          <select value={left.place} onChange={(e) => setPlace(e.target.value)}>
            {left.places.includes('COMPANY') && <option value="COMPANY">The whole company</option>}
            {Object.entries({ Departments: places.departments, Projects: places.projects }).map(([title, all]) => {
              const offered = all.filter(([key]) => left.places.includes(key));
              if (offered.length === 0) return null;
              return (
                <optgroup key={title} label={title}>
                  {offered.map(([key, name]) => (
                    <option key={key} value={key}>
                      {name}
                    </option>
                  ))}
                </optgroup>
              );
            })}
          </select>
        </label>
        <label>
          Add
          <select value={left.role} onChange={(e) => setRole(e.target.value)}>
            {roles.filter(([id]) => left.roles.includes(id)).map(([id, { name }]) => (
              <option key={id} value={id}>
                {name}
              </option>
            ))}
          </select>
        </label>
        <button disabled={!left.role}>Preview</button>
      </form>
    </section>
  );
}

const roleNames = (company: Company) =>
  byName(Object.fromEntries(Object.entries(company.roles).map(([id, name]) => [id, { name }])));

/** Passes on the right to give out roles. Nobody can pass on a role that they may not give out themselves. */
function Giving({ company, propose }: { company: Company; propose: Propose }) {
  const people = byName(company.people);
  const [chosen, setPerson] = useState('');
  const person = company.people[chosen] ? chosen : (people[0]?.[0] ?? '');
  const giving = Object.fromEntries(people.map(([id, p]) => [id, p.mayGive]));
  return (
    <section aria-labelledby="giving">
      <h2 id="giving">Who can give out roles</h2>
      <label>
        Person
        <select value={person} onChange={(e) => setPerson(e.target.value)}>
          {people.map(([id, { name }]) => (
            <option key={id} value={id}>
              {name}
            </option>
          ))}
        </select>
      </label>
      <GivingForm key={formKey(person, giving)} person={person} company={company} propose={propose} />
    </section>
  );
}

function GivingForm({ person, company, propose }: { person: string; company: Company; propose: Propose }) {
  const [roles, setRoles] = useState(company.people[person]?.mayGive ?? []);
  // Administrators can always give out every role, and only they can give out that one.
  const offered = roleNames(company).filter(([id]) => id !== 'administrator' && company.assignableRoles.includes(id));
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        propose(`Change which roles ${company.people[person]?.name} can give out`, { type: 'set_giving', employee: person, roles });
      }}
    >
      <Choices title="Can give out" options={offered} chosen={roles} onChange={setRoles} />
      <button>Preview</button>
    </form>
  );
}

type ConfirmProps = { simulation: string; viewAs: string; proposal: Proposal; onClose: () => void; onChanged: () => void };

/** Nothing can be saved from here until the server has said what the change would do. */
export function Confirm({ simulation, viewAs, proposal, onClose, onChanged }: ConfirmProps) {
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
      await api.confirmChange(simulation, viewAs, change, shown);
      dialog.current?.close();
      onChanged();
    } catch (e) {
      setMessage((e as Error).message);
      setSaving(false);
      // Without an answer, nobody knows whether it was saved. The same confirmation can be sent again safely.
      if (!(e instanceof ApiError) || e.status >= 500) return;
      setPreview(undefined);
      // Someone else changed the company first. Show the new effects and ask again.
      if (e.status !== 409) return;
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
      {/* A new policy gets its name from the server, from the sentence that was filled in. */}
      <h2 id="proposal">{change.type === 'write_policy' && preview?.policy ? `Add “${preview.policy.name}”` : title}?</h2>
      {message && (
        <p className="missing" role="alert">
          {message}
        </p>
      )}
      {!preview && !message && <p>Working out the effects…</p>}
      {preview?.policy && (
        <div className="translation">
          <h3>What the engine checks</h3>
          <Logic policy={preview.policy} />
        </div>
      )}
      {preview && preview.edits.length > 0 && (
        <ul className="edits" aria-label="What this edit changes">
          {preview.edits.map((edit) => (
            <li key={edit}>{edit}</li>
          ))}
        </ul>
      )}
      {preview && <p>{summary(preview)}</p>}
      {preview && <p>{withoutEffect(preview, change)}</p>}
      {preview && preview.blocked.length > 0 && (
        <div className="blocked">
          <p>These people fit the policy, but a required rule still refuses them at least part of it:</p>
          <ul>
            {preview.blocked.map((b, i) => (
              <li key={i}>
                <strong>{b.policy}</strong> refuses {list(b.people, 'and')}.
              </li>
            ))}
          </ul>
        </div>
      )}
      {preview && disclaimer(preview, change) && <p className="missing">{disclaimer(preview, change)}</p>}
      {preview?.removal && <p className="missing">{removal(preview.removal)}</p>}
      {preview?.settled.map((request) => (
        <p key={request} className="missing">
          The request for {request} ends, because it is no longer needed.
        </p>
      ))}
      {preview && preview.bypassed.length > 0 && (
        <p className="missing">
          {change.type === 'request_access' ? 'Approval would bypass' : 'This bypasses'} {quoted(preview.bypassed)}, for this
          person and this document only.
        </p>
      )}
      {preview?.waiting.map((w) => (
        <p key={w.request} className="missing">
          {w.request} needs approval from {approval(w.approvers)}. Confirming sends the request.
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
