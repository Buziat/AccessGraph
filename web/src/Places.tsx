import { useState } from 'react';
import type { Company } from './api';
import { byName, type Propose } from './propose';
import { formKey } from './Records';

type PlaceType = 'DEPARTMENT' | 'PROJECT';
type Props = { type: PlaceType; company: Company; propose: Propose };
type Departments = Company['departments'];

const WORDS = {
  DEPARTMENT: { title: 'Departments', one: 'department', head: 'manager' },
  PROJECT: { title: 'Projects', one: 'project', head: 'lead' },
};

/** The department itself and everything below it. None of those can become its parent. */
export function below(departments: Departments, id: string): Set<string> {
  const found = new Set([id]);
  // Entries added on the way are visited too.
  for (const parent of found) for (const [child, d] of Object.entries(departments)) if (d.parent === parent) found.add(child);
  return found;
}

/** Adds, renames, moves and removes departments or projects. */
export function Places({ type, company, propose }: Props) {
  const [chosen, setChosen] = useState('');
  const words = WORDS[type];
  const places: Record<string, { name: string }> = type === 'DEPARTMENT' ? company.departments : company.projects;
  // A new place needs a head, and choosing one gives out a role.
  const canAdd = company.assignableRoles.includes(words.head);
  // One that was just removed is no longer a valid choice.
  const id = places[chosen] ? chosen : canAdd ? '' : (byName(places)[0]?.[0] ?? '');
  return (
    <section aria-labelledby="places">
      <h2 id="places" className="unseen">
        {words.title}
      </h2>
      {type === 'DEPARTMENT' && <Tree departments={company.departments} parent={null} />}
      {(id || canAdd) ? (
        <>
          <label>
            {type === 'DEPARTMENT' ? 'Department' : 'Project'}
            <select value={id} onChange={(e) => setChosen(e.target.value)}>
              {canAdd && <option value="">New {words.one}</option>}
              {byName(places).map(([key, p]) => (
                <option key={key} value={key}>
                  {p.name}
                </option>
              ))}
            </select>
          </label>
          <PlaceForm key={formKey(id, places)} type={type} id={id} company={company} propose={propose} />
        </>
      ) : (
        <p>There are no {words.one}s.</p>
      )}
    </section>
  );
}

function PlaceForm({ type, id, company, propose }: Props & { id: string }) {
  const words = WORDS[type];
  const saved =
    type === 'DEPARTMENT'
      ? { name: company.departments[id]?.name ?? '', parent: company.departments[id]?.parent ?? '' }
      : { name: company.projects[id]?.name ?? '', parent: company.projects[id]?.department ?? '' };
  const [name, setName] = useState(saved.name);
  const [parent, setParent] = useState(saved.parent);
  const [head, setHead] = useState('');
  const inside = type === 'DEPARTMENT' && id ? below(company.departments, id) : new Set<string>();
  const next = name.trim();
  const unchanged = !!id && next === saved.name && parent === saved.parent;

  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        propose(id ? `Save changes to ${saved.name}` : `Add the ${words.one} ${next}`, {
          type: 'save_place',
          placeType: type,
          place: id || null,
          name,
          parent: parent || null,
          head: head || null,
        });
      }}
    >
      <label>
        Name
        <input value={name} required maxLength={100} onChange={(e) => setName(e.target.value)} />
      </label>
      <label>
        Part of
        <select value={parent} onChange={(e) => setParent(e.target.value)}>
          <option value="">No department</option>
          {byName(company.departments)
            .filter(([key]) => !inside.has(key))
            .map(([key, d]) => (
              <option key={key} value={key}>
                {d.name}
              </option>
            ))}
        </select>
      </label>
      {!id && (
        <label>
          {type === 'DEPARTMENT' ? 'Manager' : 'Lead'}
          <select value={head} required onChange={(e) => setHead(e.target.value)}>
            <option value="">Choose a person</option>
            {byName(company.people).map(([key, p]) => (
              <option key={key} value={key}>
                {p.name}
              </option>
            ))}
          </select>
        </label>
      )}
      <div className="actions">
        {id && (
          <button type="button" onClick={() => propose(`Remove ${saved.name}`, { type: 'remove_place', placeType: type, place: id })}>
            Remove
          </button>
        )}
        <button disabled={!next || unchanged}>Preview</button>
      </div>
    </form>
  );
}

function Tree({ departments, parent }: { departments: Departments; parent: string | null }) {
  const children = byName(departments).filter(([, d]) => d.parent === parent);
  if (children.length === 0) return null;
  return (
    <ul className="tree">
      {children.map(([id, d]) => (
        <li key={id}>
          {d.name}
          <Tree departments={departments} parent={id} />
        </li>
      ))}
    </ul>
  );
}
