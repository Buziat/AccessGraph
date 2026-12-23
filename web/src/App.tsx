import { useState } from 'react';
import { About } from './About';
import { Employees } from './Employees';
import { Reset } from './Reset';
import { Workspace } from './Workspace';

/** Where the visitor is. An employee's page is reached by choosing them. */
type Place = { at: 'employees' | 'edit' | 'about' } | { at: 'employee'; id: string };

const MENU: { at: 'employees' | 'edit' | 'about'; text: string }[] = [
  { at: 'employees', text: 'Employees' },
  { at: 'edit', text: 'Edit company' },
  { at: 'about', text: 'What is this?' },
];

/** Everything in the top menu is for the visitor. Below it, an employee's page shows only what that employee can do. */
export function App({ simulation }: { simulation: string }) {
  const [place, setPlace] = useState<Place>({ at: 'employees' });
  const [version, setVersion] = useState(0);
  const [resetting, setResetting] = useState(false);

  const go = (to: Place) => {
    setPlace(to);
    scrollTo(0, 0);
  };
  const changed = () => setVersion((v) => v + 1);

  return (
    <>
      <header>
        <h1>
          <button onClick={() => go({ at: 'employees' })}>
            <img src="/favicon.svg" alt="" width="24" height="24" />
            AccessGraph
          </button>
        </h1>
        <nav aria-label="Main menu">
          {MENU.map(({ at, text }) => (
            <button key={at} aria-pressed={place.at === at} onClick={() => go({ at })}>
              {text}
            </button>
          ))}
          <button onClick={() => setResetting(true)}>Reset company</button>
        </nav>
      </header>
      {resetting && <Reset simulation={simulation} onClose={() => setResetting(false)} onDone={changed} />}
      {place.at === 'employees' && <Employees simulation={simulation} loaded={version} onChoose={(id) => go({ at: 'employee', id })} />}
      {place.at === 'about' && <About />}
      {place.at === 'edit' && <Workspace key="edit" simulation={simulation} loaded={version} onChanged={changed} />}
      {place.at === 'employee' && (
        <Workspace
          key={place.id}
          simulation={simulation}
          employee={place.id}
          loaded={version}
          onChanged={changed}
          onGone={() => go({ at: 'employees' })}
        />
      )}
    </>
  );
}
