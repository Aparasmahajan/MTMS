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

/** Where a sub-module stands in its process, for the Pipeline. */
export interface PipelinePosition {
  /** Index into the active stages, or `stages.length` when every stage is finished. */
  index: number;
  /** The stage it is at; null once finished. */
  step: ProcessStepView | null;
  /** Earlier stages it has moved past without finishing — usually a box nobody ticked. */
  passed: ProcessStepView[];
}

const finished = (step: ProcessStepView) => step.status === 'done' || step.status === 'skipped';

/**
 * The stage a sub-module is at: the first unfinished stage after the furthest one with any
 * activity. Measured from the furthest point rather than the first gap, so that one stage
 * nobody marked does not hold a sub-module at the start while its deliverables reach prod —
 * the stages it skipped over are returned in `passed`, for the card to point at.
 */
export function pipelinePosition(steps: ProcessStepView[]): PipelinePosition {
  let furthest = -1;
  steps.forEach((step, index) => {
    if (step.status === 'in_progress' || step.status === 'done') furthest = index;
  });
  let index = Math.max(furthest, 0);
  if (furthest >= 0 && finished(steps[furthest] as ProcessStepView)) index = furthest + 1;
  while (index < steps.length && finished(steps[index] as ProcessStepView)) index += 1;
  return {
    index,
    step: steps[index] ?? null,
    passed: steps.slice(0, Math.min(index, steps.length)).filter((step) => !finished(step)),
  };
}
