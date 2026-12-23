const DECIDING = [
  { title: 'Who is asking?', text: 'Their departments, projects, roles and records.' },
  { title: 'Do they meet every required rule?', text: 'One miss, such as unfinished training, means no.' },
  { title: 'Does anything give them access?', text: 'One reason is enough, such as being on the project. Without any, the answer is no.' },
];

const DOING = [
  { title: 'Employees', text: 'See the company as one person: what they can open and change, and why.' },
  { title: 'Edit company', text: 'Move departments, manage people and rewrite policies. No employee’s limits apply to you.' },
  { title: 'Reset company', text: 'Put the original company back.' },
];

/** Explains the site to someone who has never seen it. Short enough to take in at a glance. */
export function About() {
  return (
    <main className="about">
      <div className="hero">
        <h2>What is AccessGraph?</h2>
        <p>It models how a real company controls access: who can see what, who can change what, and why.</p>
      </div>
      <h3>How it decides</h3>
      <ol className="cards steps">
        {DECIDING.map(({ title, text }) => (
          <li key={title}>
            <h4>{title}</h4>
            <p>{text}</p>
          </li>
        ))}
      </ol>
      <h3>What you can do</h3>
      <ul className="cards">
        {DOING.map(({ title, text }) => (
          <li key={title}>
            <h4>{title}</h4>
            <p>{text}</p>
          </li>
        ))}
      </ul>
      <p className="note">Buziat Industries is made up. You have your own copy, so nobody else sees your changes.</p>
    </main>
  );
}
