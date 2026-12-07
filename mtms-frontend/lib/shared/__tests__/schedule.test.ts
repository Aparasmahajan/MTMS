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

import {
  addDays,
  flagsOf,
  isDayOff,
  isoDay,
  parseHours,
  workingDaysBetween,
  workingDueLine,
  DEFAULT_WORK,
} from '../schedule';
import type { LeaveView } from '../views';

const settings = DEFAULT_WORK.settings;
const leave = (user: string | null, start: string, end: string, half = false): LeaveView => ({
  id: `${user}-${start}`,
  user_id: user,
  display_name: user ?? 'Holiday',
  start_date: start,
  end_date: end,
  type: user ? 'Leave' : 'Holiday',
  half_day: half,
  created_by: 'Paras',
  mine: false,
});

describe('working days', () => {
  it('adds days across months and knows the weekday', () => {
    expect(addDays('2027-01-31', 1)).toBe('2027-02-01');
    expect(addDays('2027-03-01', -1)).toBe('2027-02-28');
    expect(isoDay('2027-01-13')).toBe(3); // Wednesday
    expect(isoDay('2027-01-17')).toBe(7); // Sunday
  });

  it('skips weekends, holidays and full-day leave, but not half days', () => {
    const away = [leave('asha', '2027-01-14', '2027-01-14'), leave(null, '2027-01-15', '2027-01-15'), leave('ravi', '2027-01-14', '2027-01-14', true)];
    expect(isDayOff('asha', '2027-01-14', settings, away)).toBe(true);
    expect(isDayOff('ravi', '2027-01-14', settings, away)).toBe(false);
    expect(isDayOff('ravi', '2027-01-15', settings, away)).toBe(true);
    expect(isDayOff('ravi', '2027-01-16', settings, away)).toBe(true);
    // Wed 13 → Mon 18: Thu, Fri, Mon for nobody in particular minus the holiday on Fri.
    expect(workingDaysBetween('2027-01-13', '2027-01-18', settings, away, 'ravi')).toBe(2);
    expect(workingDaysBetween('2027-01-13', '2027-01-18', settings, away, 'asha')).toBe(1);
    expect(workingDaysBetween('2027-01-18', '2027-01-13', settings, away, 'asha')).toBe(0);
  });

  it('words a due date in working days', () => {
    const work = { settings, leave: [] };
    expect(workingDueLine('2027-01-18', 'asha', work, '2027-01-15')).toBe('due in 1 working day');
    expect(workingDueLine('2027-01-15', 'asha', work, '2027-01-15')).toBe('due today');
    expect(workingDueLine('2027-01-14', 'asha', work, '2027-01-15')).toBe('1 day late');
  });
});

describe('flags', () => {
  const work = { settings, leave: [] as LeaveView[] };
  const base = { user_id: 'asha', status: 'active' as const };

  it('slipping: past due and not done', () => {
    expect(flagsOf({ ...base, due_date: '2027-01-12' }, { percentDone: 80, work }, '2027-01-13')).toContain('slipping');
    expect(flagsOf({ ...base, status: 'done', due_date: '2027-01-12' }, { percentDone: 80, work }, '2027-01-13')).toEqual([]);
  });

  it('quiet: active with nothing logged for N working days, today not counted, weekends skipped', () => {
    // Last entry Monday 11th; Thursday 14th → Tue, Wed silent = 2 → not yet.
    expect(flagsOf(base, { lastLogDate: '2027-01-11', percentDone: 0, work }, '2027-01-14')).not.toContain('quiet');
    // Friday 15th → Tue, Wed, Thu = 3 → quiet.
    expect(flagsOf(base, { lastLogDate: '2027-01-11', percentDone: 0, work }, '2027-01-15')).toContain('quiet');
    // Last entry Thursday; Tuesday → Fri, Mon = 2 → not quiet.
    expect(flagsOf(base, { lastLogDate: '2027-01-14', percentDone: 0, work }, '2027-01-19')).not.toContain('quiet');
    // Leave counts as not silent.
    const away = { settings, leave: [leave('asha', '2027-01-12', '2027-01-14')] };
    expect(flagsOf(base, { lastLogDate: '2027-01-11', percentDone: 0, work: away }, '2027-01-15')).not.toContain('quiet');
    // Not-started work is never quiet.
    expect(flagsOf({ ...base, status: 'not_started' }, { lastLogDate: '2027-01-01', percentDone: 0, work }, '2027-01-15')).not.toContain('quiet');
  });

  it('at risk: due within 3 working days and under half done', () => {
    expect(flagsOf({ ...base, due_date: '2027-01-18' }, { lastLogDate: '2027-01-15', percentDone: 20, work }, '2027-01-15')).toContain('at_risk');
    expect(flagsOf({ ...base, due_date: '2027-01-18' }, { lastLogDate: '2027-01-15', percentDone: 60, work }, '2027-01-15')).not.toContain('at_risk');
    expect(flagsOf({ ...base, due_date: '2027-01-25' }, { lastLogDate: '2027-01-15', percentDone: 20, work }, '2027-01-15')).not.toContain('at_risk');
  });

  it('parses hours from a form', () => {
    expect(parseHours('')).toBeNull();
    expect(parseHours('2.5')).toBe(2.5);
    expect(parseHours('0')).toBe('invalid');
    expect(parseHours('abc')).toBe('invalid');
  });
});
