import type { CSSProperties } from 'react';

/** A round letter badge in a color that stays the same for this person. */
export function Avatar({ name, large }: { name: string; large?: boolean }) {
  const hue = [...name].reduce((sum, letter) => (sum * 31 + letter.charCodeAt(0)) % 360, 7);
  return (
    <span className={large ? 'avatar large' : 'avatar'} style={{ '--hue': hue } as CSSProperties} aria-hidden="true">
      {[...new Intl.Segmenter().segment(name)][0]?.segment.toUpperCase()}
    </span>
  );
}
