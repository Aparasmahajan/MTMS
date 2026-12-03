import type { AssignmentStatus, LeaveView, Snapshot, WorkSettingsView, WorkView } from './views';

/**
 * Dates on assignments, worked out on the client.
 *
 * The server sends dates and a status but never "overdue": that depends on today, and a cached
 * snapshot can outlive a midnight. Everything time-dependent is decided here, against the
 * reader's own clock.
 */

/** Today as yyyy-mm-dd in the reader's time zone — the same shape the server sends dates in. */
export function today(now: Date = new Date()): string {
  const y = now.getFullYear();
  const m = String(now.getMonth() + 1).padStart(2, '0');
  const d = String(now.getDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

/** Whole days from `from` to `to`, both yyyy-mm-dd. Negative when `to` is earlier. */
export function daysBetween(from: string, to: string): number {
  const a = Date.UTC(+from.slice(0, 4), +from.slice(5, 7) - 1, +from.slice(8, 10));
  const b = Date.UTC(+to.slice(0, 4), +to.slice(5, 7) - 1, +to.slice(8, 10));
  return Math.round((b - a) / 86_400_000);
}

export type Urgency = 'done' | 'overdue' | 'due_soon' | 'upcoming' | 'undated';

/** Where one assignment stands against its due date. "Soon" is within the next 7 days. */
export function urgencyOf(
  assignment: { due_date?: string | null; status: AssignmentStatus },
  on: string = today(),
): Urgency {
  if (assignment.status === 'done') return 'done';
  if (!assignment.due_date) return 'undated';
  const left = daysBetween(on, assignment.due_date);
  if (left < 0) return 'overdue';
  if (left <= 7) return 'due_soon';
  return 'upcoming';
}

/** "due in 3 days", "due today", "2 days late". */
export function dueLine(dueDate: string | null | undefined, on: string = today()): string {
  if (!dueDate) return 'no due date';
  const left = daysBetween(on, dueDate);
  if (left === 0) return 'due today';
  if (left === 1) return 'due tomorrow';
  if (left > 1) return `due in ${left} days`;
  return left === -1 ? '1 day late' : `${-left} days late`;
}

export const STATUS_LABEL: Record<AssignmentStatus, string> = {
  not_started: 'Not started',
  active: 'Active',
  done: 'Done',
};

export const STATUSES: AssignmentStatus[] = ['not_started', 'active', 'done'];

/** Colour for an urgency, from the design tokens. */
export function urgencyColor(urgency: Urgency): string {
  switch (urgency) {
    case 'overdue':
      return 'var(--color-danger)';
    case 'due_soon':
      return 'var(--color-warning)';
    case 'done':
      return 'var(--color-neutral-500)';
    default:
      return 'var(--color-neutral-700)';
  }
}

/**
 * The short "who is on this" line for a list or a grid cell: the overall owner if there is one,
 * otherwise the first person assigned, plus how many more. null when nobody is assigned.
 */
export function assigneeLine(
  groups: { role_id?: string | null; people: { display_name: string }[] }[],
): string | null {
  const overall = groups.find((group) => !group.role_id)?.people ?? [];
  const everyone = groups.flatMap((group) => group.people.map((person) => person.display_name));
  const distinct = Array.from(new Set(everyone));
  if (distinct.length === 0) return null;
  const lead = overall[0]?.display_name ?? distinct[0] ?? null;
  const more = distinct.length - 1;
  return more > 0 ? `${lead} +${more}` : lead;
}

// ---------------------------------------------------------------------------
// Working days, leave and schedule flags
// ---------------------------------------------------------------------------

export const DEFAULT_WORK: WorkView = {
  settings: {
    hours_required: false,
    max_hours_per_day: 12,
    edit_window_days: 7,
    quiet_after_days: 3,
    working_days: [1, 2, 3, 4, 5],
    self_leave: true,
    leave_types: ['Leave', 'Sick', 'Holiday', 'Comp-off'],
  },
  logs: [],
  leave: [],
  sees_all_logs: false,
};

/** The snapshot's work section, or the defaults from a server that predates it. */
export function workOf(snapshot: Pick<Snapshot, 'work'>): WorkView {
  return snapshot.work ?? DEFAULT_WORK;
}

/** yyyy-mm-dd plus `days` (negative to go back). */
export function addDays(date: string, days: number): string {
  const d = new Date(Date.UTC(+date.slice(0, 4), +date.slice(5, 7) - 1, +date.slice(8, 10) + days));
  return d.toISOString().slice(0, 10);
}

/** ISO day of the week, Monday = 1 … Sunday = 7. */
export function isoDay(date: string): number {
  const d = new Date(Date.UTC(+date.slice(0, 4), +date.slice(5, 7) - 1, +date.slice(8, 10))).getUTCDay();
  return d === 0 ? 7 : d;
}

export const DAY_NAMES = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

export function isWorkingDay(date: string, settings: Pick<WorkSettingsView, 'working_days'>): boolean {
  return settings.working_days.includes(isoDay(date));
}

/** The leave that takes this person out on this day: their own, or a holiday. */
export function leaveOn(
  userId: string | null,
  date: string,
  leave: readonly LeaveView[],
): LeaveView | undefined {
  return leave.find(
    (entry) =>
      date >= entry.start_date &&
      date <= entry.end_date &&
      (!entry.user_id || entry.user_id === userId),
  );
}

/** Whether nobody should expect work from this person on this day. A half day still counts. */
export function isDayOff(
  userId: string | null,
  date: string,
  settings: Pick<WorkSettingsView, 'working_days'>,
  leave: readonly LeaveView[],
): boolean {
  if (!isWorkingDay(date, settings)) return true;
  const away = leaveOn(userId, date, leave);
  return !!away && !away.half_day;
}

/**
 * Working days strictly after `from` up to and including `to`, for one person — weekends,
 * holidays and their full-day leave left out. Zero when `to` is not after `from`.
 */
export function workingDaysBetween(
  from: string,
  to: string,
  settings: Pick<WorkSettingsView, 'working_days'>,
  leave: readonly LeaveView[],
  userId: string | null,
): number {
  let count = 0;
  // Bounded: nothing on screen asks about more than a couple of years.
  for (let day = addDays(from, 1), guard = 0; day <= to && guard < 800; day = addDays(day, 1), guard++) {
    if (!isDayOff(userId, day, settings, leave)) count++;
  }
  return count;
}

/** "due in 3 working days", counting only days this person is expected to work. */
export function workingDueLine(
  dueDate: string | null | undefined,
  userId: string | null,
  work: Pick<WorkView, 'settings' | 'leave'>,
  on: string = today(),
): string {
  if (!dueDate) return 'no due date';
  if (dueDate < on) return dueLine(dueDate, on);
  if (dueDate === on) return 'due today';
  const left = workingDaysBetween(on, dueDate, work.settings, work.leave, userId);
  return left === 1 ? 'due in 1 working day' : `due in ${left} working days`;
}

export type Flag = 'slipping' | 'quiet' | 'at_risk';

export const FLAG_LABEL: Record<Flag, string> = {
  slipping: 'Slipping',
  quiet: 'Quiet',
  at_risk: 'At risk',
};

export const FLAG_HINT: Record<Flag, string> = {
  slipping: 'past its due date and not done',
  quiet: 'active, but nothing logged for a while',
  at_risk: 'due within 3 working days and less than half done',
};

/**
 * What is worth a lead's attention about one assignment today.
 *
 * - **Slipping**: past the due date, not done.
 * - **Quiet**: active, and no work logged for `quiet_after_days` working days (today not counted,
 *   since today is not over). Measured from the last entry, else from when it was started.
 * - **At risk**: not done, due within 3 working days, and under half done.
 */
export function flagsOf(
  assignment: {
    user_id: string;
    status: AssignmentStatus;
    due_date?: string | null;
    started_at?: string | null;
  },
  context: {
    /** yyyy-mm-dd of this person's latest entry on this work, if any. */
    lastLogDate?: string | null;
    /** 0–100: checklist progress if there is a checklist, else deliverable readiness. */
    percentDone: number;
    work: Pick<WorkView, 'settings' | 'leave'>;
  },
  on: string = today(),
): Flag[] {
  if (assignment.status === 'done') return [];
  const { settings, leave } = context.work;
  const flags: Flag[] = [];
  const due = assignment.due_date;

  if (due && due < on) flags.push('slipping');

  if (assignment.status === 'active') {
    const since = context.lastLogDate ?? assignment.started_at?.slice(0, 10) ?? null;
    if (since && since < on) {
      const silent = workingDaysBetween(since, addDays(on, -1), settings, leave, assignment.user_id);
      if (silent >= settings.quiet_after_days) flags.push('quiet');
    }
  }

  if (due && due >= on && context.percentDone < 50) {
    const left = due === on ? 0 : workingDaysBetween(on, due, settings, leave, assignment.user_id);
    if (left <= 3) flags.push('at_risk');
  }
  return flags;
}

/** Hours, as typed into a form: '' for none, otherwise a positive number. */
export function parseHours(value: string): number | null | 'invalid' {
  const trimmed = value.trim();
  if (!trimmed) return null;
  const hours = Number(trimmed);
  if (!Number.isFinite(hours) || hours <= 0) return 'invalid';
  return Math.round(hours * 100) / 100;
}

/** "2.5h" or "" when no hours were given. */
export function hoursLabel(hours: number | null | undefined): string {
  if (hours == null) return '';
  return `${Number(hours).toString()}h`;
}
