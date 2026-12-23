import { useEffect, useState } from 'react';
import * as api from './api';
import type { Chart, ChartPerson } from './api';
import { Avatar } from './Avatar';
import { byName } from './propose';
import { Failed, Waiting } from './Status';

type Choose = (person: string) => void;
type Props = { simulation: string; loaded: number; onChoose: Choose };

/** The first page. Everyone is shown where they work, because their access follows from it. */
export function Employees({ simulation, loaded, onChoose }: Props) {
  const [chart, setChart] = useState<Chart>();
  const [error, setError] = useState<string>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let current = true;
    api.getChart(simulation).then(
      (c) => {
        if (!current) return;
        setChart(c);
        setError(undefined);
      },
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, loaded, attempt]);

  const retry = () => {
    setError(undefined);
    setAttempt(attempt + 1);
  };
  if (error) return <Failed message={error} onRetry={retry} />;
  if (!chart) return <Waiting />;
  const elsewhere = chart.people.filter((p) => p.departments.length + p.projects.length === 0 && !p.roles.some((r) => r.head));
  return (
    <main className="employees">
      <section aria-labelledby="company">
        <div className="hero">
          <h2 id="company">{chart.name}</h2>
          <p>Click on an employee to see what they can view and change.</p>
        </div>
        <div className="chart">
          {byName(chart.departments)
            .filter(([, d]) => d.parent === null)
            .map(([id]) => (
              <DepartmentBox key={id} id={id} chart={chart} onChoose={onChoose} />
            ))}
          {byName(chart.projects)
            .filter(([, p]) => p.department === null)
            .map(([id]) => (
              <ProjectBox key={id} id={id} chart={chart} onChoose={onChoose} />
            ))}
          {elsewhere.length > 0 && (
            <div className="box" role="group" aria-label="No department or project">
              <h3>No department or project</h3>
              <People people={elsewhere} roles={(p) => p.roles} otherwise="No role" onChoose={onChoose} />
            </div>
          )}
        </div>
      </section>
    </main>
  );
}

type BoxProps = { id: string; chart: Chart; onChoose: Choose };

/** How many boxes this department takes up, so that larger parts of the company get more room. */
function size(id: string, chart: Chart): number {
  const projects = Object.values(chart.projects).filter((p) => p.department === id).length;
  const inner = Object.entries(chart.departments).filter(([, d]) => d.parent === id);
  return inner.reduce((sum, [child]) => sum + size(child, chart), 1 + projects);
}

/** The heads come first. They are shown even when they are not members, or the place would seem to have nobody in charge. */
export function here(people: ChartPerson[], type: 'DEPARTMENT' | 'PROJECT', id: string): ChartPerson[] {
  const leads = (p: ChartPerson) => p.roles.some((r) => r.head && r.type === type && r.scope === id);
  const heads = people.filter(leads);
  return [...heads, ...people.filter((p) => !leads(p) && (type === 'DEPARTMENT' ? p.departments : p.projects).includes(id))];
}

/** Boxes sit inside each other because authority reaches down. A manager of the outer box also covers the inner ones. */
function DepartmentBox({ id, chart, onChoose }: BoxProps) {
  const inner = byName(chart.departments).filter(([, d]) => d.parent === id);
  const projects = byName(chart.projects).filter(([, p]) => p.department === id);
  return (
    <div className="box" style={{ flexGrow: size(id, chart) }} role="group" aria-label={`Department ${chart.departments[id]?.name}`}>
      <h3>{chart.departments[id]?.name}</h3>
      <People
        people={here(chart.people, 'DEPARTMENT', id)}
        roles={(p) => p.roles.filter((r) => r.type === 'COMPANY' || (r.type === 'DEPARTMENT' && r.scope === id))}
        onChoose={onChoose}
      />
      {inner.length + projects.length > 0 && (
        <div className="inner">
          {inner.map(([child]) => (
            <DepartmentBox key={child} id={child} chart={chart} onChoose={onChoose} />
          ))}
          {projects.map(([project]) => (
            <ProjectBox key={project} id={project} chart={chart} onChoose={onChoose} />
          ))}
        </div>
      )}
    </div>
  );
}

function ProjectBox({ id, chart, onChoose }: BoxProps) {
  return (
    <div className="box project" role="group" aria-label={`Project ${chart.projects[id]?.name}`}>
      <h3>
        {chart.projects[id]?.name} <span className="tag">Project</span>
      </h3>
      <People
        people={here(chart.people, 'PROJECT', id)}
        roles={(p) => p.roles.filter((r) => r.type === 'PROJECT' && r.scope === id)}
        onChoose={onChoose}
      />
    </div>
  );
}

type PeopleProps = { people: ChartPerson[]; roles: (p: ChartPerson) => ChartPerson['roles']; otherwise?: string; onChoose: Choose };

/** Someone who works here without a role here is still a member, which a blank would not say. */
function People({ people, roles, otherwise = 'Member', onChoose }: PeopleProps) {
  if (people.length === 0) return null;
  return (
    <ul className="people">
      {people.map((p) => (
        <li key={p.id}>
          <button onClick={() => onChoose(p.id)}>
            <Avatar name={p.name} />
            <span className="name">{p.name}</span> <span className="detail">{roles(p).map((r) => r.name).join(', ') || otherwise}</span>
          </button>
        </li>
      ))}
    </ul>
  );
}
