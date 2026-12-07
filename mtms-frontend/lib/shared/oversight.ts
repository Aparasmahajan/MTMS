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
