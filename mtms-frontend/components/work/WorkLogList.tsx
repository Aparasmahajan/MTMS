'use client';

import Link from 'next/link';
import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { EmptyRow } from '@/components/primitives';
import { send } from '@/lib/client/api';
import { addDays, hoursLabel, today, workOf } from '@/lib/shared/schedule';
import type { Snapshot, WorkLogView } from '@/lib/shared/views';
import { LogWorkForm } from './LogWorkForm';
import type { LoggableSubModule } from './loggable';

/**
 * Work log entries grouped by day, newest first, with each day's total hours.
 *
 * The author can change or remove an entry while it is inside the project's edit window;
 * somebody who assigns work can remove any (a duplicate, the wrong sub-module) but never rewrite
 * one.
 */
export function WorkLogList({
  logs,
  options,
  showNames = false,
  showLabels = true,
  empty = 'Nothing logged yet.',
}: {
  logs: WorkLogView[];
  options: LoggableSubModule[];
  showNames?: boolean;
  showLabels?: boolean;
  empty?: string;
}) {
  const { snapshot, apply, can } = useTracker();
  const { settings } = workOf(snapshot);
  const canManage = can('assignment.manage');
  const [editing, setEditing] = useState('');
  const earliest = addDays(today(), -settings.edit_window_days);

  if (logs.length === 0) return <EmptyRow>{empty}</EmptyRow>;

  const days = Array.from(new Set(logs.map((log) => log.work_date))).sort().reverse();

  return (
    <div>
      {days.map((day) => {
        const entries = logs.filter((log) => log.work_date === day);
        const total = entries.reduce((sum, log) => sum + (log.hours ?? 0), 0);
        return (
          <div key={day} style={{ borderBottom: '1px solid var(--color-divider)' }}>
            <div
              style={{
                display: 'flex',
                justifyContent: 'space-between',
                padding: 'var(--space-2) var(--space-4)',
                background: 'var(--color-neutral-100, transparent)',
                fontSize: 12,
                color: 'var(--color-neutral-700)',
              }}
            >
              <span className="kicker" style={{ fontSize: 11 }}>
                {day === today() ? `Today · ${day}` : day}
              </span>
              <span>{total > 0 ? `${Math.round(total * 100) / 100}h logged` : ''}</span>
            </div>
            {entries.map((log) =>
              editing === log.id ? (
                <div key={log.id} style={{ padding: 'var(--space-3) var(--space-4)' }}>
                  <LogWorkForm options={options} editing={log} onDone={() => setEditing('')} compact />
                </div>
              ) : (
                <div
                  key={log.id}
                  style={{
                    display: 'grid',
                    gridTemplateColumns: 'minmax(0, 1fr) auto',
                    gap: 'var(--space-3)',
                    padding: 'var(--space-2) var(--space-4)',
                    fontSize: 13,
                  }}
                >
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontSize: 11, color: 'var(--color-neutral-600)', display: 'flex', gap: 8, flexWrap: 'wrap' }}>
                      {showNames ? <strong style={{ color: 'var(--color-text)' }}>{log.display_name}</strong> : null}
                      {showLabels ? (
                        <Link href={`/sub-modules/${log.sub_module_id}`} style={{ color: 'inherit' }}>
                          {log.label}
                        </Link>
                      ) : null}
                      {log.step_name ? <span>step: {log.step_name}</span> : null}
                      {log.hours != null ? <span>{hoursLabel(log.hours)}</span> : null}
                    </div>
                    <div style={{ whiteSpace: 'pre-wrap', wordBreak: 'break-word' }}>{log.summary}</div>
                    {log.blocker ? (
                      <div style={{ color: 'var(--color-danger)', fontSize: 12, marginTop: 2 }}>
                        Blocked: {log.blocker}
                      </div>
                    ) : null}
                  </div>
                  <div style={{ display: 'flex', gap: 8, alignItems: 'flex-start', fontSize: 11 }}>
                    {log.mine && log.work_date >= earliest ? (
                      <button type="button" onClick={() => setEditing(log.id)} style={linkButton}>
                        edit
                      </button>
                    ) : null}
                    {(log.mine && log.work_date >= earliest) || canManage ? (
                      <button
                        type="button"
                        style={linkButton}
                        onClick={() => {
                          if (!window.confirm('Remove this entry?')) return;
                          void apply(null, () => send<Snapshot>(`/api/v1/work-logs/${log.id}`, 'DELETE'));
                        }}
                      >
                        remove
                      </button>
                    ) : null}
                  </div>
                </div>
              ),
            )}
          </div>
        );
      })}
    </div>
  );
}

const linkButton = {
  border: 0,
  background: 'transparent',
  padding: 0,
  cursor: 'pointer',
  color: 'var(--color-accent-700)',
  font: 'inherit',
} as const;
