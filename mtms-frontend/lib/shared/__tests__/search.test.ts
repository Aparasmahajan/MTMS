import { describe, expect, it } from 'vitest';
import { matchesQuery } from '../search';

describe('matchesQuery', () => {
  const option = { value: '1', label: 'Announcement Loading', hint: 'MRF' };

  it('matches every word, in any order, ignoring case', () => {
    expect(matchesQuery(option, 'load ann')).toBe(true);
    expect(matchesQuery(option, 'mrf announcement')).toBe(true);
    expect(matchesQuery(option, 'ANNOUNCE')).toBe(true);
  });

  it('refuses when any word is missing', () => {
    expect(matchesQuery(option, 'announcement sbc')).toBe(false);
  });

  it('matches everything on an empty query', () => {
    expect(matchesQuery(option, '   ')).toBe(true);
  });
});
