import { useEffect, useState } from 'react';
import { About } from './About';
import { Employees } from './Employees';
import { chart, forget, prepare, VISITOR, workspace } from './latest';
import { address, read, type Place } from './route';
import { Workspace } from './Workspace';

/** The name of the site leads to the employees, so they have no button of their own. */
const MENU: { at: 'edit' | 'about'; text: string }[] = [
  { at: 'about', text: 'What is this?' },
  { at: 'edit', text: 'Edit company' },
];

/** Everything in the top menu is for the visitor. Below it, an employee's page shows only what that employee can do. */
export function App({ simulation }: { simulation: string }) {
  const [place, setPlace] = useState(() => read(location.hash));
  const [version, setVersion] = useState(0);

  // The browser's own buttons, and someone who changes the address.
  useEffect(() => {
    const moved = () => setPlace(read(location.hash));
    addEventListener('popstate', moved);
    return () => removeEventListener('popstate', moved);
  }, []);

  const show = (to: Place) => {
    if (address(to) !== address(place)) history.pushState(null, '', address(to));
    setPlace(to);
  };
  const go = (to: Place) => {
    show(to);
    scrollTo(0, 0);
  };
  // Going back must not lead to someone who no longer exists.
  const leave = () => {
    history.replaceState(null, '', address({ at: 'employees' }));
    setPlace({ at: 'employees' });
    scrollTo(0, 0);
  };
  const changed = () => {
    forget();
    setVersion((v) => v + 1);
  };

  // Gets what is behind the top menu ready after the page that is open, so that its buttons answer at once.
  useEffect(() => {
    const menu = [chart(simulation), workspace(simulation, VISITOR)];
    void prepare(...(place.at === 'edit' ? menu.reverse() : place.at === 'employee' ? [workspace(simulation, place.id), ...menu] : menu));
    // Only a change makes them out of date, not a move to another page.
  }, [simulation, version]);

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
      {place.at === 'edit' && (
        <Workspace
          key="edit"
          simulation={simulation}
          page={place.page}
          onPage={(page) => show({ at: 'edit', page })}
          loaded={version}
          onChanged={changed}
        />
      )}
      {place.at === 'employee' && (
        <Workspace
          key={place.id}
          simulation={simulation}
          employee={place.id}
          page={place.page}
          onPage={(page) => show({ at: 'employee', id: place.id, page })}
          loaded={version}
          onChanged={changed}
          onGone={leave}
        />
      )}
    </>
  );
}
