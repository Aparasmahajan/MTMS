'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { send } from '@/lib/client/api';
import { useBusy } from '@/lib/client/useBusy';
import { addDays, parseHours, today, workOf } from '@/lib/shared/schedule';
import type { Snapshot, WorkLogView } from '@/lib/shared/views';
import type { LoggableSubModule } from './loggable';

/**
 * One day's work: what was done, on what, optionally how long and what is in the way.
 *
 * Used to add an entry (My work, a sub-module page) and to change one (`editing`). Hours are
 * optional unless the project requires them; the date can go back as far as the project's edit
 * window and never forward.
 */
export function LogWorkForm({
  options,
  defaultSubModuleId,
  editing,
  onDone,
  compact = false,
}: {
  options: LoggableSubModule[];
  defaultSubModuleId?: string;
  editing?: WorkLogView;
  onDone?: () => void;
  compact?: boolean;
}) {
  const { snapshot, apply } = useTracker();
  const { settings } = workOf(snapshot);
  const [busy, run] = useBusy();

  const [subModuleId, setSubModuleId] = useState(
    editing?.sub_module_id ?? defaultSubModuleId ?? options[0]?.id ?? '',
  );
  const [subActivityId, setSubActivityId] = useState(editing?.sub_activity_id ?? '');
  const [stepEntryId, setStepEntryId] = useState(editing?.step_entry_id ?? '');
  const [date, setDate] = useState(editing?.work_date ?? today());
  const [hours, setHours] = useState(editing?.hours != null ? String(editing.hours) : '');
  const [summary, setSummary] = useState(editing?.summary ?? '');
  const [blocker, setBlocker] = useState(editing?.blocker ?? '');
  const [problem, setProblem] = useState('');

  const option = options.find((candidate) => candidate.id === subModuleId);
  const earliest = addDays(today(), -settings.edit_window_days);

  if (options.length === 0 && !editing) {
    return (
      <div style={{ fontSize: 13, color: 'var(--color-neutral-600)' }}>
        You are not assigned to anything you can log work on yet.
      </div>
    );
  }

  async function submit() {
    const parsed = parseHours(hours);
    if (parsed === 'invalid') {
      setProblem('Hours must be a number above 0.');
      return;
    }
    if (parsed == null && settings.hours_required) {
      setProblem('This project asks for hours on every entry.');
      return;
    }
    if (parsed != null && parsed > settings.max_hours_per_day) {
      setProblem(`At most ${settings.max_hours_per_day} hours a day in this project.`);
      return;
    }
    if (!summary.trim()) {
      setProblem('Say what was done.');
      return;
    }
    setProblem('');
    const body = {
      sub_module_id: subModuleId,
      sub_activity_id: subActivityId || null,
      step_entry_id: stepEntryId || null,
      work_date: date,
      hours: parsed,
      summary: summary.trim(),
      blocker: blocker.trim() || null,
    };
    const result = await run(() =>
      apply(null, () =>
        editing
          ? send<Snapshot>(`/api/v1/work-logs/${editing.id}`, 'PATCH', body)
          : send<Snapshot>('/api/v1/work-logs', 'POST', body),
      ),
    );
    if (result) {
      if (!editing) {
        setSummary('');
        setBlocker('');
        setHours('');
      }
      onDone?.();
    }
  }

  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}
      style={{ display: 'grid', gap: 'var(--space-2)' }}
    >
      <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap', alignItems: 'center' }}>
        {!editing && options.length > 1 ? (
          <select
            className="input"
            value={subModuleId}
            onChange={(event) => {
              setSubModuleId(event.target.value);
              setSubActivityId('');
              setStepEntryId('');
            }}
            aria-label="Sub-module"
            style={{ flex: '1 1 220px' }}
          >
            {options.map((candidate) => (
              <option key={candidate.id} value={candidate.id}>
                {candidate.label}
              </option>
            ))}
          </select>
        ) : null}
        {option && option.subActivities.length > 0 ? (
          <select
            className="input"
            value={subActivityId}
            onChange={(event) => setSubActivityId(event.target.value)}
            aria-label="Sub-activity"
            style={{ flex: '0 1 180px' }}
          >
            <option value="">Whole {option.label.split(' · ')[1] ?? 'sub-module'}</option>
            {option.subActivities.map((sub) => (
              <option key={sub.id} value={sub.id}>
                {sub.name}
              </option>
            ))}
          </select>
        ) : null}
        {option && option.steps.length > 0 ? (
          <select
            className="input"
            value={stepEntryId}
            onChange={(event) => setStepEntryId(event.target.value)}
            aria-label="Checklist step"
            style={{ flex: '0 1 180px' }}
          >
            <option value="">No particular step</option>
            {option.steps.map((step) => (
              <option key={step.id} value={step.id}>
                {step.name}
              </option>
            ))}
          </select>
        ) : null}
        <input
          type="date"
          className="input"
          value={date}
          min={earliest}
          max={today()}
          onChange={(event) => setDate(event.target.value)}
          aria-label="Day"
          style={{ width: 150 }}
        />
        <input
          className="input"
          inputMode="decimal"
          placeholder={settings.hours_required ? 'Hours *' : 'Hours'}
          value={hours}
          onChange={(event) => setHours(event.target.value)}
          aria-label="Hours"
          style={{ width: 80 }}
        />
      </div>
      <textarea
        className="input"
        rows={compact ? 2 : 3}
        placeholder="What did you do?"
        value={summary}
        maxLength={1000}
        onChange={(event) => setSummary(event.target.value)}
        aria-label="What was done"
        style={{ resize: 'vertical', fontFamily: 'inherit' }}
      />
      <input
        className="input"
        placeholder="Anything blocking you? (optional)"
        value={blocker}
        maxLength={1000}
        onChange={(event) => setBlocker(event.target.value)}
        aria-label="Blocker"
      />
      <div style={{ display: 'flex', gap: 'var(--space-2)', alignItems: 'center' }}>
        <button type="submit" className="btn btn-primary" disabled={busy || !subModuleId}>
          {editing ? 'Save' : 'Log work'}
        </button>
        {editing && onDone ? (
          <button type="button" className="btn btn-secondary" onClick={onDone}>
            Cancel
          </button>
        ) : null}
        <span style={{ fontSize: 12, color: problem ? 'var(--color-danger)' : 'var(--color-neutral-600)' }}>
          {problem ||
            `Entries can be changed for ${settings.edit_window_days} day${settings.edit_window_days === 1 ? '' : 's'}.`}
        </span>
      </div>
    </form>
  );
}
