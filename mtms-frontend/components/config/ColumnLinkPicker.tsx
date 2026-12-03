'use client';

import { useState } from 'react';
import { columnDisplayLabel, groupColumns, type ColumnView } from '@/lib/shared/views';

/**
 * Which deliverable columns a process stage follows, and which of those it needs.
 *
 * Ticking a whole deliverable takes every environment of it; one environment can be picked on its
 * own. Each ticked column is required (the stage is done only once it is done or marked not
 * required on the sub-module) or not required (it moves the stage to in progress, but the stage
 * can be done without it — a lab load on a stage that is only done in prod, say). Nothing ticked
 * means the stage is marked by hand.
 */
export function ColumnLinkPicker({
  columns,
  value,
  optional,
  onSave,
  onCancel,
}: {
  columns: ColumnView[];
  value: string[];
  optional: string[];
  onSave: (keys: string[], optional: string[]) => void;
  onCancel: () => void;
}) {
  const [picked, setPicked] = useState<Set<string>>(new Set(value));
  const [notNeeded, setNotNeeded] = useState<Set<string>>(new Set(optional));
  const groups = groupColumns(columns);

  function toggle(keys: string[], on: boolean) {
    const next = new Set(picked);
    keys.forEach((key) => (on ? next.add(key) : next.delete(key)));
    setPicked(next);
  }

  function flipRequired(key: string) {
    const next = new Set(notNeeded);
    if (next.has(key)) next.delete(key);
    else next.add(key);
    setNotNeeded(next);
  }

  const requiredSwitch = (column: ColumnView) =>
    picked.has(column.key) ? (
      <button
        type="button"
        onClick={() => flipRequired(column.key)}
        aria-pressed={!notNeeded.has(column.key)}
        aria-label={`${columnDisplayLabel(column)}: ${notNeeded.has(column.key) ? 'not required' : 'required'}`}
        title="Required: the stage is done only once this is done. Not required: it only moves the stage to in progress."
        className={notNeeded.has(column.key) ? 'tag tag-neutral' : 'tag tag-accent'}
        style={{ fontSize: 10, border: 0, cursor: 'pointer' }}
      >
        {notNeeded.has(column.key) ? 'not required' : 'required'}
      </button>
    ) : null;

  const keys = columns.map((column) => column.key).filter((key) => picked.has(key));
  const optionalKeys = keys.filter((key) => notNeeded.has(key));

  return (
    <div
      style={{
        border: '1px solid var(--color-divider)',
        background: 'var(--color-surface)',
        padding: 'var(--space-3)',
        display: 'grid',
        gap: 'var(--space-2)',
        fontSize: 12,
      }}
    >
      <div style={{ color: 'var(--color-neutral-700)' }}>
        The stage is in progress once any ticked cell moves, and done when every required one is done (or
        marked not required on that sub-module). Click “required” to make a column not required.
      </div>
      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 'var(--space-3) var(--space-4)' }}>
        {groups.map((group) => {
          const groupKeys = group.members.map((column) => column.key);
          const all = groupKeys.every((key) => picked.has(key));
          const some = groupKeys.some((key) => picked.has(key));
          const single = group.members.length === 1 ? group.members[0] : undefined;
          return (
            <div key={group.key} style={{ display: 'grid', gap: 2, alignContent: 'start' }}>
              <div style={{ display: 'flex', gap: 6, alignItems: 'center' }}>
                <label style={{ display: 'flex', gap: 6, alignItems: 'center', fontWeight: 600 }}>
                  <input
                    type="checkbox"
                    checked={all}
                    ref={(input) => {
                      if (input) input.indeterminate = some && !all;
                    }}
                    onChange={(event) => toggle(groupKeys, event.target.checked)}
                  />
                  {group.label}
                </label>
                {single ? requiredSwitch(single) : null}
              </div>
              {single
                ? null
                : group.members.map((column) => (
                    <div
                      key={column.key}
                      style={{ display: 'flex', gap: 6, alignItems: 'center', paddingLeft: 18 }}
                    >
                      <label style={{ display: 'flex', gap: 6, alignItems: 'center' }} title={column.full}>
                        <input
                          type="checkbox"
                          checked={picked.has(column.key)}
                          onChange={(event) => toggle([column.key], event.target.checked)}
                          aria-label={columnDisplayLabel(column)}
                        />
                        {column.label}
                      </label>
                      {requiredSwitch(column)}
                    </div>
                  ))}
            </div>
          );
        })}
      </div>
      {keys.length && optionalKeys.length === keys.length ? (
        <div style={{ color: 'var(--color-warning)' }}>
          Every ticked column is not required, so all of them will count — a stage needs something to be done.
        </div>
      ) : null}
      <div style={{ display: 'flex', gap: 'var(--space-2)' }}>
        <button type="button" className="btn btn-primary" onClick={() => onSave(keys, optionalKeys)}>
          {keys.length ? 'Follow these' : 'Mark by hand'}
        </button>
        <button type="button" className="btn btn-secondary" onClick={onCancel}>
          Cancel
        </button>
      </div>
    </div>
  );
}
