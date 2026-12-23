import { useEffect, useState } from 'react';
import * as api from './api';
import type { Chart, ChartPerson } from './api';
import { byName } from './propose';

type Choose = (person: string) => void;
type Props = { simulation: string; loaded: number; onChoose: Choose };

/** The first page. Everyone is shown where they work, because their access follows from it. */
export function Employees({ simulation, loaded, onChoose }: Props) {
  const [chart, setChart] = useState<Chart>();
  const [error, setError] = useState<string>();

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
  }, [simulation, loaded]);

  if (error) return <p className="error">{error}</p>;
  if (!chart) return null;
  const elsewhere = chart.people.filter((p) => p.departments.length + p.projects.length === 0);
  return (
    <main className="employees">
      <div className="intro">
        <p>
          <strong>Click on an employee to see what they can view and change.</strong> Everyone has different limits, which
          come from their departments, projects and roles.
        </p>
        <p>
          To change the company itself, use <strong>Edit company</strong> at the top. It ignores every employee’s limits, so
          you can move people, hand out roles or rewrite the rules, then come back and see what changed for each person.
        </p>
      </div>
      <section aria-labelledby="company">
        <h2 id="company">The company</h2>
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
              <People people={elsewhere} roles={(p) => p.roles} onChoose={onChoose} />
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

/** Boxes sit inside each other because authority reaches down. A manager of the outer box also covers the inner ones. */
function DepartmentBox({ id, chart, onChoose }: BoxProps) {
  const inner = byName(chart.departments).filter(([, d]) => d.parent === id);
  const projects = byName(chart.projects).filter(([, p]) => p.department === id);
  return (
    <div className="box" style={{ flexGrow: size(id, chart) }} role="group" aria-label={`Department ${chart.departments[id]?.name}`}>
      <h3>{chart.departments[id]?.name}</h3>
      <People
        people={chart.people.filter((p) => p.departments.includes(id))}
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
        {chart.projects[id]?.name} <span className="detail">project</span>
      </h3>
      <People
        people={chart.people.filter((p) => p.projects.includes(id))}
        roles={(p) => p.roles.filter((r) => r.type === 'PROJECT' && r.scope === id)}
        onChoose={onChoose}
      />
    </div>
  );
}

function People({ people, roles, onChoose }: { people: ChartPerson[]; roles: (p: ChartPerson) => ChartPerson['roles']; onChoose: Choose }) {
  if (people.length === 0) return null;
  return (
    <ul className="people">
      {people.map((p) => (
        <li key={p.id}>
          <button onClick={() => onChoose(p.id)}>
            <span className="name">{p.name}</span> <span className="detail">{roles(p).map((r) => r.name).join(', ')}</span>
          </button>
        </li>
      ))}
    </ul>
  );
}
