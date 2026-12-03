import { describe, expect, it } from 'vitest';
import { assigneeLine, daysBetween, dueLine, today, urgencyOf } from '../schedule';

describe('schedule', () => {
  it('formats today as yyyy-mm-dd in local time', () => {
    expect(today(new Date(2026, 0, 5, 23, 30))).toBe('2026-01-05');
  });

  it('counts whole days across month and DST boundaries', () => {
    expect(daysBetween('2026-01-31', '2026-02-01')).toBe(1);
    expect(daysBetween('2026-03-28', '2026-03-30')).toBe(2);
    expect(daysBetween('2026-02-10', '2026-02-03')).toBe(-7);
  });

  it('classifies urgency against a given day', () => {
    const on = '2026-12-03';
    expect(urgencyOf({ status: 'done', due_date: '2026-01-01' }, on)).toBe('done');
    expect(urgencyOf({ status: 'active', due_date: null }, on)).toBe('undated');
    expect(urgencyOf({ status: 'active', due_date: '2026-12-02' }, on)).toBe('overdue');
    expect(urgencyOf({ status: 'not_started', due_date: '2026-12-03' }, on)).toBe('due_soon');
    expect(urgencyOf({ status: 'not_started', due_date: '2026-12-10' }, on)).toBe('due_soon');
    expect(urgencyOf({ status: 'not_started', due_date: '2026-12-11' }, on)).toBe('upcoming');
  });

  it('words the due line', () => {
    const on = '2026-12-03';
    expect(dueLine(null, on)).toBe('no due date');
    expect(dueLine('2026-12-03', on)).toBe('due today');
    expect(dueLine('2026-12-04', on)).toBe('due tomorrow');
    expect(dueLine('2026-12-08', on)).toBe('due in 5 days');
    expect(dueLine('2026-12-02', on)).toBe('1 day late');
    expect(dueLine('2026-11-30', on)).toBe('3 days late');
  });

  it('summarises who is assigned, overall owner first, people counted once', () => {
    expect(assigneeLine([])).toBeNull();
    expect(
      assigneeLine([
        { role_id: 'dev', people: [{ display_name: 'Asha' }, { display_name: 'Ravi' }] },
        { role_id: null, people: [{ display_name: 'Meera' }] },
        { role_id: 'qa', people: [{ display_name: 'Asha' }] },
      ]),
    ).toBe('Meera +2');
    expect(assigneeLine([{ role_id: 'dev', people: [{ display_name: 'Asha' }] }])).toBe('Asha');
  });
});
