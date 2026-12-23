import { useState } from 'react';
import type { Company, DocumentDetails, OwnerType, PersonDetails } from './api';
import { byName, type Propose } from './propose';

type Props = { company: Company; propose: Propose };

/**
 * Identifies what a form is editing. When it changes, React starts the form again from the saved details.
 * The count empties the form after something is added, so a second click cannot add it twice.
 */
export const formKey = (id: string, records: Record<string, unknown>) =>
  id ? id + JSON.stringify(records[id]) : `new ${Object.keys(records).length}`;

/** Recording training needs another right than the rest. Whatever this person may not change is shown and locked. */
type PeopleProps = Props & { canEdit: boolean; canRecord: boolean };

/** Adds, edits and removes people. Roles are separate because they need another right. */
export function People({ company, propose, canEdit, canRecord }: PeopleProps) {
  const [chosen, setChosen] = useState('');
  // Someone who was just removed is no longer a valid choice.
  const fallback = canEdit ? '' : (byName(company.people)[0]?.[0] ?? '');
  const id = company.people[chosen] ? chosen : fallback;
  const person = company.people[id];
  return (
    <section aria-labelledby="people">
      <h2 id="people">People</h2>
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
        canRecord={canRecord}
      />
    </section>
  );
}

function PersonForm({ id, person, company, propose, canEdit, canRecord }: PeopleProps & { id: string; person?: PersonDetails }) {
  const [name, setName] = useState(person?.name ?? '');
  const [departments, setDepartments] = useState(person?.departments ?? []);
  const [projects, setProjects] = useState(person?.projects ?? []);
  // Attributes of other types are kept as they are. The company defines only yes-or-no attributes so far.
  const [attributes, setAttributes] = useState(person?.attributes ?? {});
  const flags = Object.entries(company.attributes ?? {}).filter(([, a]) => a.type === 'BOOLEAN');

  function setFlag(key: string, value: string) {
    const { [key]: _, ...others } = attributes;
    setAttributes(value === '' ? others : { ...others, [key]: value === 'true' });
  }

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
          attributes,
        });
      }}
    >
      <label>
        Name
        <input value={name} disabled={!canEdit} required maxLength={100} onChange={(e) => setName(e.target.value)} />
      </label>
      <Choices title="Departments" options={byName(company.departments)} chosen={departments} onChange={setDepartments} disabled={!canEdit} />
      <Choices title="Projects" options={byName(company.projects)} chosen={projects} onChange={setProjects} disabled={!canEdit} />
      {flags.map(([key, a]) => (
        <label key={key}>
          {a.label}
          <select value={String(attributes[key] ?? '')} disabled={!canRecord} onChange={(e) => setFlag(key, e.target.value)}>
            <option value="">No record</option>
            <option value="true">Yes</option>
            <option value="false">No</option>
          </select>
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

export function Documents({ company, propose }: Props) {
  const [chosen, setChosen] = useState('');
  const documents = company.documents ?? {};
  const document = documents[chosen];
  const id = document ? chosen : '';
  return (
    <section aria-labelledby="manage-documents">
      <h2 id="manage-documents">Documents</h2>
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

function DocumentForm({ id, document, company, propose }: Props & { id: string; document?: DocumentDetails }) {
  const [name, setName] = useState(document?.name ?? '');
  const [documentType, setDocumentType] = useState(document?.type ?? 'plan');
  const [sensitivity, setSensitivity] = useState(document?.sensitivity ?? 'internal');
  const [owner, setOwner] = useState(document ? `${document.ownerType}:${document.owner}` : '');
  const [projects, setProjects] = useState(document?.projects ?? []);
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
            <option key={s}>{s}</option>
          ))}
        </select>
      </label>
      <label>
        Owner
        <select value={owner} required onChange={(e) => setOwner(e.target.value)}>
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
