import type { Effect, Preview } from './api';

/** Puts the effects of a change into words. The server works out the effects. */
export type PersonEffects = { person: string; lines: { text: string; tone: 'good' | 'bad' }[] };

const VERBS: Record<string, string> = {
  discover: 'see',
  read: 'read',
  approve: 'approve',
  edit_documents: 'manage documents',
  edit_organization: 'change departments',
  edit_people: 'manage people',
  edit_policies: 'edit policies',
  inspect_access: "inspect other people's access",
};

/** Says how much the effects cover. A partial preview always says so, because it cannot tell whether anything is missing. */
export function summary({ effects, partial }: Preview): string {
  const people = new Set(effects.map((e) => e.employee)).size;
  const scope = partial ? ' to documents you can see' : '';
  return people === 0 ? `Nobody’s access${scope} changes today.` : `This changes access${scope} for ${people} ${people === 1 ? 'person' : 'people'}.`;
}

function list(words: string[], last: string): string {
  return words.length < 2 ? words.join('') : `${words.slice(0, -1).join(', ')} ${last} ${words.at(-1)}`;
}

/** The server lists each role that someone may give out as an action of its own. */
const GIVE_ROLE = 'assign_role:';

function sentences(start: string, last: string, actions: string[], subject: string): string[] {
  const words = actions.filter((a) => !a.startsWith(GIVE_ROLE)).map((a) => VERBS[a] ?? a);
  const roles = actions.filter((a) => a.startsWith(GIVE_ROLE)).map((a) => a.slice(GIVE_ROLE.length));
  const found = words.length > 0 ? [`${start} ${list(words, last)}${subject}`] : [];
  if (roles.length > 0) found.push(`${start} give out the ${roles.length === 1 ? 'role' : 'roles'} ${list(roles, last)}`);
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
