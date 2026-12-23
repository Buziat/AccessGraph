import { useEffect, useState } from 'react';
import * as api from './api';
import type { Chart, ChartPerson } from './api';
import { byName } from './propose';

export type Section = 'Requests' | 'People' | 'Facts' | 'Roles' | 'Departments' | 'Documents' | 'Policies';
/** Where to go from the opening screen, and as whom. */
export type Go = (person: string, to?: { document?: string; section?: Section }) => void;

type Props = { simulation: string; loaded: number; onGo: Go };

/** Questions stay true after the visitor changes the company. Statements about the sample would not. */
const TASKS: { title: string; question: string; note: string; person: string; document?: string; section?: Section }[] = [
  {
    title: 'See through someone’s eyes',
    question: 'Can Sally open the Hermes budget?',
    note: 'She works on that project. See which rule decides.',
    person: 'sally',
    document: 'hermes-budget',
  },
  {
    title: 'Reorganize the company',
    question: 'What if Backend moved under Operations?',
    note: 'See who would lose access before you confirm.',
    person: 'bob',
    section: 'Departments',
  },
  {
    title: 'Change the rules',
    question: 'Who should read the sales forecast?',
    note: 'Fill in a sentence, check its logic, then approve it.',
    person: 'bob',
    section: 'Policies',
  },
];

/** The opening screen. It shows the company first, because every decision follows from it. */
export function Start({ simulation, loaded, onGo }: Props) {
  const [chart, setChart] = useState<Chart>();
  const [error, setError] = useState<string>();

  useEffect(() => {
    let current = true;
    api.getChart(simulation).then(
      (c) => current && setChart(c),
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
  }, [simulation, loaded]);

  if (error) return <p className="error">{error}</p>;
  if (!chart) return null;
  const has = (id: string) => chart.people.some((p) => p.id === id);
  const counts: [number, string][] = [
    [chart.people.length, 'people'],
    [Object.keys(chart.departments).length, 'departments'],
    [Object.keys(chart.projects).length, 'projects'],
    [chart.documents, 'documents'],
    [chart.policies, 'active policies'],
  ];
  return (
    <main className="start">
      <div className="intro">
        <h2>How a company decides who can see what</h2>
        <p>
          AccessGraph is a working model of a company’s access control. A person’s departments, projects, roles and
          records such as training decide what they can open, through policies that an administrator can read and change.
        </p>
        <p className="detail">
          The company is fictional, and this copy of it is yours. Change anything. Nobody else is affected.
        </p>
      </div>
      <ul className="tasks">
        {TASKS.filter((t) => has(t.person)).map((t) => (
          <li key={t.title}>
            <button onClick={() => onGo(t.person, t)}>
              <span className="detail">{t.title}</span>
              <span className="question">{t.question}</span>
              <span className="detail">{t.note}</span>
            </button>
          </li>
        ))}
      </ul>
      <section aria-labelledby="company">
        <h2 id="company">The company</h2>
        <p className="detail">
          {counts.map(([n, what]) => `${n} ${what}`).join(' · ')}. Choose a person to see the company as they do.
        </p>
        <div className="chart">
          {byName(chart.departments)
            .filter(([, d]) => d.parent === null)
            .map(([id]) => (
              <DepartmentBox key={id} id={id} chart={chart} onGo={onGo} />
            ))}
          {byName(chart.projects)
            .filter(([, p]) => p.department === null)
            .map(([id]) => (
              <ProjectBox key={id} id={id} chart={chart} onGo={onGo} />
            ))}
        </div>
      </section>
    </main>
  );
}

type BoxProps = { id: string; chart: Chart; onGo: Go };

/** How many boxes this department takes up, so that larger parts of the company get more room. */
function size(id: string, chart: Chart): number {
  const projects = Object.values(chart.projects).filter((p) => p.department === id).length;
  const inner = Object.entries(chart.departments).filter(([, d]) => d.parent === id);
  return inner.reduce((sum, [child]) => sum + size(child, chart), 1 + projects);
}

/** Boxes sit inside each other because authority reaches down. A manager of the outer box also covers the inner ones. */
function DepartmentBox({ id, chart, onGo }: BoxProps) {
  const inner = byName(chart.departments).filter(([, d]) => d.parent === id);
  const projects = byName(chart.projects).filter(([, p]) => p.department === id);
  return (
    <div className="box" style={{ flexGrow: size(id, chart) }} role="group" aria-label={`Department ${chart.departments[id]?.name}`}>
      <h3>{chart.departments[id]?.name}</h3>
      <People
        people={chart.people.filter((p) => p.departments.includes(id))}
        roles={(p) => p.roles.filter((r) => r.type === 'COMPANY' || (r.type === 'DEPARTMENT' && r.scope === id))}
        onGo={onGo}
      />
      {inner.length + projects.length > 0 && (
        <div className="inner">
          {inner.map(([child]) => (
            <DepartmentBox key={child} id={child} chart={chart} onGo={onGo} />
          ))}
          {projects.map(([project]) => (
            <ProjectBox key={project} id={project} chart={chart} onGo={onGo} />
          ))}
        </div>
      )}
    </div>
  );
}

function ProjectBox({ id, chart, onGo }: BoxProps) {
  return (
    <div className="box project" role="group" aria-label={`Project ${chart.projects[id]?.name}`}>
      <h3>
        {chart.projects[id]?.name} <span className="detail">project</span>
      </h3>
      <People
        people={chart.people.filter((p) => p.projects.includes(id))}
        roles={(p) => p.roles.filter((r) => r.type === 'PROJECT' && r.scope === id)}
        onGo={onGo}
      />
    </div>
  );
}

function People({ people, roles, onGo }: { people: ChartPerson[]; roles: (p: ChartPerson) => ChartPerson['roles']; onGo: Go }) {
  if (people.length === 0) return null;
  return (
    <ul className="people">
      {people.map((p) => (
        <li key={p.id}>
          <button onClick={() => onGo(p.id)}>
            <span className="name">{p.name}</span> <span className="detail">{roles(p).map((r) => r.name).join(', ')}</span>
          </button>
        </li>
      ))}
    </ul>
  );
}
