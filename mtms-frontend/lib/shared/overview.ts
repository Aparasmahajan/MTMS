import { pipelinePosition } from './process';
import { daysBetween, today as todayOf } from './schedule';
import { isOpen, isOverdue } from './tickets';
import type { OwnerGroupView, Snapshot, ThreadView, TicketStageView } from './views';

/** How many sub-modules sit at each process stage — the Pipeline in one row. */
export interface ProcessSummary {
  stages: { id: string; name: string; count: number; late: number }[];
  finished: number;
}

/** Null when the project has no process stages; the readiness figures cover it then. */
export function processSummary(snapshot: Pick<Snapshot, 'sub_modules' | 'config'>): ProcessSummary | null {
  const stages = (snapshot.config.process_stages ?? []).filter((stage) => !stage.archived);
  if (stages.length === 0) return null;
  const rows = stages.map((stage) => ({ id: stage.id, name: stage.name, count: 0, late: 0 }));
  let finished = 0;
  for (const subModule of snapshot.sub_modules) {
    const position = pipelinePosition(subModule.process ?? []);
    const row = rows[position.index];
    if (!row) {
      finished += 1;
      continue;
    }
    row.count += 1;
    if (position.step && position.step.days_late > 0) row.late += 1;
  }
  return { stages: rows, finished };
}

/** Days lost to delays, by the cause each delay ticket gave. Largest first. */
export function delayByCause(tickets: ThreadView[]): { cause: string; days: number; tickets: number }[] {
  const byCause = new Map<string, { days: number; tickets: number }>();
  for (const ticket of tickets) {
    if (ticket.type !== 'delay') continue;
    const cause = ticket.cause?.trim() || 'No cause given';
    const row = byCause.get(cause) ?? { days: 0, tickets: 0 };
    row.days += ticket.delay_days ?? 0;
    row.tickets += 1;
    byCause.set(cause, row);
  }
  return [...byCause.entries()]
    .map(([cause, row]) => ({ cause, ...row }))
    .sort((a, b) => b.days - a.days || b.tickets - a.tickets || a.cause.localeCompare(b.cause));
}

/** Open tickets per open or active stage, in board order, with how many are overdue. */
export function openTicketsByStage(
  tickets: ThreadView[],
  stages: TicketStageView[],
  on: string,
): { id: string; label: string; count: number; overdue: number }[] {
  const open = tickets.filter(isOpen);
  const firstOpen = stages.find((stage) => !stage.archived && stage.category === 'open');
  return stages
    .filter((stage) => stage.category !== 'closed')
    .map((stage) => {
      const here = open.filter(
        (ticket) => ticket.stage_id === stage.id || (!ticket.stage_id && stage.id === firstOpen?.id),
      );
      return {
        id: stage.id,
        label: stage.label,
        count: here.length,
        overdue: here.filter((ticket) => isOverdue(ticket, on)).length,
      };
    })
    .filter((row) => row.count > 0 || !stages.find((stage) => stage.id === row.id)?.archived);
}

export interface OverdueAssignment {
  ownerId: string;
  name: string;
  team: string;
  subModuleId: string;
  /** "SBC · 5_SIP_FILTER" or "SBC · 5_SIP_FILTER · Leg A". */
  label: string;
  dueDate: string;
  daysLate: number;
}

/**
 * Every assignment past its due date and not finished, on a sub-module or one of its
 * sub-activities. One row per assignment, latest first. An assignment on a module shows on every
 * sub-module under it, so rows are kept once per assignment.
 */
export function overdueAssignments(
  snapshot: Pick<Snapshot, 'sub_modules'>,
  on: string = todayOf(),
): OverdueAssignment[] {
  const seen = new Set<string>();
  const rows: OverdueAssignment[] = [];
  const collect = (groups: OwnerGroupView[], subModuleId: string, label: string) => {
    for (const group of groups) {
      for (const person of group.people) {
        if (seen.has(person.owner_id) || person.status === 'done' || !person.due_date) continue;
        const late = daysBetween(person.due_date, on);
        if (late <= 0) continue;
        seen.add(person.owner_id);
        rows.push({
          ownerId: person.owner_id,
          name: person.display_name,
          team: group.label,
          subModuleId,
          label,
          dueDate: person.due_date,
          daysLate: late,
        });
      }
    }
  };
  for (const subModule of snapshot.sub_modules) {
    const label = `${subModule.module_name} · ${subModule.name}`;
    collect(subModule.owners, subModule.id, label);
    for (const subActivity of subModule.sub_activities) {
      collect(subActivity.owners, subModule.id, `${label} · ${subActivity.name}`);
    }
  }
  return rows.sort((a, b) => b.daysLate - a.daysLate || a.label.localeCompare(b.label));
}
