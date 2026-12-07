import { hoursLabel, workOf } from '@/lib/shared/schedule';
import type { Snapshot, SubModuleView } from '@/lib/shared/views';

export type TimelineKind = 'work' | 'step' | 'process' | 'deliverable' | 'ticket' | 'change';

export type TimelineItem = {
  key: string;
  /** ISO timestamp, or yyyy-mm-dd for work logged against a day. Sorted as text. */
  at: string;
  day: string;
  kind: TimelineKind;
  who: string;
  text: string;
  /** Second line, shown when the day is opened. */
  detail?: string;
  blocker?: string | null;
  /** The audit label (column, MODULE, PROCESS…) when there is one. */
  label?: string;
  /** How many identical entries in a row this one stands for. */
  repeat?: number;
};

export const KIND_LABEL: Record<TimelineKind, string> = {
  work: 'work',
  step: 'checklist',
  process: 'process',
  deliverable: 'deliverable',
  ticket: 'ticket',
  change: 'change',
};

/** Everything that happened on one sub-module, newest first. Pure, so it can be tested. */
export function timelineItems(snapshot: Snapshot, subModule: SubModuleView): TimelineItem[] {
  const list: TimelineItem[] = [];
  for (const log of workOf(snapshot).logs) {
    if (log.sub_module_id !== subModule.id) continue;
    list.push({
      key: `w${log.id}`,
      at: `${log.work_date}T23:59:59${log.created_at}`,
      day: log.work_date,
      kind: 'work',
      who: log.display_name,
      text: log.summary,
      detail: [
        log.label.includes('→') ? `on ${log.label.split('→')[1]?.trim()}` : null,
        log.step_name ? `step: ${log.step_name}` : null,
        hoursLabel(log.hours) || null,
        `written ${log.created_at.slice(0, 16).replace('T', ' ')}`,
      ]
        .filter(Boolean)
        .join(' · '),
      blocker: log.blocker,
    });
  }
  const stepLists = [
    ...subModule.step_lists.map((list) => ({
      list,
      where: null as string | null,
    })),
    ...subModule.sub_activities.flatMap((sub) => sub.step_lists.map((list) => ({ list, where: sub.name }))),
  ];
  for (const { list: stepList, where } of stepLists) {
    for (const entry of stepList.entries) {
      for (const event of entry.history) {
        list.push({
          key: `s${event.id}`,
          at: event.at,
          day: event.at.slice(0, 10),
          kind: 'step',
          who: event.by,
          text: `${entry.name}: ${event.what}`,
          detail: [
            stepList.name,
            where ? `on ${where}` : null,
            event.is_override ? 'override' : null,
            event.reason,
          ]
            .filter(Boolean)
            .join(' · '),
        });
      }
    }
  }
  for (const entry of snapshot.audit) {
    if (entry.sub_module_id !== subModule.id) continue;
    const kind: TimelineKind =
      entry.label === 'PROCESS'
        ? 'process'
        : entry.label === 'TICKET'
          ? 'ticket'
          : entry.scope === 'cell'
            ? 'deliverable'
            : 'change';
    list.push({
      key: `a${entry.id}`,
      at: entry.at,
      day: entry.at.slice(0, 10),
      kind,
      who: entry.who,
      text: kind === 'deliverable' ? `${entry.label}: ${entry.what}` : entry.what,
      label: entry.label,
      detail: `${entry.label} · ${entry.at.slice(11, 19)} UTC`,
    });
  }
  return list.sort((a, b) => b.at.localeCompare(a.at));
}

/** Merges runs of the same person doing the same thing, so a dozen toggles read as one line ×12. */
export function collapseRepeats(items: readonly TimelineItem[]): TimelineItem[] {
  const out: TimelineItem[] = [];
  for (const item of items) {
    const last = out[out.length - 1];
    if (
      last &&
      last.who === item.who &&
      last.text === item.text &&
      last.kind === item.kind &&
      !item.blocker
    ) {
      last.repeat = (last.repeat ?? 1) + 1;
      continue;
    }
    out.push({ ...item });
  }
  return out;
}
