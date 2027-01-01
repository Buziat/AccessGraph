import { useState } from 'react';
import type { Company, DocumentDetails, Fact, OwnerType, PersonDetails } from './api';
import { byName, type Propose } from './propose';

type Props = { company: Company; propose: Propose };

/**
 * Identifies what a form is editing. When it changes, React starts the form again from the saved details.
 * The count empties the form after something is added, so a second click cannot add it twice.
 */
export const formKey = (id: string, records: Record<string, unknown>) =>
  id ? id + JSON.stringify(records[id]) : `new ${Object.keys(records).length}`;

/** Each fact needs a right of its own. The ones this person may not record are left out. */
type PeopleProps = Props & { canEdit: boolean };

/** Adds, edits and removes people. Roles are separate because they need another right. */
export function People({ company, propose, canEdit }: PeopleProps) {
  const [chosen, setChosen] = useState('');
  // Someone who was just removed is no longer a valid choice.
  const fallback = canEdit ? '' : (byName(company.people)[0]?.[0] ?? '');
  const id = company.people[chosen] ? chosen : fallback;
  const person = company.people[id];
  return (
    <section aria-labelledby="people">
      <h2 id="people" className="unseen">
        People
      </h2>
      <label>
        Person
        <select value={id} onChange={(e) => setChosen(e.target.value)}>
          {canEdit && <option value="">New person</option>}
          {byName(company.people).map(([key, p]) => (
            <option key={key} value={key}>
              {p.name}
            </option>
          ))}
        </select>
      </label>
      <PersonForm
        key={formKey(id, company.people)}
        id={id}
        person={person}
        company={company}
        propose={propose}
        canEdit={canEdit}
      />
    </section>
  );
}

function PersonForm({ id, person, company, propose, canEdit }: PeopleProps & { id: string; person?: PersonDetails }) {
  const [name, setName] = useState(person?.name ?? '');
  const [departments, setDepartments] = useState(person?.departments ?? []);
  const [projects, setProjects] = useState(person?.projects ?? []);
  const facts = company.recordableFacts.flatMap((key) => {
    const fact = company.attributes?.[key];
    return fact ? [{ key, fact, saved: String(person?.attributes?.[key] ?? '') }] : [];
  });
  // Kept as text while typing. Empty means no record.
  const [values, setValues] = useState(Object.fromEntries(facts.map((f) => [f.key, f.saved])));
  const changed = facts.filter((f) => values[f.key] !== f.saved);

  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        propose(id ? `Save changes to ${name}` : `Add ${name}`, {
          type: 'save_person',
          person: id || null,
          name,
          departments,
          projects,
          attributes: Object.fromEntries(changed.map(({ key, fact }) => [key, parse(fact, values[key] ?? '')])),
        });
      }}
    >
      <label>
        Name
        <input value={name} disabled={!canEdit} required maxLength={100} onChange={(e) => setName(e.target.value)} />
      </label>
      <Choices title="Departments" options={byName(company.departments)} chosen={departments} onChange={setDepartments} disabled={!canEdit} />
      <Choices title="Projects" options={byName(company.projects)} chosen={projects} onChange={setProjects} disabled={!canEdit} />
      {facts.map(({ key, fact }) => (
        <label key={key}>
          {fact.label}
          <Value fact={fact} value={values[key] ?? ''} onChange={(value) => setValues({ ...values, [key]: value })} />
        </label>
      ))}
      <div className="actions">
        {canEdit && id && person && (
          <button type="button" onClick={() => propose(`Remove ${person.name}`, { type: 'remove_person', person: id })}>
            Remove
          </button>
        )}
        <button>Preview</button>
      </div>
    </form>
  );
}

/** An empty text clears the record. */
export function parse(fact: Fact, text: string): unknown {
  if (text === '') return null;
  if (fact.type === 'BOOLEAN') return text === 'true';
  return fact.type === 'NUMBER' ? exact(text) : text;
}

/** JavaScript rounds a number with more than 15 digits without a word. This sends one that the server refuses instead. */
function exact(text: string): number {
  const number = Number(text);
  const digits = text.replace(/e.*$/i, '').replace(/\D/g, '').replace(/^0+|0+$/g, '');
  return Number.isFinite(number) && digits.length <= 15 && (number !== 0 || digits === '') ? number : Number.MAX_VALUE;
}

function Value({ fact, value, onChange }: { fact: Fact; value: string; onChange: (value: string) => void }) {
  if (fact.type === 'NUMBER' || fact.type === 'DATE')
    return (
      <input
        type={fact.type === 'DATE' ? 'date' : 'number'}
        step={fact.type === 'NUMBER' ? 'any' : undefined}
        placeholder="No record"
        value={value}
        onChange={(e) => onChange(e.target.value)}
      />
    );
  const options = fact.type === 'BOOLEAN' ? [['true', 'Yes'], ['false', 'No']] : fact.options.map((o) => [o, o]);
  return (
    <select value={value} onChange={(e) => onChange(e.target.value)}>
      <option value="">No record</option>
      {options.map(([id, text]) => (
        <option key={id} value={id}>
          {text}
        </option>
      ))}
    </select>
  );
}

export function Documents({ company, propose }: Props) {
  const [chosen, setChosen] = useState('');
  const documents = company.documents ?? {};
  const document = documents[chosen];
  const id = document ? chosen : '';
  return (
    <section aria-labelledby="manage-documents">
      <h2 id="manage-documents" className="unseen">
        Documents
      </h2>
      <label>
        Document
        <select value={id} onChange={(e) => setChosen(e.target.value)}>
          <option value="">New document</option>
          {byName(documents).map(([key, d]) => (
            <option key={key} value={key}>
              {d.name}
            </option>
          ))}
        </select>
      </label>
      <DocumentForm key={formKey(id, documents)} id={id} document={document} company={company} propose={propose} />
    </section>
  );
}

/** Whom each one is for, with the policies that every company starts with. Other policies can still refuse some of them. */
const SENSITIVITIES: Record<string, { text: string; policies: string[] }> = {
  public: { text: 'for everyone in the company', policies: ['public-read'] },
  internal: { text: 'for its department and project', policies: ['department-read', 'project-read'] },
  restricted: { text: 'for its project only', policies: ['restricted', 'project-read'] },
};

/** Says what a sensitivity means, unless a policy behind that is known to be off or gone. */
export function describe(sensitivity: string, policies: Company['policies']): string {
  const meaning = SENSITIVITIES[sensitivity];
  const holds = meaning && (policies === null || meaning.policies.every((id) => policies.some((p) => p.id === id && p.enabled)));
  return holds ? `${sensitivity} – ${meaning.text}` : sensitivity;
}

/**
 * Ticks the project that was chosen as owner, because its members expect to open the document. Ticked is the one that
 * this ticked before, so that going through the list leaves no others behind.
 */
export function owned(owner: string, projects: string[], ticked?: string): { projects: string[]; ticked?: string } {
  const project = owner.startsWith('PROJECT:') ? owner.slice('PROJECT:'.length) : undefined;
  const left = projects.filter((p) => p !== ticked);
  return !project || left.includes(project) ? { projects: left } : { projects: [...left, project], ticked: project };
}

function DocumentForm({ id, document, company, propose }: Props & { id: string; document?: DocumentDetails }) {
  const [name, setName] = useState(document?.name ?? '');
  const [documentType, setDocumentType] = useState(document?.type ?? 'plan');
  const [sensitivity, setSensitivity] = useState(document?.sensitivity ?? 'internal');
  const [owner, setOwner] = useState(document ? `${document.ownerType}:${document.owner}` : '');
  const [projects, setProjects] = useState(document?.projects ?? []);
  const [ticked, setTicked] = useState<string>();
  const owners: [string, OwnerType, Record<string, { name: string }>][] = [
    ['Departments', 'DEPARTMENT', company.departments],
    ['Projects', 'PROJECT', company.projects],
    ['People', 'EMPLOYEE', company.people],
  ];

  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        const separator = owner.indexOf(':');
        propose(id ? `Save changes to ${name}` : `Add ${name}`, {
          type: 'save_document',
          document: id || null,
          name,
          documentType,
          sensitivity,
          ownerType: owner.slice(0, separator) as OwnerType,
          owner: owner.slice(separator + 1),
          projects,
        });
      }}
    >
      <label>
        Name
        <input value={name} required maxLength={100} onChange={(e) => setName(e.target.value)} />
      </label>
      <label>
        Type
        <select value={documentType} onChange={(e) => setDocumentType(e.target.value)}>
          {company.documentTypes.map((t) => (
            <option key={t}>{t}</option>
          ))}
        </select>
      </label>
      <label>
        Sensitivity
        <select value={sensitivity} onChange={(e) => setSensitivity(e.target.value)}>
          {company.sensitivities.map((s) => (
            <option key={s} value={s}>
              {describe(s, company.policies)}
            </option>
          ))}
        </select>
      </label>
      <label>
        Owner
        <select
          value={owner}
          required
          onChange={(e) => {
            const next = owned(e.target.value, projects, ticked);
            setOwner(e.target.value);
            setProjects(next.projects);
            setTicked(next.ticked);
          }}
        >
          <option value="">Choose an owner</option>
          {owners.map(([title, type, records]) => (
            <optgroup key={type} label={title}>
              {byName(records).map(([key, r]) => (
                <option key={key} value={`${type}:${key}`}>
                  {r.name}
                </option>
              ))}
            </optgroup>
          ))}
        </select>
      </label>
      <Choices title="Projects" options={byName(company.projects)} chosen={projects} onChange={setProjects} />
      <div className="actions">
        {id && document && (
          <button type="button" onClick={() => propose(`Remove ${document.name}`, { type: 'remove_document', document: id })}>
            Remove
          </button>
        )}
        <button>Preview</button>
      </div>
    </form>
  );
}

type ChoicesProps = {
  title: string;
  options: [string, { name: string }][];
  chosen: string[];
  onChange: (chosen: string[]) => void;
  disabled?: boolean;
};

export function Choices({ title, options, chosen, onChange, disabled }: ChoicesProps) {
  if (options.length === 0) return null;
  return (
    <fieldset disabled={disabled}>
      <legend>{title}</legend>
      {options.map(([id, { name }]) => (
        <label key={id} className="choice">
          <input
            type="checkbox"
            checked={chosen.includes(id)}
            onChange={(e) => onChange(e.target.checked ? [...chosen, id] : chosen.filter((c) => c !== id))}
          />
          {name}
        </label>
      ))}
    </fieldset>
  );
}
