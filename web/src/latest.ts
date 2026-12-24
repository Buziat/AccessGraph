import { useEffect, useState } from 'react';
import * as api from './api';

/**
 * Keeps the last answer for every page, so that a button can show its page at once. The server is always asked again, and
 * its answer replaces the old one. Nothing here decides anything: a change still needs a preview from the server.
 */
export type Source<T> = { key: string; load: () => Promise<T> };

export const VISITOR = 'visitor';
export const chart = (simulation: string): Source<api.Chart> => ({ key: 'chart', load: () => api.getChart(simulation) });
export const workspace = (simulation: string, viewAs: string): Source<api.Workspace> => ({
  key: `workspace ${viewAs}`,
  load: () => api.getWorkspace(simulation, viewAs),
});
export const report = (simulation: string, viewAs: string): Source<api.Report> => ({
  key: `report ${viewAs}`,
  load: () => api.getReport(simulation, viewAs),
});
export const history = (simulation: string, viewAs: string): Source<api.HistoryEvent[]> => ({
  key: `history ${viewAs}`,
  load: () => api.getHistory(simulation, viewAs),
});
export const map = (simulation: string, viewAs: string, employee: string): Source<api.AccessMap> => ({
  key: `map ${viewAs} ${employee}`,
  load: () => api.getMap(simulation, viewAs, employee),
});

const answers = new Map<string, unknown>();
const underway = new Map<string, Promise<unknown>>();

/** After a change, no page may show what was there before it. An answer that is still on its way is not kept either. */
export function forget() {
  answers.clear();
  underway.clear();
}

/** Asks the server, or joins the same question if it is already on its way. */
export function ask<T>({ key, load }: Source<T>): Promise<T> {
  const running = underway.get(key) as Promise<T> | undefined;
  if (running) return running;
  const started: Promise<T> = load().then(
    (data) => {
      if (underway.get(key) !== started) return data;
      underway.delete(key);
      // The same answer stays the same object, so a page that is already in use does not start over.
      const known = answers.get(key) as T | undefined;
      if (known !== undefined && JSON.stringify(known) === JSON.stringify(data)) return known;
      answers.set(key, data);
      return data;
    },
    (error) => {
      if (underway.get(key) === started) {
        underway.delete(key);
        answers.delete(key);
      }
      throw error;
    },
  );
  underway.set(key, started);
  return started;
}

/** Gets these pages ready one after another, so that they do not slow each other down. If one fails, its own page will say so. */
export async function prepare(...sources: Source<unknown>[]) {
  try {
    for (const source of sources) if (!answers.has(source.key)) await ask(source);
  } catch {
    // Nobody asked to see it yet.
  }
}

let resting: ReturnType<typeof setTimeout> | undefined;

/** Gets a page ready once the pointer rests on its button, but not when it only passes over. */
export const ahead = (source: Source<unknown>) => ({
  onPointerEnter: () => {
    clearTimeout(resting);
    resting = setTimeout(() => prepare(source), 60);
  },
  onPointerLeave: () => clearTimeout(resting),
});

/** The old answer stays until the new one is there. The number says which change it belongs to. */
export function useLatest<T>(source: Source<T>, loaded: number) {
  const { key } = source;
  const known = () => (answers.has(key) ? { loaded, data: answers.get(key) as T } : undefined);
  const [latest, setLatest] = useState(known);
  const [error, setError] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let current = true;
    const kept = known();
    if (kept) setLatest(kept);
    ask(source).then(
      (data) => {
        // Ignores a slow answer from before the latest change.
        if (!current) return;
        setLatest({ loaded, data });
        setError(undefined);
      },
      (e: Error) => current && setError(e.message),
    );
    return () => {
      current = false;
    };
    // The key says what to load.
  }, [key, loaded, attempt]);
  const retry = () => {
    setError(undefined);
    setAttempt(attempt + 1);
  };
  return { data: latest?.data, loaded: latest?.loaded, error, setError, retry };
}
