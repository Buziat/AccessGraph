import type { Effect } from './api';

/** Puts the effects of a change into words. The server works out the effects. */
export type PersonEffects = { person: string; lines: { text: string; tone: 'good' | 'bad' }[] };

const VERBS: Record<string, string> = {
  discover: 'see',
  read: 'read',
  approve: 'approve',
  assign_roles: 'assign roles',
  edit_organization: 'change departments',
  edit_policies: 'edit policies',
  inspect_access: "inspect other people's access",
};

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
