/**
 * Allocation: how much of each person's time each project holds, and what is free. Set by hand by
 * admins; only admins and above see it. Mirrors `AllocationsView` on the service.
 */

export interface AllocationRow {
  project_id: string;
  project_key: string;
  percent: number;
  from_date: string;
  /** null: no end. */
  to_date: string | null;
  /** null when the reader does not manage that project. */
  note: string | null;
  set_by: string;
  set_at: string;
}

export interface AllocationPerson {
  user_id: string;
  display_name: string;
  email: string;
  status: string;
  /** Has a role across the organisation rather than on named projects. */
  all_projects: boolean;
  member_of: string[];
  allocated_today: number;
  free_today: number;
  rows: AllocationRow[];
}

export interface AllocationsView {
  today: string;
  projects: { id: string; key: string; name: string; archived: boolean }[];
  people: AllocationPerson[];
  /** Projects the reader may set shares on. */
  manageable: string[];
  may_over_allocate: boolean;
}

export const PERCENT_STEPS = Array.from({ length: 21 }, (_, index) => index * 5);

/** The percent one project (or every project, without one) holds of a person on `day`. */
export function heldOn(person: Pick<AllocationPerson, 'rows'>, day: string, projectId?: string): number {
  return person.rows
    .filter((row) => !projectId || row.project_id === projectId)
    .filter((row) => row.from_date <= day && (!row.to_date || row.to_date >= day))
    .reduce((sum, row) => sum + row.percent, 0);
}

/** What each project holds today, for a one-line summary: [["ALPHA", 20], ["BETA", 30]]. */
export function sharesOn(person: Pick<AllocationPerson, 'rows'>, day: string): [string, number][] {
  const byKey = new Map<string, number>();
  for (const row of person.rows) {
    if (row.from_date <= day && (!row.to_date || row.to_date >= day)) {
      byKey.set(row.project_key, (byKey.get(row.project_key) ?? 0) + row.percent);
    }
  }
  return Array.from(byKey.entries()).sort((a, b) => a[0].localeCompare(b[0]));
}

/** "ALPHA 20 · BETA 30 · free 50", or "free 100" for somebody nobody holds. */
export function allocationLine(person: Pick<AllocationPerson, 'rows'>, day: string): string {
  const shares = sharesOn(person, day);
  const total = shares.reduce((sum, [, percent]) => sum + percent, 0);
  const parts = shares.map(([key, percent]) => `${key} ${percent}`);
  parts.push(total > 100 ? `over by ${total - 100}` : `free ${100 - total}`);
  return parts.join(' · ');
}

/** "from 2026-12-14", "2026-12-14 → 2027-01-31". */
export function rangeLabel(row: Pick<AllocationRow, 'from_date' | 'to_date'>): string {
  return row.to_date ? `${row.from_date} → ${row.to_date}` : `from ${row.from_date}`;
}

/** Ids of the projects holding any of a person's time between `from` and `to` (null: no end). */
export function holdersBetween(
  person: Pick<AllocationPerson, 'rows'>,
  from: string,
  to: string | null,
): string[] {
  const ids = new Set<string>();
  for (const row of person.rows) {
    const startsInTime = !to || row.from_date <= to;
    const endsAfter = !row.to_date || row.to_date >= from;
    if (startsInTime && endsAfter) ids.add(row.project_id);
  }
  return Array.from(ids);
}
