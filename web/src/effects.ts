import type { Change, Effect, Preview } from './api';

/** Puts the effects of a change into words. The server works out the effects. */
export type PersonEffects = { person: string; lines: { text: string; tone: 'good' | 'bad' }[] };

const VERBS: Record<string, string> = {
  discover: 'see',
  read: 'read',
  approve: 'approve',
  edit_documents: 'manage documents',
  edit_organization: 'change departments, projects and the company name',
  define_facts: 'define facts about people',
  edit_people: 'manage people',
  edit_policies: 'edit policies',
  bypass_rules: 'let exceptions past required rules',
  inspect_access: "inspect other people's access",
};

/** Says how much the effects cover. A partial preview always says so, because it cannot tell whether anything is missing. */
export function summary({ effects, partial }: Preview): string {
  const people = new Set(effects.map((e) => e.employee)).size;
  const scope = partial ? ' to documents you can see' : '';
  return people === 0 ? `Nobody’s access${scope} changes today.` : `This changes access${scope} for ${people} ${people === 1 ? 'person' : 'people'}.`;
}

/** Explains a policy that changes nothing, unless the preview already names the rules that stop it. */
export function withoutEffect({ effects, policy, blocked, partial }: Preview, change: Change): string | undefined {
  const starts = change.type === 'write_policy' || (change.type === 'enable_policy' && change.enabled);
  if (!starts || !policy || partial || effects.length > 0 || blocked.length > 0) return undefined;
  return policy.kind === 'GRANT'
    ? 'Everyone who fits it already has this access, or nobody fits it.'
    : 'Everyone it covers already meets it, or had no access to lose.';
}

export function list(words: string[], last: string): string {
  return words.length < 2 ? words.join('') : `${words.slice(0, -1).join(', ')} ${last} ${words.at(-1)}`;
}

/** The server lists each role and each place as an action of its own. */
const GIVE_ROLE = 'assign_role:';
const RECORD = 'record_fact:';
const APPROVE = 'approve_members:';
const ANSWER = 'approve_access:';

/** What comes with a right that this change gives someone. A partial preview may not show that they gain it. */
export function disclaimer({ effects, partial }: Preview, change: Change): string | undefined {
  const gives = (right: string) => partial || effects.some((e) => e.gained.some((a) => a.startsWith(right)));
  if (change.type === 'set_giving' && change.roles.length > 0 && gives(GIVE_ROLE))
    return 'They can take these roles away too, and pass this right on. Each role they give out still needs approval from someone above it.';
  if (change.type === 'save_fact' && change.recorders.length > 0 && gives(RECORD))
    return 'They can record it for everyone, including themselves. Administrators always can, and a policy can allow others.';
  return undefined;
}

const named = (actions: string[], prefix: string) => actions.filter((a) => a.startsWith(prefix)).map((a) => a.slice(prefix.length));

/** What goes away together with something that is removed. There is always at least one of the two. */
export function removal({ records, policies }: NonNullable<Preview['removal']>): string {
  const gone = [
    ...(records > 0 ? [`deletes ${records === 1 ? 'one person’s record' : `the records of ${records} people`}`] : []),
    ...(policies.length > 0 ? [`removes ${quoted(policies)}`] : []),
  ];
  return `This also ${list(gone, 'and')}.`;
}

/** Says who has to approve. Any one of them is enough. */
export const approval = (approvers: string[]) => (approvers.length > 0 ? list(approvers, 'or') : 'an administrator');

/** Such as “Required rules” and “Training”. */
export const quoted = (names: string[]) => list(names.map((n) => `“${n}”`), 'and');

/** What someone may administer, as short lists. */
export function rights(actions: string[]): { title: string; items: string[] }[] {
  return [
    { title: 'Can', items: actions.filter((a) => !a.includes(':')).map((a) => VERBS[a] ?? a) },
    { title: 'Approves new members', items: named(actions, APPROVE) },
    { title: 'Answers requests to read', items: named(actions, ANSWER) },
    { title: 'Gives out roles', items: named(actions, GIVE_ROLE) },
    { title: 'Records', items: named(actions, RECORD) },
  ].filter((r) => r.items.length > 0);
}

/** Such as "Can now give out the role Lead". */
export function sentences(start: string, last: string, actions: string[], subject = ''): string[] {
  const words = actions.filter((a) => !a.includes(':')).map((a) => VERBS[a] ?? a);
  const roles = named(actions, GIVE_ROLE);
  const places = named(actions, APPROVE);
  const found = words.length > 0 ? [`${start} ${list(words, last)}${subject}`] : [];
  if (roles.length > 0) found.push(`${start} give out the ${roles.length === 1 ? 'role' : 'roles'} ${list(roles, last)}`);
  const facts = named(actions, RECORD);
  if (facts.length > 0) found.push(`${start} record ${list(facts.map((f) => `“${f}”`), last)}`);
  if (places.length > 0) found.push(`${start} approve new members of ${list(places, last)}`);
  const documents = named(actions, ANSWER);
  if (documents.length > 0) found.push(`${start} answer requests to read ${list(documents, last)}`);
  return found;
}

export function byPerson(effects: Effect[]): PersonEffects[] {
  const people = new Map<string, PersonEffects>();
  for (const effect of effects) {
    // Two people can share a name, so group by id.
    const person = people.get(effect.employee) ?? { person: effect.name, lines: [] };
    people.set(effect.employee, person);
    const subject = effect.documentName ? ` ${effect.documentName}` : '';
    for (const text of sentences('Can now', 'and', effect.gained, subject)) person.lines.push({ text, tone: 'good' });
    for (const text of sentences('Can no longer', 'or', effect.lost, subject)) person.lines.push({ text, tone: 'bad' });
  }
  return [...people.values()];
}
