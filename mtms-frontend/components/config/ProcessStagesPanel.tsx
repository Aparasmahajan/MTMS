'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint } from '@/components/primitives';
import { send } from '@/lib/client/api';
import { columnDisplayLabel, type ProcessStageView, type Snapshot } from '@/lib/shared/views';
import { ColumnLinkPicker } from './ColumnLinkPicker';

const quiet = (enabled: boolean) =>
  ({
    fontSize: 12,
    color: 'var(--color-neutral-600)',
    border: 0,
    background: 'transparent',
    cursor: enabled ? 'pointer' : 'not-allowed',
    padding: 0,
  }) as const;

/**
 * Configure → Process stages: the milestones every sub-module of this project goes through
 * ("Requirement done by SME", "CIQ generation done", …). Stored per project; only somebody with
 * project.config changes them. Each can name the team that marks it, or follow deliverable
 * columns — then nobody marks it: it moves as the matrix is filled in, and so does the Pipeline.
 */
export function ProcessStagesPanel() {
  const { snapshot, apply, can, reasonFor, words } = useTracker();
  const canConfig = can('project.config');
  const stages = snapshot.config.process_stages ?? [];
  const active = stages.filter((stage) => !stage.archived);
  const archived = stages.filter((stage) => stage.archived);
  const teams = snapshot.roles.filter((role) => !role.hidden);

  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [roleId, setRoleId] = useState('');
  const [editing, setEditing] = useState<{ id: string; name: string; description: string } | null>(null);
  const [linking, setLinking] = useState<string | null>(null);
  const columns = snapshot.config.columns;
  const followed = (stage: ProcessStageView) =>
    columns
      .filter((column) => column.active && (stage.column_keys ?? []).includes(column.key))
      .map(
        (column) =>
          columnDisplayLabel(column) +
          ((stage.optional_column_keys ?? []).includes(column.key) ? ' (not required)' : ''),
      );

  function patch(stage: ProcessStageView, body: Record<string, unknown>) {
    return apply(null, () => send<Snapshot>(`/api/v1/process/stages/${stage.id}`, 'PATCH', body));
  }

  function move(index: number, by: number) {
    const order = active.map((stage) => stage.id);
    const target = index + by;
    if (target < 0 || target >= order.length) return;
    [order[index], order[target]] = [order[target] as string, order[index] as string];
    void apply(null, () => send<Snapshot>('/api/v1/process/stages/order', 'POST', { stage_ids: order }));
  }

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
          Process stages
        </h4>
        <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          on every {words.subModule.lower}, with planned and done dates
        </span>
      </div>

      {active.length === 0 ? (
        <div style={{ fontSize: 13, color: 'var(--color-neutral-600)', marginBottom: 'var(--space-3)' }}>
          No stages yet. Add the milestones your team tracks — every {words.subModule.lower} gets them, and
          whoever assigns work can plan a date for each.
        </div>
      ) : null}

      {active.map((stage, index) => {
        const isEditing = editing?.id === stage.id;
        return (
          <div
            key={stage.id}
            style={{
              display: 'grid',
              gridTemplateColumns: '28px minmax(0, 1fr) 170px auto',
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
                  void patch(stage, { name: editing.name, description: editing.description }).then(
                    (saved) => {
                      if (saved) setEditing(null);
                    },
                  );
                }}
                style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap' }}
              >
                <input
                  className="input"
                  autoFocus
                  style={{ flex: 1, minWidth: 160 }}
                  value={editing.name}
                  maxLength={80}
                  onChange={(event) => setEditing({ ...editing, name: event.target.value })}
                  onKeyDown={(event) => {
                    if (event.key === 'Escape') setEditing(null);
                  }}
                  aria-label="Stage name"
                />
                <input
                  className="input"
                  style={{ flex: 2, minWidth: 160 }}
                  value={editing.description}
                  maxLength={300}
                  placeholder="What done means (optional)"
                  onChange={(event) => setEditing({ ...editing, description: event.target.value })}
                  aria-label="Stage description"
                />
                <button type="submit" className="btn btn-secondary">
                  Save
                </button>
              </form>
            ) : (
              <div style={{ minWidth: 0 }}>
                <div style={{ fontSize: 13 }}>{stage.name}</div>
                {stage.description ? (
                  <div style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>{stage.description}</div>
                ) : null}
                <div style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
                  {followed(stage).length ? (
                    <>
                      <span className="tag tag-neutral" style={{ fontSize: 10, marginRight: 4 }}>
                        auto
                      </span>
                      follows {followed(stage).join(', ')}
                    </>
                  ) : (
                    'marked by hand'
                  )}{' '}
                  <button
                    type="button"
                    disabled={!canConfig}
                    title={canConfig ? 'Choose deliverable columns this stage follows' : reasonFor('project.config')}
                    onClick={() => setLinking(linking === stage.id ? null : stage.id)}
                    style={{ ...quiet(canConfig), fontSize: 11, textDecoration: 'underline' }}
                  >
                    {followed(stage).length ? 'change' : 'follow deliverables'}
                  </button>
                </div>
              </div>
            )}
            <select
              className="input"
              style={{ padding: '2px 6px', fontSize: 12 }}
              value={stage.role_id ?? ''}
              disabled={!canConfig}
              title={canConfig ? 'The team that marks this stage' : reasonFor('project.config')}
              aria-label={`Team that marks ${stage.name}`}
              onChange={(event) => void patch(stage, { role_id: event.target.value || null })}
            >
              <option value="">Anybody on it</option>
              {teams.map((team) => (
                <option key={team.id} value={team.id}>
                  {team.name}
                </option>
              ))}
            </select>
            <div style={{ display: 'flex', gap: 'var(--space-2)' }}>
              <button
                type="button"
                disabled={!canConfig || index === 0}
                onClick={() => move(index, -1)}
                style={quiet(canConfig && index > 0)}
                aria-label={`Move ${stage.name} up`}
              >
                ↑
              </button>
              <button
                type="button"
                disabled={!canConfig || index === active.length - 1}
                onClick={() => move(index, 1)}
                style={quiet(canConfig && index < active.length - 1)}
                aria-label={`Move ${stage.name} down`}
              >
                ↓
              </button>
              <button
                type="button"
                disabled={!canConfig}
                title={canConfig ? undefined : reasonFor('project.config')}
                onClick={() =>
                  setEditing({ id: stage.id, name: stage.name, description: stage.description ?? '' })
                }
                style={quiet(canConfig)}
              >
                edit
              </button>
              <button
                type="button"
                disabled={!canConfig}
                title={
                  canConfig
                    ? `Hide it from every ${words.subModule.lower}. What was recorded is kept, and it can be restored.`
                    : reasonFor('project.config')
                }
                onClick={() => {
                  if (
                    !window.confirm(
                      `Archive “${stage.name}”?\n\nIt disappears from every ${words.subModule.lower}; what was recorded on it is kept and comes back if you restore it.`,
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
            {linking === stage.id ? (
              <div style={{ gridColumn: '2 / -1' }}>
                <ColumnLinkPicker
                  columns={columns}
                  value={stage.column_keys ?? []}
                  optional={stage.optional_column_keys ?? []}
                  onCancel={() => setLinking(null)}
                  onSave={(keys, optional) =>
                    void patch(stage, { column_keys: keys, optional_column_keys: optional }).then((saved) => {
                      if (saved) setLinking(null);
                    })
                  }
                />
              </div>
            ) : null}
          </div>
        );
      })}

      <form
        onSubmit={(event) => {
          event.preventDefault();
          if (!name.trim()) return;
          void apply(null, () =>
            send<Snapshot>('/api/v1/process/stages', 'POST', {
              name: name.trim(),
              description: description.trim(),
              role_id: roleId || null,
            }),
          ).then((saved) => {
            if (saved) {
              setName('');
              setDescription('');
            }
          });
        }}
        style={{ display: 'flex', gap: 'var(--space-2)', paddingTop: 'var(--space-3)', flexWrap: 'wrap' }}
      >
        <input
          className="input"
          style={{ flex: 1, minWidth: 180 }}
          value={name}
          maxLength={80}
          placeholder="New stage, e.g. Validation YAML"
          aria-label="New stage name"
          onChange={(event) => setName(event.target.value)}
        />
        <input
          className="input"
          style={{ flex: 1, minWidth: 160 }}
          value={description}
          maxLength={300}
          placeholder="What done means (optional)"
          aria-label="New stage description"
          onChange={(event) => setDescription(event.target.value)}
        />
        <select
          className="input"
          style={{ width: 170 }}
          value={roleId}
          aria-label="Team that marks the new stage"
          onChange={(event) => setRoleId(event.target.value)}
        >
          <option value="">Anybody on it</option>
          {teams.map((team) => (
            <option key={team.id} value={team.id}>
              {team.name}
            </option>
          ))}
        </select>
        <button
          type="submit"
          className="btn btn-primary"
          disabled={!canConfig}
          title={canConfig ? undefined : reasonFor('project.config')}
        >
          Add stage
        </button>
      </form>

      {archived.length ? (
        <div style={{ marginTop: 'var(--space-4)', fontSize: 12, color: 'var(--color-neutral-600)' }}>
          Archived:{' '}
          {archived.map((stage, index) => (
            <span key={stage.id}>
              {index ? ', ' : ''}
              {stage.name}{' '}
              <button
                type="button"
                disabled={!canConfig}
                onClick={() => void patch(stage, { archived: false })}
                style={{ ...quiet(canConfig), textDecoration: 'underline' }}
              >
                restore
              </button>
            </span>
          ))}
        </div>
      ) : null}
    </Blueprint>
  );
}
