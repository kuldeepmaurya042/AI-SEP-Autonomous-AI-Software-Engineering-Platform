import { describe, expect, it } from 'vitest';
import { diffWords } from './textDiff';

describe('diffWords', () => {
  it('marks inserted and removed words and keeps the rest', () => {
    expect(diffWords('Every tenth coffee is free.', 'Every tenth coffee bought in the app is free.')).toEqual([
      { kind: 'same', text: 'Every tenth coffee ' },
      { kind: 'added', text: 'bought in the app ' },
      { kind: 'same', text: 'is free.' },
    ]);
    expect(diffWords('Pay by card', 'Pay by gift card')).toEqual([
      { kind: 'same', text: 'Pay by ' },
      { kind: 'added', text: 'gift ' },
      { kind: 'same', text: 'card' },
    ]);
    expect(diffWords('a b', '')).toEqual([{ kind: 'removed', text: 'a b' }]);
  });
});
