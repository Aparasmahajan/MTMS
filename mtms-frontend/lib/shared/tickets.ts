import type { Snapshot, ThreadView, TicketStageView, TicketType } from './views';

/**
 * Tickets: every topic raised on a module, sub-module or sub-activity, with a type, a stage and
 * an assignee. Pure helpers shared by the board, the panels and the timeline, so "overdue" and
 * "open" mean the same thing on every screen.
 */

export const TICKET_TYPES: { value: TicketType; label: string; hint: string }[] = [
  { value: 'question', label: 'Question', hint: 'Something somebody needs answered.' },
  { value: 'issue', label: 'Issue', hint: 'Something is wrong or blocked.' },
  { value: 'delay', label: 'Delay', hint: 'The work will slip — how long, and why.' },
  { value: 'redesign', label: 'Redesign', hint: 'The approach has to change.' },
  { value: 'defect', label: 'Defect', hint: 'Found in testing or on a production run.' },
];

export function typeLabel(type: TicketType): string {
  return TICKET_TYPES.find((option) => option.value === type)?.label ?? type;
}

export function ticketLabel(ticket: Pick<ThreadView, 'number'>): string {
  return ticket.number > 0 ? `#${ticket.number}` : '#—';
}

/** Today as yyyy-mm-dd in local time, which is how due dates are written. */
export function todayIso(now: Date = new Date()): string {
  const month = String(now.getMonth() + 1).padStart(2, '0');
  const day = String(now.getDate()).padStart(2, '0');
  return `${now.getFullYear()}-${month}-${day}`;
}

/** Past its due date and not in a closed stage. Worked out here because a cached snapshot can outlive a midnight. */
export function isOverdue(ticket: Pick<ThreadView, 'due_date' | 'stage_category'>, today: string): boolean {
  return (
    Boolean(ticket.due_date) && ticket.stage_category !== 'closed' && today > (ticket.due_date as string)
  );
}

/** Whole days in the current stage, from when it entered it. */
export function daysInStage(
  ticket: Pick<ThreadView, 'in_stage_since' | 'opened_at'>,
  now: Date = new Date(),
): number {
  const since = Date.parse(ticket.in_stage_since ?? ticket.opened_at);
  if (Number.isNaN(since)) return 0;
  return Math.max(0, Math.floor((now.getTime() - since) / 86_400_000));
}

export function isOpen(ticket: Pick<ThreadView, 'stage_category'>): boolean {
  return ticket.stage_category !== 'closed';
}

export interface TicketFilters {
  module?: string;
  subModule?: string;
  type?: TicketType | '';
  /** A user id, `none` for unassigned, or empty for anybody. */
  assignee?: string;
  overdue?: boolean;
  /** Raised by the reader or assigned to them. */
  mine?: boolean;
  readerId?: string;
  text?: string;
}

export function filterTickets(
  tickets: readonly ThreadView[],
  filters: TicketFilters,
  today: string,
): ThreadView[] {
  const text = filters.text?.trim().toLowerCase() ?? '';
  return tickets.filter((ticket) => {
    if (filters.module && ticket.module_name !== filters.module) return false;
    if (filters.subModule && ticket.sub_module_id !== filters.subModule) return false;
    if (filters.type && ticket.type !== filters.type) return false;
    if (filters.assignee === 'none' && ticket.assignee_id) return false;
    if (filters.assignee && filters.assignee !== 'none' && ticket.assignee_id !== filters.assignee)
      return false;
    if (filters.overdue && !isOverdue(ticket, today)) return false;
    if (filters.mine && !(ticket.mine || (filters.readerId && ticket.assignee_id === filters.readerId))) {
      return false;
    }
    if (
      text &&
      !`${ticketLabel(ticket)} ${ticket.topic} ${ticket.scope_label} ${ticket.ticket_key ?? ''}`
        .toLowerCase()
        .includes(text)
    ) {
      return false;
    }
    return true;
  });
}

/**
 * The board's columns: every active stage in order, plus any archived stage that still has a
 * ticket in it — hiding those would hide the tickets.
 */
export function boardColumns(
  stages: readonly TicketStageView[],
  tickets: readonly ThreadView[],
): { stage: TicketStageView; tickets: ThreadView[] }[] {
  const firstOpen = stages.find((stage) => !stage.archived && stage.category === 'open') ?? stages[0];
  const byStage = new Map<string, ThreadView[]>();
  for (const ticket of tickets) {
    const key =
      ticket.stage_id && stages.some((stage) => stage.id === ticket.stage_id)
        ? ticket.stage_id
        : firstOpen?.id;
    if (!key) continue;
    byStage.set(key, [...(byStage.get(key) ?? []), ticket]);
  }
  return stages
    .filter((stage) => !stage.archived || (byStage.get(stage.id)?.length ?? 0) > 0)
    .map((stage) => ({ stage, tickets: byStage.get(stage.id) ?? [] }));
}

/** The people a ticket can be assigned to: the project's members, by name. */
export function assignable(
  snapshot: Pick<Snapshot, 'members' | 'users'>,
): { id: string; name: string; email: string }[] {
  const seen = new Map<string, { name: string; email: string }>();
  for (const member of snapshot.members ?? []) {
    if (member.status === 'active') {
      seen.set(member.user_id, { name: member.display_name, email: member.email ?? '' });
    }
  }
  if (seen.size === 0) {
    for (const user of snapshot.users ?? []) {
      if (user.status === 'active') seen.set(user.id, { name: user.display_name, email: user.email ?? '' });
    }
  }
  return [...seen.entries()]
    .map(([id, person]) => ({ id, ...person }))
    .sort((a, b) => a.name.localeCompare(b.name));
}

/** The open tickets on one sub-module, directly or through its sub-activities. */
export function openTicketsOn(tickets: readonly ThreadView[], subModuleId: string): ThreadView[] {
  return tickets.filter((ticket) => ticket.sub_module_id === subModuleId && isOpen(ticket));
}
