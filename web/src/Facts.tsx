import { useState } from 'react';
import type { Company, Fact, FactType } from './api';
import { byName, type Propose } from './propose';
import { Choices, formKey } from './Records';

type Props = { company: Company; propose: Propose };

const TYPES: [FactType, string][] = [
  ['BOOLEAN', 'Yes or no'],
  ['ENUMERATION', 'One of several choices'],
  ['NUMBER', 'Number'],
  ['DATE', 'Date'],
];

/** Defines what the company records about people. Recording it for someone happens under People. */
export function Facts({ company, propose }: Props) {
  const [chosen, setChosen] = useState('');
  const facts = Object.fromEntries(
    Object.entries(company.attributes ?? {}).map(([id, fact]) => [
      id,
      { ...fact, name: fact.label, recorders: Object.keys(company.people).filter((p) => company.people[p]?.mayRecord?.includes(id)) },
    ]),
  );
  const id = facts[chosen] ? chosen : '';
  return (
    <section aria-labelledby="facts">
      <h2 id="facts" className="unseen">
        Facts about people
      </h2>
      <p className="detail">Policies can use these. Everyone starts without a record, which counts as not meeting a rule.</p>
      <label>
        Fact
        <select value={id} onChange={(e) => setChosen(e.target.value)}>
          <option value="">New fact</option>
          {byName(facts).map(([key, f]) => (
            <option key={key} value={key}>
              {f.name}
            </option>
          ))}
        </select>
      </label>
      <FactForm key={formKey(id, facts)} id={id} fact={facts[id]} company={company} propose={propose} />
    </section>
  );
}

function FactForm({ id, fact, company, propose }: Props & { id: string; fact?: Fact & { recorders: string[] } }) {
  const [label, setLabel] = useState(fact?.label ?? '');
  const [type, setType] = useState<FactType>(fact?.type ?? 'BOOLEAN');
  const [choices, setChoices] = useState((fact?.options ?? []).join('\n'));
  const [recorders, setRecorders] = useState(fact?.recorders ?? []);
  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        const options = type === 'ENUMERATION' ? choices.split('\n').map((c) => c.trim()).filter(Boolean) : [];
        propose(id ? `Save changes to ${label}` : `Add ${label}`, { type: 'save_fact', fact: id || null, label, valueType: type, options, recorders });
      }}
    >
      <label>
        Name
        <input value={label} required maxLength={100} onChange={(e) => setLabel(e.target.value)} />
      </label>
      <label>
        Type
        <select value={type} disabled={id !== ''} onChange={(e) => setType(e.target.value as FactType)}>
          {TYPES.map(([t, text]) => (
            <option key={t} value={t}>
              {text}
            </option>
          ))}
        </select>
      </label>
      {type === 'ENUMERATION' && (
        <label>
          Choices, one on each line
          <textarea value={choices} required rows={4} onChange={(e) => setChoices(e.target.value)} />
        </label>
      )}
      <Choices title="Who can record it" options={byName(company.people)} chosen={recorders} onChange={setRecorders} />
      <p className="detail">They can record it for everyone, including themselves. Administrators always can, and a policy can allow others.</p>
      <div className="actions">
        {id && fact && (
          <button type="button" onClick={() => propose(`Remove ${fact.label}`, { type: 'remove_fact', fact: id })}>
            Remove
          </button>
        )}
        <button>Preview</button>
      </div>
    </form>
  );
}
