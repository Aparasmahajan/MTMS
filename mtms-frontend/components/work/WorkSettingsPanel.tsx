'use client';

import { useEffect, useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint } from '@/components/primitives';
import { send } from '@/lib/client/api';
import { useBusy } from '@/lib/client/useBusy';
import { DAY_NAMES, workOf } from '@/lib/shared/schedule';
import type { Snapshot, WorkSettingsView } from '@/lib/shared/views';
import { LeavePanel } from './LeavePanel';

/**
 * Configure → Work log & leave: the project's rules, its leave types, and everybody's leave.
 * Changed by whoever can assign people.
 */
export function WorkSettingsPanel() {
  const { snapshot, apply, can, reasonFor } = useTracker();
  const saved = workOf(snapshot).settings;
  const canManage = can('assignment.manage');
  const [busy, run] = useBusy();
  const [draft, setDraft] = useState<WorkSettingsView>(saved);
  const [types, setTypes] = useState(saved.leave_types.join(', '));

  // Follow the server when somebody else saves, unless the reader is mid-edit.
  const savedKey = JSON.stringify(saved);
  useEffect(() => {
    setDraft(saved);
    setTypes(saved.leave_types.join(', '));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [savedKey]);

  const dirty =
    JSON.stringify({ ...draft, leave_types: splitTypes(types) }) !== JSON.stringify(saved);

  function toggleDay(day: number) {
    setDraft((current) => ({
      ...current,
      working_days: current.working_days.includes(day)
        ? current.working_days.filter((d) => d !== day)
        : [...current.working_days, day].sort(),
    }));
  }

  async function save() {
    await run(() =>
      apply(null, () =>
        send<Snapshot>('/api/v1/work-settings', 'PATCH', {
          hours_required: draft.hours_required,
          max_hours_per_day: Number(draft.max_hours_per_day),
          edit_window_days: Number(draft.edit_window_days),
          quiet_after_days: Number(draft.quiet_after_days),
          working_days: draft.working_days,
          self_leave: draft.self_leave,
          leave_types: splitTypes(types),
        }),
      ),
    );
  }

  return (
    <Blueprint padded={false}>
      <div style={{ padding: 'var(--space-4)' }}>
        <div
          style={{
            display: 'flex',
            alignItems: 'baseline',
            justifyContent: 'space-between',
            gap: 'var(--space-3)',
            marginBottom: 'var(--space-4)',
            flexWrap: 'wrap',
          }}
        >
          <h4 className="section-heading" style={{ margin: 0 }}>
            Work log &amp; leave
          </h4>
          <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
            {canManage ? 'rules for daily entries and time off' : reasonFor('assignment.manage')}
          </span>
        </div>

        <fieldset disabled={!canManage} style={{ border: 0, padding: 0, margin: 0, display: 'grid', gap: 'var(--space-3)', fontSize: 13 }}>
          <label style={row}>
            <input
              type="checkbox"
              checked={draft.hours_required}
              onChange={(event) => setDraft({ ...draft, hours_required: event.target.checked })}
            />
            Hours are required on every entry
          </label>
          <label style={row}>
            At most
            <input
              type="number"
              className="input"
              min={0.5}
              max={24}
              step={0.5}
              value={draft.max_hours_per_day}
              onChange={(event) => setDraft({ ...draft, max_hours_per_day: Number(event.target.value) })}
              style={{ width: 80 }}
            />
            hours per person per day
          </label>
          <label style={row}>
            Entries can be changed for
            <input
              type="number"
              className="input"
              min={0}
              max={90}
              value={draft.edit_window_days}
              onChange={(event) => setDraft({ ...draft, edit_window_days: Number(event.target.value) })}
              style={{ width: 70 }}
            />
            days, then they are locked
          </label>
          <label style={row}>
            Flag active work as quiet after
            <input
              type="number"
              className="input"
              min={1}
              max={30}
              value={draft.quiet_after_days}
              onChange={(event) => setDraft({ ...draft, quiet_after_days: Number(event.target.value) })}
              style={{ width: 70 }}
            />
            working days with nothing logged
          </label>
          <div style={row}>
            Working days
            {DAY_NAMES.map((name, index) => {
              const day = index + 1;
              const on = draft.working_days.includes(day);
              return (
                <button
                  key={name}
                  type="button"
                  onClick={() => toggleDay(day)}
                  aria-pressed={on}
                  style={{
                    padding: '2px 8px',
                    fontSize: 12,
                    border: '1px solid var(--color-neutral-400)',
                    background: on ? 'var(--color-accent-100)' : 'transparent',
                    cursor: canManage ? 'pointer' : 'default',
                  }}
                >
                  {name}
                </button>
              );
            })}
          </div>
          <label style={row}>
            <input
              type="checkbox"
              checked={draft.self_leave}
              onChange={(event) => setDraft({ ...draft, self_leave: event.target.checked })}
            />
            Members may record their own leave
          </label>
          <label style={row}>
            Leave types
            <input
              className="input"
              value={types}
              onChange={(event) => setTypes(event.target.value)}
              placeholder="Leave, Sick, Holiday, Comp-off"
              style={{ flex: '1 1 260px' }}
            />
          </label>
          <div>
            <button
              type="button"
              className="btn btn-primary"
              disabled={!dirty || busy || draft.working_days.length === 0}
              onClick={() => void save()}
            >
              Save rules
            </button>
          </div>
        </fieldset>
      </div>

      <div style={{ borderTop: '1px solid var(--color-divider)' }}>
        <div className="kicker" style={{ padding: 'var(--space-3) var(--space-4) 0', fontSize: 11 }}>
          Leave &amp; holidays
        </div>
        <LeavePanel mode="all" />
      </div>
    </Blueprint>
  );
}

function splitTypes(value: string): string[] {
  return Array.from(new Set(value.split(',').map((part) => part.trim()).filter(Boolean)));
}

const row = {
  display: 'flex',
  alignItems: 'center',
  gap: 'var(--space-2)',
  flexWrap: 'wrap',
} as const;
