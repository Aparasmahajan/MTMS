import type { AssignmentStatus } from './views';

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
