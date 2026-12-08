import { addDays, isoDay } from './schedule';

/**
 * The Organisation screens' data: every project and every person in one organisation, for an
 * Org admin or the super admin. Facts only; nothing here labels anybody. Mirrors
 * `OversightView` on the service.
 */

export interface OversightStageCount {
  label: string;
  count: number;
}

export interface OversightProject {
  id: string;
  key: string;
  name: string;
  configured: boolean;
  archived: boolean;
  sub_module_label: string;
  sub_modules: number;
  fully_done: number;
  not_started: number;
  /** Average readiness of its sub-modules, 0–100. */
  readiness: number;
  /** Sub-modules per process stage reached, "Done" last; empty without process stages. */
  stages: OversightStageCount[];
  /** Sub-modules with a stage open past its plan, or past their target date. */
  late: number;
  open_tickets: number;
  overdue_tickets: number;
  overdue_assignments: number;
  people: number;
  last_activity: string | null;
}

export interface OversightAssignment {
  project_id: string;
  project_key: string;
  owner_id: string;
  sub_module_id: string | null;
  label: string;
  team: string;
  planned_start: string | null;
  due_date: string | null;
  status: 'not_started' | 'active' | 'done' | string;
  readiness: number;
  closed: boolean;
}

export interface OversightLog {
  project_key: string;
  label: string;
  work_date: string;
  hours: number | null;
  summary: string;
  blocker: string | null;
}

export interface OversightLeave {
  project_key: string;
  start_date: string;
  end_date: string;
  type: string;
  half_day: boolean;
}

export interface OversightPerson {
  user_id: string;
  display_name: string;
  email: string;
  status: string;
  org_wide_role: string | null;
  projects: { project_id: string; project_key: string; role: string }[];
  active: number;
  due_this_week: number;
  overdue: number;
  hours_this_week: number;
  hours_last_week: number;
  on_leave_today: boolean;
  leave: OversightLeave[];
  assignments: OversightAssignment[];
  recent_logs: OversightLog[];
}

export interface OversightView {
  org_id: string;
  org_name: string;
  today: string;
  week_start: string;
  projects: OversightProject[];
  people: OversightPerson[];
}

/** Free to take work: nothing open is assigned to them, in any project. */
export function isFree(person: OversightPerson): boolean {
  return person.active === 0;
}

/** "12" or "7.5" — hours as people write them. */
export function formatHours(hours: number | null | undefined): string {
  const value = Number(hours ?? 0);
  return Number.isInteger(value) ? String(value) : value.toFixed(1);
}

// ---------------------------------------------------------------------------
// Leave soon, and the Workload grid
// ---------------------------------------------------------------------------

/** The People and Person tabs list leave this far ahead; the service sends more, for Workload. */
export const LEAVE_SOON_DAYS = 14;

/** A person's leave that has started or starts within the next two weeks. */
export function leaveSoon(person: Pick<OversightPerson, 'leave'>, today: string): OversightLeave[] {
  const until = addDays(today, LEAVE_SOON_DAYS);
  return person.leave.filter((leave) => leave.start_date <= until && leave.end_date >= today);
}

/** The Monday of `date`'s week, then every Monday after it: `count` weeks in all. */
export function weekStarts(date: string, count: number): string[] {
  const monday = addDays(date, 1 - isoDay(date));
  return Array.from({ length: count }, (_, index) => addDays(monday, index * 7));
}

/**
 * The days an assignment occupies, or null when it occupies no week: done, closed, or with no
 * due date (counted apart as "undated").
 *
 * - It runs from its planned start to its due date.
 * - With no planned start, it runs from today if it is active, or from its due date alone if
 *   it is not started: a due date is all that is known.
 * - Open work past its due date still occupies every day up to today, because it is still on
 *   the person's plate.
 */
export function spanOf(
  assignment: Pick<OversightAssignment, 'planned_start' | 'due_date' | 'status' | 'closed'>,
  today: string,
): { from: string; to: string; overdue: boolean } | null {
  if (assignment.status === 'done' || assignment.closed || !assignment.due_date) return null;
  const due = assignment.due_date;
  const overdue = due < today;
  const to = overdue ? today : due;
  let from = assignment.planned_start ?? (assignment.status === 'active' ? today : due);
  if (from > to) from = to;
  return { from, to, overdue };
}

export interface WorkloadProject {
  project_key: string;
  count: number;
  /** Of `count`, how many are past their due date. Only the current week can hold any. */
  overdue: number;
}

export interface WorkloadWeek {
  start: string;
  projects: WorkloadProject[];
  total: number;
  /** Working days (Mon–Fri) of leave in the week; a half day counts 0.5. */
  leave_days: number;
}

export interface WorkloadRow {
  person: OversightPerson;
  weeks: WorkloadWeek[];
  /** Open assignments with no due date, per project: on the person's plate but in no week. */
  undated: WorkloadProject[];
}

function addTo(list: WorkloadProject[], key: string, overdue: boolean) {
  const entry = list.find((item) => item.project_key === key);
  if (entry) {
    entry.count += 1;
    if (overdue) entry.overdue += 1;
  } else {
    list.push({ project_key: key, count: 1, overdue: overdue ? 1 : 0 });
  }
}

/**
 * Leave days in the week starting `monday`, Monday to Friday.
 *
 * Leave is recorded per project, so somebody on two projects may have the same days entered
 * twice; identical entries count once.
 */
export function leaveDaysIn(leave: OversightLeave[], monday: string): number {
  const seen = new Set<string>();
  const days = new Map<string, number>();
  for (const entry of leave) {
    const id = `${entry.start_date}|${entry.end_date}|${entry.type}|${entry.half_day}`;
    if (seen.has(id)) continue;
    seen.add(id);
    for (let offset = 0; offset < 5; offset++) {
      const day = addDays(monday, offset);
      if (day >= entry.start_date && day <= entry.end_date) {
        days.set(day, Math.max(days.get(day) ?? 0, entry.half_day ? 0.5 : 1));
      }
    }
  }
  return Array.from(days.values()).reduce((sum, value) => sum + value, 0);
}

/**
 * One person's open work and leave, week by week. `project` (a project id) counts only that
 * project's work; leave is counted whichever project it was recorded in, since a person on
 * leave is away from all of them.
 */
export function workloadOf(
  person: OversightPerson,
  weeks: string[],
  today: string,
  project?: string,
): WorkloadRow {
  const rows: WorkloadWeek[] = weeks.map((start) => ({
    start,
    projects: [],
    total: 0,
    leave_days: leaveDaysIn(person.leave, start),
  }));
  const undated: WorkloadProject[] = [];
  for (const assignment of person.assignments) {
    if (project && assignment.project_id !== project) continue;
    if (assignment.status !== 'done' && !assignment.closed && !assignment.due_date) {
      addTo(undated, assignment.project_key, false);
      continue;
    }
    const span = spanOf(assignment, today);
    if (!span) continue;
    for (const week of rows) {
      const sunday = addDays(week.start, 6);
      if (span.from <= sunday && span.to >= week.start) {
        addTo(week.projects, assignment.project_key, span.overdue);
        week.total += 1;
      }
    }
  }
  for (const week of rows) week.projects.sort((a, b) => a.project_key.localeCompare(b.project_key));
  undated.sort((a, b) => a.project_key.localeCompare(b.project_key));
  return { person, weeks: rows, undated };
}
