import type { Effect, Preview } from './api';

/** Puts the effects of a change into words. The server works out the effects. */
export type PersonEffects = { person: string; lines: { text: string; tone: 'good' | 'bad' }[] };

const VERBS: Record<string, string> = {
  discover: 'see',
  read: 'read',
  approve: 'approve',
  assign_roles: 'assign roles',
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

export function byPerson(effects: Effect[]): PersonEffects[] {
  const people = new Map<string, PersonEffects>();
  for (const effect of effects) {
    // Two people can share a name, so group by id.
    const person = people.get(effect.employee) ?? { person: effect.name, lines: [] };
    people.set(effect.employee, person);
    const subject = effect.documentName ? ` ${effect.documentName}` : '';
    const words = (actions: string[]) => actions.map((a) => VERBS[a] ?? a);
    if (effect.gained.length > 0) person.lines.push({ text: `Can now ${list(words(effect.gained), 'and')}${subject}`, tone: 'good' });
    if (effect.lost.length > 0) person.lines.push({ text: `Can no longer ${list(words(effect.lost), 'or')}${subject}`, tone: 'bad' });
  }
  return [...people.values()];
}
