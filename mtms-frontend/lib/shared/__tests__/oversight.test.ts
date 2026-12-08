import { describe, expect, it } from 'vitest';
import {
  leaveDaysIn,
  leaveSoon,
  spanOf,
  weekStarts,
  workloadOf,
  type OversightAssignment,
  type OversightLeave,
  type OversightPerson,
} from '../oversight';

// Wednesday 9 Dec 2026; its week starts Monday 7 Dec.
const TODAY = '2026-12-09';

function assignment(overrides: Partial<OversightAssignment>): OversightAssignment {
  return {
    project_id: 'p-alpha',
    project_key: 'ALPHA',
    owner_id: Math.random().toString(36),
    sub_module_id: null,
    label: 'Feed',
    team: 'Dev',
    planned_start: null,
    due_date: null,
    status: 'not_started',
    readiness: 0,
    closed: false,
    ...overrides,
  };
}

function leave(start: string, end: string, overrides: Partial<OversightLeave> = {}): OversightLeave {
  return { project_key: 'ALPHA', start_date: start, end_date: end, type: 'Leave', half_day: false, ...overrides };
}

function person(assignments: OversightAssignment[], leaveList: OversightLeave[] = []): OversightPerson {
  return {
    user_id: 'u1',
    display_name: 'Dev',
    email: 'dev@acme.io',
    status: 'active',
    org_wide_role: null,
    projects: [],
    active: 0,
    due_this_week: 0,
    overdue: 0,
    hours_this_week: 0,
    hours_last_week: 0,
    on_leave_today: false,
    leave: leaveList,
    assignments,
    recent_logs: [],
  };
}

describe('weeks', () => {
  it('start on the Monday of the given day, a week apart', () => {
    expect(weekStarts(TODAY, 3)).toEqual(['2026-12-07', '2026-12-14', '2026-12-21']);
    expect(weekStarts('2026-12-13', 1)).toEqual(['2026-12-07']); // a Sunday
  });
});

describe('spanOf', () => {
  it('runs from planned start to due date', () => {
    expect(spanOf(assignment({ planned_start: '2026-12-14', due_date: '2026-12-31' }), TODAY)).toEqual({
      from: '2026-12-14',
      to: '2026-12-31',
      overdue: false,
    });
  });

  it('without a start: from today if active, else the due date alone', () => {
    expect(spanOf(assignment({ status: 'active', due_date: '2026-12-31' }), TODAY)?.from).toBe(TODAY);
    expect(spanOf(assignment({ due_date: '2026-12-31' }), TODAY)?.from).toBe('2026-12-31');
  });

  it('open work past due runs up to today and is overdue', () => {
    expect(spanOf(assignment({ planned_start: '2026-11-01', due_date: '2026-11-20' }), TODAY)).toEqual({
      from: '2026-11-01',
      to: TODAY,
      overdue: true,
    });
  });

  it('done, closed and undated work occupies no week', () => {
    expect(spanOf(assignment({ status: 'done', due_date: '2026-12-31' }), TODAY)).toBeNull();
    expect(spanOf(assignment({ closed: true, due_date: '2026-12-31' }), TODAY)).toBeNull();
    expect(spanOf(assignment({}), TODAY)).toBeNull();
  });
});

describe('leave in a week', () => {
  it('counts Monday to Friday only, half days as a half', () => {
    expect(leaveDaysIn([leave('2026-12-10', '2026-12-15')], '2026-12-07')).toBe(2); // Thu, Fri
    expect(leaveDaysIn([leave('2026-12-10', '2026-12-15')], '2026-12-14')).toBe(2); // Mon, Tue
    expect(leaveDaysIn([leave('2026-12-08', '2026-12-08', { half_day: true })], '2026-12-07')).toBe(0.5);
  });

  it('the same leave recorded in two projects counts once', () => {
    const twice = [leave('2026-12-07', '2026-12-08'), leave('2026-12-07', '2026-12-08', { project_key: 'BETA' })];
    expect(leaveDaysIn(twice, '2026-12-07')).toBe(2);
  });

  it('only leave within two weeks is "soon"', () => {
    const later = leave('2027-01-20', '2027-01-22');
    const now = leave('2026-12-08', '2026-12-11');
    expect(leaveSoon(person([], [later, now]), TODAY)).toEqual([now]);
  });
});

describe('workloadOf', () => {
  const weeks = weekStarts(TODAY, 4);

  it('puts each assignment in every week it touches, per project', () => {
    const row = workloadOf(
      person([
        assignment({ planned_start: '2026-12-08', due_date: '2026-12-16' }),
        assignment({ project_id: 'p-beta', project_key: 'BETA', planned_start: '2026-12-15', due_date: '2026-12-18' }),
        assignment({ due_date: '2026-12-30' }),
      ]),
      weeks,
      TODAY,
    );
    expect(row.weeks.map((week) => week.total)).toEqual([1, 2, 0, 1]);
    expect(row.weeks[1]?.projects).toEqual([
      { project_key: 'ALPHA', count: 1, overdue: 0 },
      { project_key: 'BETA', count: 1, overdue: 0 },
    ]);
  });

  it('overdue work sits in this week, marked', () => {
    const row = workloadOf(person([assignment({ due_date: '2026-12-01' })]), weeks, TODAY);
    expect(row.weeks[0]?.projects).toEqual([{ project_key: 'ALPHA', count: 1, overdue: 1 }]);
    expect(row.weeks[1]?.total).toBe(0);
  });

  it('undated open work is kept apart; a project filter narrows work but not leave', () => {
    const row = workloadOf(
      person(
        [
          assignment({}),
          assignment({ project_id: 'p-beta', project_key: 'BETA', planned_start: TODAY, due_date: '2026-12-11' }),
        ],
        [leave('2026-12-14', '2026-12-18', { project_key: 'BETA' })],
      ),
      weeks,
      TODAY,
      'p-alpha',
    );
    expect(row.undated).toEqual([{ project_key: 'ALPHA', count: 1, overdue: 0 }]);
    expect(row.weeks[0]?.total).toBe(0);
    expect(row.weeks[1]?.leave_days).toBe(5);
  });
});
