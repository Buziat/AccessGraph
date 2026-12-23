import { useState } from 'react';
import { About } from './About';
import { Employees } from './Employees';
import { Workspace } from './Workspace';

/** Where the visitor is. An employee's page is reached by choosing them. */
type Place = { at: 'employees' | 'edit' | 'about' } | { at: 'employee'; id: string };

/** The name of the site leads to the employees, so they have no button of their own. */
const MENU: { at: 'edit' | 'about'; text: string }[] = [
  { at: 'about', text: 'What is this?' },
  { at: 'edit', text: 'Edit company' },
];

/** Everything in the top menu is for the visitor. Below it, an employee's page shows only what that employee can do. */
export function App({ simulation }: { simulation: string }) {
  const [place, setPlace] = useState<Place>({ at: 'employees' });
  const [version, setVersion] = useState(0);

  const go = (to: Place) => {
    setPlace(to);
    scrollTo(0, 0);
  };
  const changed = () => setVersion((v) => v + 1);

  return (
    <>
      <header>
        <h1>
          <button aria-pressed={place.at === 'employees'} onClick={() => go({ at: 'employees' })}>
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
        </nav>
      </header>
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
