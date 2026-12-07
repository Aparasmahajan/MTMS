import { today } from '@/lib/shared/schedule';
import type { ProcessStatus, ProcessStepView } from '@/lib/shared/views';

export const PROCESS_STATUS_LABEL: Record<ProcessStatus, string> = {
  not_started: 'Not started',
  in_progress: 'In progress',
  done: 'Done',
  skipped: 'Skipped',
};

/** "3 days late", "due in 2 days", "due today", "done on time" — the one line under a stage. */
export function processDueLine(step: ProcessStepView, now = today()): string | null {
  if (step.status === 'skipped') return 'not applicable';
  if (step.status === 'done') {
    if (!step.planned_date) return step.done_date ? `done ${step.done_date}` : 'done';
    return step.days_late > 0
      ? `done ${step.done_date} · ${step.days_late} day${step.days_late === 1 ? '' : 's'} late`
      : `done ${step.done_date} · on time`;
  }
  if (!step.planned_date) return null;
  if (step.days_late > 0)
    return `${step.days_late} day${step.days_late === 1 ? '' : 's'} late (planned ${step.planned_date})`;
  const days = Math.round(
    (Date.parse(`${step.planned_date}T00:00:00Z`) - Date.parse(`${now}T00:00:00Z`)) / 86_400_000,
  );
  if (days === 0) return 'due today';
  return `due in ${days} day${days === 1 ? '' : 's'} (${step.planned_date})`;
}
