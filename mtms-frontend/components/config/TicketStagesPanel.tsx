'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint } from '@/components/primitives';
import { send } from '@/lib/client/api';
import type { Snapshot, TicketCategory, TicketStageView } from '@/lib/shared/views';

const quiet = (enabled: boolean) =>
  ({
    fontSize: 12,
    color: 'var(--color-neutral-600)',
    border: 0,
    background: 'transparent',
    cursor: enabled ? 'pointer' : 'not-allowed',
    padding: 0,
  }) as const;

const CATEGORY_LABEL: Record<TicketCategory, string> = {
  open: 'Open — not picked up',
  active: 'Active — being worked',
  closed: 'Closed — finished',
};

/**
 * Configure → Tickets: the stages a ticket moves through, and the causes a delay can give.
 *
 * Stages are per project. Each has a category, which is what the app reads: new tickets start in
 * the first open stage, and entering a closed one marks the ticket resolved. At least one open
 * stage always stays. Archiving keeps the tickets in it — they still show on the board.
 */
export function TicketStagesPanel() {
  const { snapshot, apply, can, reasonFor } = useTracker();
  const canConfig = can('project.config');
  const stages = snapshot.config.ticket_stages ?? [];
  const active = stages.filter((stage) => !stage.archived);
  const archived = stages.filter((stage) => stage.archived);

  const [label, setLabel] = useState('');
  const [category, setCategory] = useState<TicketCategory>('active');
  const [editing, setEditing] = useState<{ id: string; label: string } | null>(null);
  const [causes, setCauses] = useState<string | null>(null);
  const savedCauses = snapshot.config.delay_causes ?? [];

  function patch(stage: TicketStageView, body: Record<string, unknown>) {
    return apply(null, () => send<Snapshot>(`/api/v1/tickets/stages/${stage.id}`, 'PATCH', body));
  }

  function move(index: number, by: number) {
    const order = active.map((stage) => stage.id);
    const target = index + by;
    if (target < 0 || target >= order.length) return;
    [order[index], order[target]] = [order[target] as string, order[index] as string];
    void apply(null, () => send<Snapshot>('/api/v1/tickets/stages/order', 'POST', { stage_ids: order }));
  }

  const denied = canConfig ? undefined : reasonFor('project.config');

  return (
    <Blueprint>
      <div
        style={{
          display: 'flex',
          alignItems: 'baseline',
          justifyContent: 'space-between',
          gap: 'var(--space-3)',
          marginBottom: 'var(--space-3)',
          flexWrap: 'wrap',
        }}
      >
        <h4 className="section-heading" style={{ margin: 0 }}>
          Ticket stages
        </h4>
        <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          the columns of the Tickets board, in order
        </span>
      </div>

      {active.map((stage, index) => {
        const isEditing = editing?.id === stage.id;
        return (
          <div
            key={stage.id}
            style={{
              display: 'grid',
              gridTemplateColumns: '28px minmax(0, 1fr) 200px auto',
              gap: 'var(--space-3)',
              alignItems: 'center',
              padding: 'var(--space-2) 0',
              borderBottom: '1px solid var(--color-divider)',
            }}
          >
            <span className="tabular" style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
              {index + 1}.
            </span>
            {isEditing ? (
              <form
                onSubmit={(event) => {
                  event.preventDefault();
                  void patch(stage, { label: editing.label }).then((saved) => {
                    if (saved) setEditing(null);
                  });
                }}
                style={{ display: 'flex', gap: 'var(--space-2)' }}
              >
                <input
                  className="input"
                  autoFocus
                  style={{ flex: 1 }}
                  value={editing.label}
                  maxLength={60}
                  onChange={(event) => setEditing({ ...editing, label: event.target.value })}
                  onKeyDown={(event) => {
                    if (event.key === 'Escape') setEditing(null);
                  }}
                  aria-label="Stage name"
                />
                <button type="submit" className="btn btn-secondary">
                  Save
                </button>
              </form>
            ) : (
              <div style={{ fontSize: 13 }}>
                {stage.label}
                <span
                  style={{ marginLeft: 'var(--space-2)', fontSize: 11, color: 'var(--color-neutral-600)' }}
                >
                  {stage.tickets} ticket{stage.tickets === 1 ? '' : 's'}
                </span>
              </div>
            )}
            <select
              className="input"
              style={{ padding: '2px 6px', fontSize: 12 }}
              value={stage.category}
              disabled={!canConfig}
              title={denied ?? 'What this stage means'}
              aria-label={`What ${stage.label} means`}
              onChange={(event) => void patch(stage, { category: event.target.value })}
            >
              {(Object.keys(CATEGORY_LABEL) as TicketCategory[]).map((option) => (
                <option key={option} value={option}>
                  {CATEGORY_LABEL[option]}
                </option>
              ))}
            </select>
            <div style={{ display: 'flex', gap: 'var(--space-2)' }}>
              <button
                type="button"
                disabled={!canConfig || index === 0}
                onClick={() => move(index, -1)}
                style={quiet(canConfig && index > 0)}
                aria-label={`Move ${stage.label} up`}
              >
                ↑
              </button>
              <button
                type="button"
                disabled={!canConfig || index === active.length - 1}
                onClick={() => move(index, 1)}
                style={quiet(canConfig && index < active.length - 1)}
                aria-label={`Move ${stage.label} down`}
              >
                ↓
              </button>
              <button
                type="button"
                disabled={!canConfig}
                title={denied}
                onClick={() => setEditing({ id: stage.id, label: stage.label })}
                style={quiet(canConfig)}
              >
                rename
              </button>
              <button
                type="button"
                disabled={!canConfig}
                title={denied ?? 'Hide it from the board. Tickets in it stay, and it can be restored.'}
                onClick={() => {
                  if (
                    !window.confirm(
                      `Archive “${stage.label}”?\n\nNobody can move a ticket into it. ${stage.tickets ? `The ${stage.tickets} ticket${stage.tickets === 1 ? '' : 's'} in it stay where they are until moved.` : ''}`,
                    )
                  )
                    return;
                  void patch(stage, { archived: true });
                }}
                style={quiet(canConfig)}
              >
                archive
              </button>
            </div>
          </div>
        );
      })}

      <form
        onSubmit={(event) => {
          event.preventDefault();
          if (!label.trim()) return;
          void apply(null, () =>
            send<Snapshot>('/api/v1/tickets/stages', 'POST', { label: label.trim(), category }),
          ).then((saved) => {
            if (saved) setLabel('');
          });
        }}
        style={{ display: 'flex', gap: 'var(--space-2)', paddingTop: 'var(--space-3)', flexWrap: 'wrap' }}
      >
        <input
          className="input"
          style={{ flex: 1, minWidth: 180 }}
          value={label}
          maxLength={60}
          placeholder="New stage, e.g. Blocked, With vendor"
          aria-label="New stage name"
          onChange={(event) => setLabel(event.target.value)}
        />
        <select
          className="input"
          style={{ width: 200 }}
          value={category}
          aria-label="What the new stage means"
          onChange={(event) => setCategory(event.target.value as TicketCategory)}
        >
          {(Object.keys(CATEGORY_LABEL) as TicketCategory[]).map((option) => (
            <option key={option} value={option}>
              {CATEGORY_LABEL[option]}
            </option>
          ))}
        </select>
        <button type="submit" className="btn btn-primary" disabled={!canConfig} title={denied}>
          Add stage
        </button>
      </form>

      {archived.length ? (
        <div style={{ marginTop: 'var(--space-3)', fontSize: 12, color: 'var(--color-neutral-600)' }}>
          Archived:{' '}
          {archived.map((stage, index) => (
            <span key={stage.id}>
              {index ? ', ' : ''}
              {stage.label}
              {stage.tickets ? ` (${stage.tickets})` : ''}{' '}
              <button
                type="button"
                disabled={!canConfig}
                title={denied}
                style={{ ...quiet(canConfig), textDecoration: 'underline' }}
                onClick={() => void patch(stage, { archived: false })}
              >
                restore
              </button>
            </span>
          ))}
        </div>
      ) : null}

      <div style={{ marginTop: 'var(--space-6)' }}>
        <h4 className="section-heading" style={{ margin: '0 0 var(--space-2)' }}>
          Delay causes
        </h4>
        <div style={{ fontSize: 12, color: 'var(--color-neutral-600)', marginBottom: 'var(--space-2)' }}>
          What a delay ticket can give as its reason — one per line.
        </div>
        <form
          onSubmit={(event) => {
            event.preventDefault();
            if (causes === null) return;
            void apply(null, () =>
              send<Snapshot>('/api/v1/tickets/settings', 'PATCH', {
                delay_causes: causes
                  .split('\n')
                  .map((line) => line.trim())
                  .filter(Boolean),
              }),
            ).then((saved) => {
              if (saved) setCauses(null);
            });
          }}
          style={{ display: 'grid', gap: 'var(--space-2)', maxWidth: 420 }}
        >
          <textarea
            className="input"
            rows={Math.min(10, Math.max(4, savedCauses.length + 1))}
            value={causes ?? savedCauses.join('\n')}
            disabled={!canConfig}
            title={denied}
            onChange={(event) => setCauses(event.target.value)}
            aria-label="Delay causes"
          />
          <div>
            <button type="submit" className="btn btn-secondary" disabled={!canConfig || causes === null}>
              Save causes
            </button>
          </div>
        </form>
      </div>
    </Blueprint>
  );
}
