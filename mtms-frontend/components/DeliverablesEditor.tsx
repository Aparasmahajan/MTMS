'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint, SectionHeading, StatusMarker } from '@/components/primitives';
import { send } from '@/lib/client/api';
import { optimisticAdvance } from '@/lib/client/optimistic';
import { NOT_REQUIRED, statusEntry } from '@/lib/shared/vocabulary';
import {
  cellPresentation,
  formatStamp,
  type CellView,
  type ColumnView,
  type Snapshot,
  type SubModuleView,
} from '@/lib/shared/views';

/**
 * Every deliverable of one sub-module, editable in place.
 *
 * A sub-module without sub-activities has its own row: pick the status directly. One with
 * sub-activities shows the roll-up, and each row opens to the sub-activities' own values, which
 * are the ones that are stored and can be changed — the roll-up follows them.
 */
export function DeliverablesEditor({ subModule }: { subModule: SubModuleView }) {
  const { snapshot, apply, can, reasonFor, setNotice, words } = useTracker();
  const canUpdate = can('deliverable.update') && !subModule.closed;
  const [openKeys, setOpenKeys] = useState<Set<string>>(new Set());
  const columns = snapshot.config.columns.filter((column) => column.active);
  const hasSubs = subModule.sub_activities.length > 0;
  const allOpen = hasSubs && columns.every((column) => openKeys.has(column.key));

  const blockedReason = subModule.closed
    ? `This ${words.subModule.lower} is signed off. Reopen it before changing deliverables.`
    : reasonFor('deliverable.update');

  function set(column: ColumnView, subActivityId: string | null, status: string | null) {
    if (!canUpdate) {
      setNotice(blockedReason);
      return;
    }
    void apply(
      (current) =>
        optimisticAdvance(
          current,
          subModule.id,
          subActivityId,
          column.key,
          current.me.display_name,
          status ?? undefined,
        ),
      () =>
        send<Snapshot>('/api/v1/cells', 'PATCH', {
          sub_module_id: subModule.id,
          sub_activity_id: subActivityId,
          column_key: column.key,
          ...(status === null ? {} : { status }),
        }),
    );
  }

  function toggle(key: string) {
    setOpenKeys((current) => {
      const next = new Set(current);
      if (next.has(key)) next.delete(key);
      else next.add(key);
      return next;
    });
  }

  return (
    <>
      <SectionHeading first>Deliverables</SectionHeading>
      {hasSubs ? (
        <div
          style={{
            display: 'flex',
            justifyContent: 'space-between',
            alignItems: 'center',
            marginBottom: 'var(--space-2)',
            fontSize: 12,
            color: 'var(--color-neutral-600)',
          }}
        >
          <span>
            Each row is rolled up from {subModule.sub_activities.length} sub-activities. Open a row to change
            them.
          </span>
          <button
            type="button"
            className="btn btn-secondary"
            style={{ padding: '2px 10px', fontSize: 12 }}
            onClick={() => setOpenKeys(allOpen ? new Set() : new Set(columns.map((column) => column.key)))}
          >
            {allOpen ? 'Collapse all' : 'Expand all'}
          </button>
        </div>
      ) : null}
      <Blueprint padded={false}>
        <div className="scroll-subtle" style={{ maxHeight: 640, overflowY: 'auto' }}>
          {columns.map((column) => {
            const cell = subModule.cells.find((candidate) => candidate.column_key === column.key);
            if (!cell) return null;
            const view = cellPresentation(cell, column);
            const expanded = openKeys.has(column.key);
            return (
              <div key={column.key} style={{ borderBottom: '1px solid var(--color-divider)' }}>
                <div
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    gap: 'var(--space-3)',
                    padding: 'var(--space-2) var(--space-4)',
                  }}
                >
                  <StatusMarker
                    cell={cell}
                    column={column}
                    size={22}
                    onClick={() => (cell.rolled_up ? toggle(column.key) : set(column, null, null))}
                  />
                  <div style={{ flex: 1, minWidth: 0 }}>
                    <div style={{ fontSize: 13 }}>{column.full}</div>
                    <div
                      style={{
                        fontSize: 11,
                        color: 'var(--color-neutral-600)',
                      }}
                    >
                      {cell.rolled_up
                        ? `rolled up from ${cell.sub_activity_count} ${cell.sub_activity_count === 1 ? words.subActivity.lower : words.subActivity.lowerMany}`
                        : view.stamp}
                      {column.counts ? '' : ' · does not count toward prod'}
                      {column.environment ? ` · ${column.environment}` : ''}
                    </div>
                  </div>
                  {cell.rolled_up ? (
                    <button
                      type="button"
                      onClick={() => toggle(column.key)}
                      aria-expanded={expanded}
                      style={{
                        border: 0,
                        background: 'transparent',
                        cursor: 'pointer',
                        fontSize: 12,
                        color: 'var(--color-neutral-700)',
                        flex: 'none',
                      }}
                    >
                      {view.status_label} {expanded ? '▾' : '▸'}
                    </button>
                  ) : (
                    <StatusSelect
                      cell={cell}
                      column={column}
                      disabled={!canUpdate}
                      title={canUpdate ? `Set ${column.full}` : blockedReason}
                      onChange={(status) => set(column, null, status)}
                    />
                  )}
                </div>
                {cell.rolled_up && expanded ? (
                  <div
                    style={{
                      padding: '0 var(--space-4) var(--space-2) calc(22px + var(--space-3) + var(--space-4))',
                    }}
                  >
                    {subModule.sub_activities.map((subActivity) => {
                      const subCell = subActivity.cells.find(
                        (candidate) => candidate.column_key === column.key,
                      );
                      if (!subCell) return null;
                      return (
                        <div
                          key={subActivity.id}
                          style={{
                            display: 'flex',
                            alignItems: 'center',
                            gap: 'var(--space-3)',
                            padding: '3px 0',
                            fontSize: 12,
                          }}
                        >
                          <StatusMarker
                            cell={subCell}
                            column={column}
                            size={16}
                            onClick={() => set(column, subActivity.id, null)}
                          />
                          <span
                            style={{
                              flex: 1,
                              minWidth: 0,
                              wordBreak: 'break-word',
                            }}
                          >
                            {subActivity.name}
                            {subCell.changed_by ? (
                              <span style={{ color: 'var(--color-neutral-600)' }}>
                                {' '}
                                · {subCell.changed_by}
                                {subCell.changed_at ? `, ${formatStamp(subCell.changed_at)}` : ''}
                              </span>
                            ) : null}
                          </span>
                          <StatusSelect
                            cell={subCell}
                            column={column}
                            disabled={!canUpdate}
                            title={canUpdate ? `Set ${column.full} on ${subActivity.name}` : blockedReason}
                            onChange={(status) => set(column, subActivity.id, status)}
                          />
                        </div>
                      );
                    })}
                  </div>
                ) : null}
              </div>
            );
          })}
        </div>
      </Blueprint>
    </>
  );
}

function StatusSelect({
  cell,
  column,
  disabled,
  title,
  onChange,
}: {
  cell: CellView;
  column: ColumnView;
  disabled: boolean;
  title: string;
  onChange: (status: string) => void;
}) {
  // Every column also takes "Not required", for a deliverable that does not apply here.
  const choices = column.allowed.includes(NOT_REQUIRED) ? column.allowed : [...column.allowed, NOT_REQUIRED];
  const options = choices.includes(cell.status) ? choices : [cell.status, ...choices];
  return (
    <select
      className="input"
      style={{ width: 150, padding: '2px 6px', fontSize: 12, flex: 'none' }}
      value={cell.status}
      disabled={disabled}
      title={title}
      aria-label={title}
      onChange={(event) => onChange(event.target.value)}
    >
      {options.map((status) => (
        <option key={status || 'blank'} value={status} disabled={!choices.includes(status)}>
          {statusEntry(status).label}
        </option>
      ))}
    </select>
  );
}
