/** Explains the site to someone who has never seen it. */
export function About() {
  return (
    <main className="about">
      <section>
        <h2>What is AccessGraph?</h2>
        <p>
          It models how a real company controls access: who can open which document, who can change what, and why. Every
          answer comes with its reasons.
        </p>
        <h3>How it decides</h3>
        <ul>
          <li>
            <strong>Each employee is described</strong> by their departments, projects, roles and records, such as whether
            they finished their training.
          </li>
          <li>
            <strong>Required rules come first.</strong> Everyone has to meet every one that applies. A single one that is not
            met means no.
          </li>
          <li>
            <strong>Then something has to give access,</strong> such as working on the project that owns the document. One
            reason is enough. Without any, the answer is no.
          </li>
          <li>
            <strong>Changing the company works the same way.</strong> An employee can change only what the policies let
            them, and some changes wait until someone in charge approves.
          </li>
        </ul>
        <h3>What you can do</h3>
        <ul>
          <li>
            <strong>Employees</strong> shows the company through one person’s eyes: what they can open, how they got that
            access, and what they may change.
          </li>
          <li>
            <strong>Edit company</strong> lets you move departments, manage people, roles and documents, and rewrite the
            policies, whatever the employees are allowed to do. You see who gains or loses access before you confirm.
          </li>
          <li>
            <strong>Reset company</strong> puts the original company back.
          </li>
        </ul>
        <p>Buziat Industries and its people are made up. You have your own copy, so nobody else sees your changes.</p>
      </section>
    </main>
  );
}
