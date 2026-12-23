import { useState } from 'react';
import type { Company, PolicyText, ScopeType, Which, Who } from './api';
import { byName, type Propose } from './propose';
import { Choices } from './Records';

type Props = { company: Company; propose: Propose };

type Policy = NonNullable<Company['policies']>[number];

const GROUPS: { title: string; has: (p: Policy) => boolean }[] = [
  { title: 'Required rules', has: (p) => p.text.kind === 'REQUIREMENT' },
  { title: 'Ways to see documents', has: (p) => p.text.kind === 'GRANT' && p.about === 'SEE' },
  { title: 'Ways to read and approve documents', has: (p) => p.text.kind === 'GRANT' && p.about === 'USE' },
  { title: 'Ways to run the company', has: (p) => p.text.kind === 'GRANT' && p.about === 'COMPANY' },
];

export function Policies({ company, propose }: Props) {
  return (
    <>
      <section aria-labelledby="write-policy">
        <h2 id="write-policy">Write a policy</h2>
        <Writer company={company} propose={propose} />
      </section>
      <section aria-labelledby="policies">
        <h2 id="policies">Current policies</h2>
        {GROUPS.map(({ title, has }) => (
          <Group key={title} title={title} policies={(company.policies ?? []).filter(has)} propose={propose} />
        ))}
      </section>
    </>
  );
}

function Group({ title, policies, propose }: { title: string; policies: Policy[]; propose: Propose }) {
  if (policies.length === 0) return null;
  const on = policies.filter((p) => p.enabled).length;
  return (
    <details className="group">
      <summary>
        <span>{title}</span> <span className="tag">{on === policies.length ? on : `${on} of ${policies.length} on`}</span>
      </summary>
      <ul className="rows">
        {policies.map((p) => (
          <li key={p.id} className={p.enabled ? undefined : 'off'}>
            <details>
              <summary>
                <span>{p.text.name}</span>
              </summary>
              <Logic policy={p.text} />
            </details>
            <button
              className="switch"
              role="switch"
              aria-checked={p.enabled}
              aria-label={p.text.name}
              onClick={() =>
                propose(`Turn ${p.enabled ? 'off' : 'on'} “${p.text.name}”`, { type: 'enable_policy', policy: p.id, enabled: !p.enabled })
              }
            />
          </li>
        ))}
      </ul>
    </details>
  );
}

/** What the engine runs. The words above it are only its name. */
export function Logic({ policy }: { policy: PolicyText }) {
  return (
    <dl className="logic">
      <dt>When</dt>
      <dd>{policy.applies}</dd>
      <dt>{policy.kind === 'GRANT' ? 'Allow if' : 'Refuse unless'}</dt>
      <dd>{policy.condition}</dd>
    </dl>
  );
}

const SENTENCES = [
  { text: 'People with a role can …', only: false, who: 'role' },
  { text: 'Members of … can …', only: false, who: 'members' },
  { text: 'People with a record of … can …', only: false, who: 'record' },
  { text: 'Everyone can …', only: false, who: 'everyone' },
  { text: 'Only people with a role can …', only: true, who: 'role' },
  { text: 'Only members of … can …', only: true, who: 'members' },
  { text: 'Only people with a record of … can …', only: true, who: 'record' },
] as const;

const PLACES: [ScopeType, string][] = [
  ['PROJECT', 'in the document’s project'],
  ['DEPARTMENT', 'in the department that owns the document, or one above it'],
  ['COMPANY', 'across the company'],
];
const ACTIONS = [
  ['discover', 'see'],
  ['read', 'read'],
  ['approve', 'approve'],
] as const;

type Named = [string, { name: string }][];
const options = (entries: Named, prefix = '') =>
  entries.map(([id, { name }]) => (
    <option key={id} value={prefix + id}>
      {name}
    </option>
  ));
const named = (names: Record<string, string>): Named => byName(Object.fromEntries(Object.entries(names).map(([id, name]) => [id, { name }])));
/** Splits at the first colon only, because the rest is an id. */
const split = (value: string): [string, string | undefined] => {
  const at = value.indexOf(':');
  return at < 0 ? [value, undefined] : [value.slice(0, at), value.slice(at + 1)];
};

/** Builds a sentence from choices. Nothing is typed, so nothing can be misspelled. */
function Writer({ company, propose }: Props) {
  const roles = named(company.roles);
  const facts = company.attributes ?? {};
  const records = named(Object.fromEntries(Object.entries(facts).map(([id, a]) => [id, a.label])));
  const [pattern, setPattern] = useState(0);
  const [role, setRole] = useState((roles.find(([id]) => id === 'lead') ?? roles[0])?.[0] ?? '');
  const [where, setWhere] = useState<ScopeType>('PROJECT');
  const [members, setMembers] = useState('DOCUMENT_PROJECT');
  const [record, setRecord] = useState(records[0]?.[0] ?? '');
  const [choices, setChoices] = useState<string[]>([]);
  const [lowest, setLowest] = useState('');
  const fact = facts[record];
  const [actions, setActions] = useState<string[]>(['read']);
  const [which, setWhich] = useState('ALL');
  const sentence = SENTENCES[pattern] ?? SENTENCES[0];

  function who(): Who {
    if (sentence.who === 'everyone') return { type: 'EVERYONE' };
    if (sentence.who === 'role') return { type: 'ROLE', id: role, where };
    if (sentence.who === 'record') return { type: 'ATTRIBUTE', id: record, values: fact?.type === 'ENUMERATION' ? choices : fact?.type === 'NUMBER' ? [lowest] : [] };
    const [type, id] = split(members);
    return { type: type as Who['type'], id };
  }

  return (
    <form
      className="writer"
      onSubmit={(e) => {
        e.preventDefault();
        const [type, value] = split(which);
        propose('Add this policy', { type: 'write_policy', only: sentence.only, who: who(), actions, documents: { type: type as Which['type'], value } });
      }}
    >
      <label>
        Sentence
        <select value={pattern} onChange={(e) => setPattern(Number(e.target.value))}>
          {SENTENCES.map((s, i) => (
            <option key={s.text} value={i}>
              {s.text}
            </option>
          ))}
        </select>
      </label>
      {sentence.who === 'role' && (
        <>
          <label>
            Role
            <select value={role} onChange={(e) => setRole(e.target.value)}>
              {options(roles)}
            </select>
          </label>
          <label>
            Where
            <select value={where} onChange={(e) => setWhere(e.target.value as ScopeType)}>
              {PLACES.map(([id, text]) => (
                <option key={id} value={id}>
                  {text}
                </option>
              ))}
            </select>
          </label>
        </>
      )}
      {sentence.who === 'members' && (
        <label>
          Members of
          <select value={members} onChange={(e) => setMembers(e.target.value)}>
            <option value="DOCUMENT_PROJECT">the document’s project</option>
            <option value="DOCUMENT_DEPARTMENT">the department that owns the document</option>
            <optgroup label="Departments">{options(byName(company.departments), 'DEPARTMENT:')}</optgroup>
            <optgroup label="Projects">{options(byName(company.projects), 'PROJECT:')}</optgroup>
          </select>
        </label>
      )}
      {sentence.who === 'record' && (
        <label>
          Record
          <select
            value={record}
            onChange={(e) => {
              setRecord(e.target.value);
              setChoices([]);
            }}
          >
            {options(records)}
          </select>
        </label>
      )}
      {sentence.who === 'record' && fact?.type === 'BOOLEAN' && <p className="detail">Counts when it is “Yes”.</p>}
      {sentence.who === 'record' && fact?.type === 'DATE' && <p className="detail">Counts until that day has passed.</p>}
      {sentence.who === 'record' && fact?.type === 'ENUMERATION' && (
        <Choices title="Counts when it is" options={fact.options.map((o) => [o, { name: o }])} chosen={choices} onChange={setChoices} />
      )}
      {sentence.who === 'record' && fact?.type === 'NUMBER' && (
        <label>
          At least
          <input type="number" step="any" required value={lowest} onChange={(e) => setLowest(e.target.value)} />
        </label>
      )}
      <fieldset>
        <legend>Can</legend>
        {ACTIONS.map(([id, text]) => (
          <label key={id} className="choice">
            <input
              type="checkbox"
              checked={actions.includes(id)}
              onChange={(e) => setActions(e.target.checked ? [...actions, id] : actions.filter((a) => a !== id))}
            />
            {text}
          </label>
        ))}
      </fieldset>
      <label>
        Documents
        <select value={which} onChange={(e) => setWhich(e.target.value)}>
          <option value="ALL">All documents</option>
          <optgroup label="Type">{options(company.documentTypes.map((t) => [t, { name: t }]), 'TYPE:')}</optgroup>
          <optgroup label="Sensitivity">{options(company.sensitivities.map((s) => [s, { name: s }]), 'SENSITIVITY:')}</optgroup>
          <optgroup label="One document">{options(named(company.documentNames ?? {}), 'DOCUMENT:')}</optgroup>
        </select>
      </label>
      <button disabled={actions.length === 0 || (sentence.who === 'record' && fact?.type === 'ENUMERATION' && choices.length === 0)}>Preview</button>
    </form>
  );
}
