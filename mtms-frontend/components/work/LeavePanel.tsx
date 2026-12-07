'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { EmptyRow } from '@/components/primitives';
import { send } from '@/lib/client/api';
import { useBusy } from '@/lib/client/useBusy';
import { today, workOf } from '@/lib/shared/schedule';
import type { LeaveView, Snapshot } from '@/lib/shared/views';
import { personLabel } from '@/lib/shared/views';

const HOLIDAY = '__holiday__';

/**
 * Leave and holidays.
 *
 * `mine`: the reader's own leave and the project's holidays, with a form for their own leave if
 * the project lets members record it. `all`: everybody's, for whoever assigns work, with a form
 * that can record leave for anybody or a holiday for the whole project.
 *
 * Only current and upcoming entries are listed; past leave still counts in the schedule maths.
 */
export function LeavePanel({ mode }: { mode: 'mine' | 'all' }) {
  const { snapshot, apply, can } = useTracker();
  const { settings, leave } = workOf(snapshot);
  const canManage = can('assignment.manage');
  const me = snapshot.me.user_id;
  const [busy, run] = useBusy();

  const [who, setWho] = useState(mode === 'all' ? '' : me);
  const [type, setType] = useState(settings.leave_types[0] ?? '');
  const [start, setStart] = useState(today());
  const [end, setEnd] = useState(today());
  const [halfDay, setHalfDay] = useState(false);
  const [note, setNote] = useState('');

  const canRecord = mode === 'all' ? canManage : canManage || settings.self_leave;
  const people = snapshot.users.filter((user) => user.status !== 'removed');

  const shown = leave
    .filter((entry) => entry.end_date >= today())
    .filter((entry) => mode === 'all' || entry.mine || !entry.user_id)
    .sort((a, b) => a.start_date.localeCompare(b.start_date));

  function canRemove(entry: LeaveView) {
    return canManage || (entry.mine && settings.self_leave);
  }

  async function record() {
    const holiday = who === HOLIDAY;
    const result = await run(() =>
      apply(null, () =>
        send<Snapshot>('/api/v1/leave', 'POST', {
          user_id: holiday ? null : who || me,
          holiday,
          start_date: start,
          end_date: halfDay ? start : end,
          leave_type: type,
          half_day: halfDay,
          note: note.trim(),
        }),
      ),
    );
    if (result) setNote('');
  }

  return (
    <div>
      {shown.length === 0 ? (
        <EmptyRow>{mode === 'all' ? 'Nobody has leave coming up.' : 'No leave or holidays coming up.'}</EmptyRow>
      ) : (
        shown.map((entry) => (
          <div
            key={entry.id}
            style={{
              display: 'grid',
              gridTemplateColumns: '160px minmax(0, 1fr) auto',
              gap: 'var(--space-3)',
              alignItems: 'center',
              padding: 'var(--space-2) var(--space-4)',
              borderBottom: '1px solid var(--color-divider)',
              fontSize: 13,
            }}
          >
            <strong style={{ fontWeight: entry.user_id ? 500 : 700 }}>
              {entry.user_id ? entry.display_name : 'Holiday · everyone'}
            </strong>
            <span style={{ color: 'var(--color-neutral-700)' }}>
              {entry.type} · {entry.start_date === entry.end_date ? entry.start_date : `${entry.start_date} → ${entry.end_date}`}
              {entry.half_day ? ' (half day)' : ''}
              {entry.note ? <span style={{ color: 'var(--color-neutral-600)' }}> · {entry.note}</span> : null}
            </span>
            {canRemove(entry) ? (
              <button
                type="button"
                onClick={() => {
                  if (!window.confirm('Remove this leave entry?')) return;
                  void apply(null, () => send<Snapshot>(`/api/v1/leave/${entry.id}`, 'DELETE'));
                }}
                style={{ border: 0, background: 'transparent', cursor: 'pointer', color: 'var(--color-neutral-600)' }}
                aria-label="Remove leave"
              >
                ×
              </button>
            ) : (
              <span />
            )}
          </div>
        ))
      )}

      {canRecord ? (
        <form
          onSubmit={(event) => {
            event.preventDefault();
            void record();
          }}
          style={{
            display: 'flex',
            gap: 'var(--space-2)',
            padding: 'var(--space-3) var(--space-4)',
            flexWrap: 'wrap',
            alignItems: 'center',
          }}
        >
          {mode === 'all' ? (
            <select className="input" value={who} onChange={(event) => setWho(event.target.value)} aria-label="Who" style={{ width: 180 }}>
              <option value="">Choose somebody…</option>
              <option value={HOLIDAY}>Holiday — everyone</option>
              {people.map((person) => (
                <option key={person.id} value={person.id}>
                  {personLabel(person.display_name, person.email)}
                </option>
              ))}
            </select>
          ) : null}
          <select className="input" value={type} onChange={(event) => setType(event.target.value)} aria-label="Type" style={{ width: 130 }}>
            {settings.leave_types.map((option) => (
              <option key={option} value={option}>
                {option}
              </option>
            ))}
          </select>
          <input type="date" className="input" value={start} onChange={(event) => { setStart(event.target.value); if (event.target.value > end) setEnd(event.target.value); }} aria-label="From" style={{ width: 150 }} />
          {halfDay ? null : (
            <input type="date" className="input" value={end} min={start} onChange={(event) => setEnd(event.target.value)} aria-label="To" style={{ width: 150 }} />
          )}
          <label style={{ display: 'inline-flex', gap: 4, alignItems: 'center', fontSize: 12 }}>
            <input type="checkbox" checked={halfDay} onChange={(event) => setHalfDay(event.target.checked)} />
            half day
          </label>
          <input className="input" placeholder="Note (optional)" value={note} maxLength={300} onChange={(event) => setNote(event.target.value)} style={{ flex: '1 1 160px' }} />
          <button type="submit" className="btn btn-secondary" disabled={busy || (mode === 'all' && !who)}>
            {mode === 'all' ? 'Add' : 'Add leave'}
          </button>
        </form>
      ) : (
        <div style={{ padding: 'var(--space-3) var(--space-4)', fontSize: 12, color: 'var(--color-neutral-600)' }}>
          In this project leave is recorded by whoever assigns the work.
        </div>
      )}
    </div>
  );
}
