import { useState } from 'react';
import { Confirm, type Proposal } from './Admin';
import type { Doc } from './api';
import { Decision } from './Decision';
import { approval } from './effects';

type Props = { simulation: string; viewAs: string; name: string; documents: Doc[]; loaded: number; onChanged: () => void };

const canOpen = (doc: Doc) => doc.access.some((a) => a.action === 'read' && a.allowed);

/** The documents that one employee can see, and what they can do with the chosen one. */
export function Documents({ simulation, viewAs, name, documents, loaded, onChanged }: Props) {
  const [selected, setSelected] = useState<string>();
  const [proposal, setProposal] = useState<Proposal>();
  const document = documents.find((d) => d.id === selected);
  return (
    <div className="columns">
      <section aria-labelledby="documents">
        <h2 id="documents">Documents {name} can see</h2>
        {documents.length === 0 && <p>There are no documents to show.</p>}
        <ul className="documents">
          {documents.map((d) => (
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
        {document && !canOpen(document) && <Ask name={name} document={document} onAsk={setProposal} />}
        {document ? (
          document.access.map((access) => (
            <Decision
              key={`${document.id} ${access.action} ${loaded}`}
              simulation={simulation}
              viewAs={viewAs}
              employee={viewAs}
              name={name}
              document={document.id}
              access={access}
            />
          ))
        ) : (
          <p>Choose a document to see what {name} can do with it, and why.</p>
        )}
      </section>
      {proposal && (
        <Confirm
          simulation={simulation}
          viewAs={viewAs}
          proposal={proposal}
          onClose={() => setProposal(undefined)}
          onChanged={onChanged}
        />
      )}
    </div>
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
