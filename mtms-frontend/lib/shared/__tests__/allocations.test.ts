import { describe, expect, it } from 'vitest';
import { allocationLine, heldOn, holdersBetween, rangeLabel, type AllocationRow } from '../allocations';

function row(project: string, percent: number, from: string, to: string | null = null): AllocationRow {
  return {
    project_id: `p-${project}`,
    project_key: project,
    percent,
    from_date: from,
    to_date: to,
    note: '',
    set_by: 'Olga',
    set_at: '2026-12-08T10:00:00Z',
  };
}

const dev = {
  rows: [row('ALPHA', 20, '2026-12-01'), row('BETA', 30, '2026-12-01', '2026-12-31'), row('BETA', 10, '2027-01-01')],
};

describe('allocation', () => {
  it('adds up what each project holds on a day', () => {
    expect(heldOn(dev, '2026-12-10')).toBe(50);
    expect(heldOn(dev, '2027-01-05')).toBe(30);
    expect(heldOn(dev, '2026-12-10', 'p-BETA')).toBe(30);
    expect(heldOn(dev, '2026-11-30')).toBe(0);
  });

  it('says it in one line, free or over', () => {
    expect(allocationLine(dev, '2026-12-10')).toBe('ALPHA 20 · BETA 30 · free 50');
    expect(allocationLine({ rows: [] }, '2026-12-10')).toBe('free 100');
    expect(allocationLine({ rows: [row('ALPHA', 80, '2026-12-01'), row('BETA', 40, '2026-12-01')] }, '2026-12-10')).toBe(
      'ALPHA 80 · BETA 40 · over by 20',
    );
  });

  it('finds who holds time in a range', () => {
    expect(holdersBetween(dev, '2027-02-01', null).sort()).toEqual(['p-ALPHA', 'p-BETA']);
    expect(holdersBetween({ rows: [row('BETA', 30, '2026-12-01', '2026-12-31')] }, '2027-01-01', null)).toEqual([]);
    expect(rangeLabel(dev.rows[1]!)).toBe('2026-12-01 → 2026-12-31');
    expect(rangeLabel(dev.rows[0]!)).toBe('from 2026-12-01');
  });
});
