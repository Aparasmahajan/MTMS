'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint, EmptyRow, SectionHeading } from '@/components/primitives';
import { send } from '@/lib/client/api';
import { PROCESS_STATUS_LABEL, processDueLine } from '@/lib/shared/process';
import { today } from '@/lib/shared/schedule';
import {
  columnDisplayLabel,
  type ProcessStatus,
  type ProcessStepView,
  type Snapshot,
  type SubModuleView,
} from '@/lib/shared/views';

const STATUS_ORDER: ProcessStatus[] = ['not_started', 'in_progress', 'done', 'skipped'];

const MARK: Record<ProcessStatus, string> = {
  not_started: '○',
  in_progress: '◐',
  done: '●',
  skipped: '–',
};

/**
 * The project's process stages on one sub-module: status, planned date, done date and a note per
 * stage. Stages are set up by the project admin on Configure; planned dates by whoever assigns
 * work; status by the stage's team, or by anybody working on the sub-module.
 */
export function ProcessPanel({ subModule }: { subModule: SubModuleView }) {
  const { snapshot, apply, can, reasonFor, words } = useTracker();
  const steps = subModule.process ?? [];
  /** "VALID.Y·LAB, VALID.Y·PROD" — what a tracked stage follows. */
  function followed(step: ProcessStepView): string {
    const stage = snapshot.config.process_stages?.find((candidate) => candidate.id === step.stage_id);
    const keys = stage?.column_keys ?? [];
    const optional = stage?.optional_column_keys ?? [];
    return snapshot.config.columns
      .filter((column) => column.active && keys.includes(column.key))
      .map((column) => columnDisplayLabel(column) + (optional.includes(column.key) ? ' (not required)' : ''))
      .join(', ');
  }
  const canPlan = can('assignment.manage') && !subModule.closed;
  const [open, setOpen] = useState<string | null>(null);
  const [note, setNote] = useState('');

  const done = steps.filter((step) => step.status === 'done' || step.status === 'skipped').length;
  const late = steps.filter((step) => step.days_late > 0 && step.status !== 'done').length;

  function save(step: ProcessStepView, body: Record<string, string | null>) {
    return apply(null, () =>
      send<Snapshot>(`/api/v1/sub-modules/${subModule.id}/process/${step.stage_id}`, 'PATCH', body),
    );
  }

  if (steps.length === 0) {
    return (
      <>
        <SectionHeading>Process</SectionHeading>
        <Blueprint padded={false}>
          <EmptyRow>
            {can('project.config')
              ? `This project has no process stages yet. Add them on Configure → Workflow; every ${words.subModule.lower} then gets them.`
              : 'This project has no process stages. A project admin sets them up.'}
          </EmptyRow>
        </Blueprint>
      </>
    );
  }

  return (
    <>
      <SectionHeading>
        Process · {done}/{steps.length} done{late ? ` · ${late} late` : ''}
      </SectionHeading>
      <Blueprint padded={false}>
        {steps.map((step) => {
          const expanded = open === step.stage_id;
          const due = processDueLine(step);
          const lateNow = step.days_late > 0;
          const markReason = subModule.closed
            ? `This ${words.subModule.lower} is signed off. Reopen it first.`
            : step.role_name
              ? `Marked by ${step.role_name}.`
              : `Only people working on this ${words.subModule.lower} can mark it.`;
          return (
            <div key={step.stage_id} style={{ borderBottom: '1px solid var(--color-divider)' }}>
              <div
                style={{
                  display: 'grid',
                  gridTemplateColumns: '22px minmax(0, 1fr) 128px 140px',
                  gap: 'var(--space-3)',
                  alignItems: 'center',
                  padding: 'var(--space-2) var(--space-4)',
                }}
              >
                <span
                  aria-hidden
                  style={{
                    fontSize: 14,
                    color:
                      step.status === 'done'
                        ? 'var(--color-accent)'
                        : lateNow
                          ? 'var(--color-danger)'
                          : 'var(--color-neutral-600)',
                  }}
                >
                  {MARK[step.status]}
                </span>
                <button
                  type="button"
                  onClick={() => {
                    setOpen(expanded ? null : step.stage_id);
                    setNote(step.note ?? '');
                  }}
                  style={{
                    border: 0,
                    background: 'transparent',
                    padding: 0,
                    textAlign: 'left',
                    cursor: 'pointer',
                    minWidth: 0,
                  }}
                  aria-expanded={expanded}
                  title="Show dates and note"
                >
                  <div style={{ fontSize: 13 }}>
                    {step.name}
                    {step.role_name ? (
                      <span className="tag tag-neutral" style={{ marginLeft: 6, fontSize: 10 }}>
                        {step.role_name}
                      </span>
                    ) : null}
                  </div>
                  <div
                    style={{
                      fontSize: 11,
                      color:
                        lateNow && step.status !== 'done'
                          ? 'var(--color-danger)'
                          : 'var(--color-neutral-600)',
                    }}
                  >
                    {[
                      due,
                      step.done_by && step.status === 'done' ? `by ${step.done_by}` : null,
                      step.note ? '“' + step.note + '”' : null,
                    ]
                      .filter(Boolean)
                      .join(' · ') || 'no date planned'}
                  </div>
                </button>
{step.tracked ? (
                  <div
                    style={{ display: 'flex', gap: 6, alignItems: 'center', fontSize: 12 }}
                    title={`Follows ${followed(step)}: in progress once any of them moves, done when all are. Nobody marks it.`}
                  >
                    <span>{PROCESS_STATUS_LABEL[step.status]}</span>
                    <span className="tag tag-neutral" style={{ fontSize: 10 }}>
                      auto
                    </span>
                  </div>
                ) : (
                                  <select
                    className="input"
                    style={{ padding: '2px 6px', fontSize: 12 }}
                    value={step.status}
                    disabled={!step.can_mark}
                    title={step.can_mark ? `Status of ${step.name}` : markReason}
                    aria-label={`Status of ${step.name}`}
                    onChange={(event) => void save(step, { status: event.target.value })}
                  >
                    {STATUS_ORDER.map((status) => (
                      <option key={status} value={status}>
                        {PROCESS_STATUS_LABEL[status]}
                      </option>
                    ))}
                  </select>
                )}
                <input
                  className="input"
                  type="date"
                  style={{ padding: '2px 6px', fontSize: 12 }}
                  value={step.planned_date ?? ''}
                  disabled={!canPlan}
                  title={canPlan ? `Planned date for ${step.name}` : reasonFor('assignment.manage')}
                  aria-label={`Planned date for ${step.name}`}
                  onChange={(event) =>
                    void save(step, {
                      planned_date: event.target.value || null,
                    })
                  }
                />
              </div>

              {expanded ? (
                <div
                  style={{
                    padding: '0 var(--space-4) var(--space-3) calc(22px + var(--space-3) + var(--space-4))',
                    display: 'grid',
                    gap: 'var(--space-2)',
                    fontSize: 12,
                  }}
                >
                  {step.description ? (
                    <div style={{ color: 'var(--color-neutral-700)' }}>{step.description}</div>
                  ) : null}
                  <div
                    style={{
                      display: 'flex',
                      gap: 'var(--space-3)',
                      flexWrap: 'wrap',
                      alignItems: 'center',
                    }}
                  >
{step.tracked ? (
                      <span style={{ color: 'var(--color-neutral-700)' }}>
                        Follows {followed(step)} — moves on its own as those cells are updated.{' '}
                        <button
                          type="button"
                          disabled={!step.can_mark}
                          title={step.can_mark ? undefined : markReason}
                          onClick={() =>
                            void save(step, { status: step.status === 'skipped' ? 'not_started' : 'skipped' })
                          }
                          style={{
                            border: 0,
                            background: 'transparent',
                            padding: 0,
                            fontSize: 12,
                            textDecoration: 'underline',
                            cursor: step.can_mark ? 'pointer' : 'not-allowed',
                            color: 'var(--color-neutral-600)',
                          }}
                        >
                          {step.status === 'skipped' ? 'it applies here after all' : 'does not apply here (skip)'}
                        </button>
                      </span>
                    ) : (
                                          <label style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                        Done on
                        <input
                          className="input"
                          type="date"
                          style={{ padding: '2px 6px', fontSize: 12, width: 150 }}
                          value={step.done_date ?? ''}
                          max={today()}
                          disabled={!step.can_mark || step.status !== 'done'}
                          title={
                            step.status !== 'done'
                              ? 'Mark the stage done first; the done date defaults to today.'
                              : step.can_mark
                                ? 'When it was actually done'
                                : markReason
                          }
                          onChange={(event) =>
                            event.target.value && void save(step, { done_date: event.target.value })
                          }
                        />
                      </label>
                    )}
                    <span style={{ color: 'var(--color-neutral-600)' }}>
                      {step.updated_by
                        ? `last changed by ${step.updated_by}${step.updated_at ? `, ${step.updated_at.slice(0, 16).replace('T', ' ')}` : ''}`
                        : 'never changed'}
                    </span>
                  </div>
                  <form
                    onSubmit={(event) => {
                      event.preventDefault();
                      void save(step, { note: note.trim() });
                    }}
                    style={{ display: 'flex', gap: 'var(--space-2)' }}
                  >
                    <input
                      className="input"
                      style={{ flex: 1, fontSize: 12 }}
                      value={note}
                      maxLength={500}
                      disabled={!step.can_mark}
                      placeholder="Note — what is holding it, what was decided"
                      aria-label={`Note on ${step.name}`}
                      onChange={(event) => setNote(event.target.value)}
                    />
                    <button
                      type="submit"
                      className="btn btn-secondary"
                      disabled={!step.can_mark || note.trim() === (step.note ?? '')}
                    >
                      Save note
                    </button>
                  </form>
                </div>
              ) : null}
            </div>
          );
        })}
      </Blueprint>
      <div
        style={{
          marginTop: 'var(--space-2)',
          fontSize: 12,
          color: 'var(--color-neutral-600)',
          lineHeight: 1.4,
        }}
      >
        Planned dates are set by whoever assigns work; lateness is counted from them. Stages marked “auto”
        follow deliverable columns and move on their own. Click a stage for its done date and note.
      </div>
    </>
  );
}
