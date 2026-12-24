import { beforeEach, expect, test } from 'vitest';
import { ask, forget, prepare, type Source } from './latest';

beforeEach(forget);

/** A page whose answers are given by hand, in any order. */
function page(key = 'page') {
  const asked: { answer: (data: unknown) => void; fail: () => void }[] = [];
  const source: Source<unknown> = {
    key,
    load: () => new Promise((answer, reject) => asked.push({ answer, fail: () => reject(new Error('no')) })),
  };
  return { asked, source };
}

test('a click joins a question that is already on its way', async () => {
  const { asked, source } = page();
  void prepare(source);
  const shown = ask(source);
  expect(asked.length).toBe(1);
  asked[0]!.answer({ n: 1 });
  expect(await shown).toEqual({ n: 1 });
});

test('opening a page always asks again, and preparing it does not', async () => {
  const { asked, source } = page();
  const first = ask(source);
  asked[0]!.answer({ n: 1 });
  await first;
  await prepare(source);
  expect(asked.length).toBe(1);
  void ask(source);
  expect(asked.length).toBe(2);
});

test('the same answer stays the same object, and a new one replaces it', async () => {
  const { asked, source } = page();
  const answers: unknown[] = [];
  for (const n of [1, 1, 2]) {
    const next = ask(source);
    asked.at(-1)!.answer({ n });
    answers.push(await next);
  }
  expect(answers[1]).toBe(answers[0]);
  expect(answers[2]).toEqual({ n: 2 });
});

test('an answer from before a change is never kept or joined', async () => {
  const { asked, source } = page();
  const before = ask(source);
  forget();
  const after = ask(source);
  expect(asked.length).toBe(2);
  asked[1]!.answer({ n: 'after' });
  asked[0]!.answer({ n: 'before' });
  await before;
  const kept = await after;
  const again = ask(source);
  asked[2]!.answer({ n: 'after' });
  expect(await again).toBe(kept);
});

test('a refused page is not kept, and preparing it is silent', async () => {
  const { asked, source } = page();
  const first = ask(source);
  asked[0]!.answer({ n: 1 });
  await first;
  const refused = ask(source);
  asked[1]!.fail();
  await expect(refused).rejects.toThrow('no');
  const prepared = prepare(source, page('next').source);
  expect(asked.length).toBe(3);
  asked[2]!.fail();
  await prepared;
});
