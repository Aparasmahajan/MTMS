'use client';

import { useMemo, useState } from 'react';
import Link from 'next/link';
import { useTracker } from '@/components/TrackerProvider';
import { Bar, Blueprint, EmptyRow, PageTitle, SectionHeading } from '@/components/primitives';
import { send } from '@/lib/client/api';
import {
  STATUS_LABEL,
  STATUSES,
  addDays,
  leaveOn,
  today,
  urgencyColor,
  urgencyOf,
  workingDueLine,
  workOf,
  type Urgency,
} from '@/lib/shared/schedule';
import { LeavePanel } from '@/components/work/LeavePanel';
import { LogWorkForm } from '@/components/work/LogWorkForm';
import { WorkLogList } from '@/components/work/WorkLogList';
import { loggableSubModules, type LoggableSubModule } from '@/components/work/loggable';
import type { AssignmentStatus, AssignmentView, Snapshot } from '@/lib/shared/views';

/**
 * Everything the reader is assigned to in this project, latest first by due date.
 *
 * Grouped by how urgent it is rather than by module, because the question this page answers is
 * "what should I be doing now", not "what is on SBC". The status here is the reader's own: they
 * can always move it, whatever their role.
 */

const SECTIONS: { key: Urgency; title: string; hint: string }[] = [
  { key: 'overdue', title: 'Overdue', hint: 'past the due date and not done' },
  { key: 'due_soon', title: 'Due this week', hint: 'within the next 7 days' },
  { key: 'upcoming', title: 'Later', hint: 'due further out' },
  { key: 'undated', title: 'No due date', hint: 'ask whoever assigned it for a date' },
];

function hrefOf(item: AssignmentView): string {
  if (item.scope_type === 'module') return `/modules/${item.scope_id}`;
  return `/sub-modules/${item.sub_module_id ?? item.scope_id}`;
}

export default function MyWorkPage() {
  const { snapshot, apply, can } = useTracker();
  const [showDone, setShowDone] = useState(false);
  const [logging, setLogging] = useState('');
  const items = snapshot.my_work ?? [];
  const work = workOf(snapshot);
  const me = snapshot.me.user_id;
  const options = useMemo(
    () => loggableSubModules(snapshot, can('assignment.manage')),
    [snapshot, can],
  );
  const myLogs = work.logs.filter((log) => log.mine && log.work_date >= addDays(today(), -14));
  const away = leaveOn(me, today(), work.leave);

  /** The sub-modules one item can be logged against: itself, or every sub-module of its module. */
  function optionsFor(item: AssignmentView): LoggableSubModule[] {
    if (item.scope_type === 'module') {
      return options.filter((option) => option.label.startsWith(`${item.module_name} · `));
    }
    const id = item.sub_module_id ?? item.scope_id;
    return options.filter((option) => option.id === id);
  }

  const grouped = useMemo(() => {
    const byUrgency = new Map<Urgency, AssignmentView[]>();
    for (const item of items) {
      const urgency = urgencyOf(item);
      byUrgency.set(urgency, [...(byUrgency.get(urgency) ?? []), item]);
    }
    return byUrgency;
  }, [items]);

  const done = grouped.get('done') ?? [];
  const open = items.length - done.length;

  function setStatus(item: AssignmentView, status: AssignmentStatus) {
    void apply(null, () => send<Snapshot>(`/api/v1/owners/${item.owner_id}`, 'PATCH', { status }));
  }

  return (
    <>
      <PageTitle
        kicker={snapshot.project.name}
        title="My work"
        lede={
          items.length === 0
            ? 'Nothing is assigned to you in this project yet.'
            : `${open} open, ${done.length} done. Move your own status as you go; dates are set by whoever assigns the work.`
        }
      />

      {away ? (
        <div style={{ marginBottom: 'var(--space-4)', fontSize: 13, color: 'var(--color-warning)' }}>
          You are on {away.user_id ? away.type.toLowerCase() : `a holiday (${away.type})`} today
          {away.half_day ? ' for half the day' : ''}. Nothing is expected of you.
        </div>
      ) : null}

      {items.length === 0 ? (
        <Blueprint>
          <EmptyRow>
            When somebody assigns you to a module or sub-module, it shows up here with its due date.
          </EmptyRow>
        </Blueprint>
      ) : null}

      {SECTIONS.map((section) => {
        const rows = grouped.get(section.key) ?? [];
        if (rows.length === 0) return null;
        return (
          <section key={section.key}>
            <SectionHeading>
              {section.title} · {rows.length}
              <span style={{ fontWeight: 400, fontSize: 12, color: 'var(--color-neutral-600)', marginLeft: 8, textTransform: 'none', letterSpacing: 0 }}>
                {section.hint}
              </span>
            </SectionHeading>
            <Blueprint padded={false}>
              {rows.map((item) => (
                <WorkRow
                  key={item.owner_id}
                  item={item}
                  dueText={workingDueLine(item.due_date, me, work)}
                  onStatus={(status) => setStatus(item, status)}
                  logging={logging === item.owner_id}
                  canLog={optionsFor(item).length > 0}
                  onToggleLog={() => setLogging(logging === item.owner_id ? '' : item.owner_id)}
                  form={
                    <LogWorkForm
                      options={optionsFor(item)}
                      onDone={() => setLogging('')}
                      compact
                    />
                  }
                />
              ))}
            </Blueprint>
          </section>
        );
      })}

      {done.length > 0 ? (
        <section>
          <SectionHeading>
            <button
              type="button"
              onClick={() => setShowDone((value) => !value)}
              style={{ border: 0, background: 'transparent', padding: 0, font: 'inherit', cursor: 'pointer', color: 'inherit' }}
            >
              {showDone ? '▾' : '▸'} Done · {done.length}
            </button>
          </SectionHeading>
          {showDone ? (
            <Blueprint padded={false}>
              {done.map((item) => (
                <WorkRow
                  key={item.owner_id}
                  item={item}
                  dueText="done"
                  onStatus={(status) => setStatus(item, status)}
                  logging={false}
                  canLog={false}
                  onToggleLog={() => undefined}
                  form={null}
                />
              ))}
            </Blueprint>
          ) : null}
        </section>
      ) : null}

      <section>
        <SectionHeading>My log · last 14 days</SectionHeading>
        <Blueprint padded={false}>
          {options.length > 0 ? (
            <div style={{ padding: 'var(--space-3) var(--space-4)', borderBottom: '1px solid var(--color-divider)' }}>
              <LogWorkForm options={options} />
            </div>
          ) : null}
          <WorkLogList
            logs={myLogs}
            options={options}
            empty="Nothing logged in the last two weeks. Use Log on any assignment above, or the form here."
          />
        </Blueprint>
      </section>

      <section>
        <SectionHeading>My leave &amp; holidays</SectionHeading>
        <Blueprint padded={false}>
          <LeavePanel mode="mine" />
        </Blueprint>
      </section>
    </>
  );
}

function WorkRow({
  item,
  dueText,
  onStatus,
  logging,
  canLog,
  onToggleLog,
  form,
}: {
  item: AssignmentView;
  dueText: string;
  onStatus: (status: AssignmentStatus) => void;
  logging: boolean;
  canLog: boolean;
  onToggleLog: () => void;
  form: React.ReactNode;
}) {
  const urgency = urgencyOf(item);
  return (
    <div style={{ borderBottom: '1px solid var(--color-divider)' }}>
    <div
      style={{
        display: 'grid',
        gridTemplateColumns: 'minmax(0, 2.4fr) 120px 200px 130px 120px 50px',
        gap: 'var(--space-3)',
        alignItems: 'center',
        padding: 'var(--space-3) var(--space-4)',
        fontSize: 13,
      }}
    >
      <div style={{ minWidth: 0 }}>
        <Link href={hrefOf(item)} style={{ color: 'inherit', wordBreak: 'break-word' }}>
          {item.label}
        </Link>
        {item.closed ? (
          <span className="kicker" style={{ marginLeft: 8, fontSize: 10 }}>
            signed off
          </span>
        ) : null}
      </div>
      <span className="kicker" style={{ fontSize: 11 }}>
        {item.team}
      </span>
      <span style={{ fontSize: 12, color: 'var(--color-neutral-700)' }}>
        {item.planned_start ?? '—'} → {item.due_date ?? '—'}
        <span style={{ display: 'block', color: urgencyColor(urgency), fontWeight: urgency === 'overdue' ? 600 : 400 }}>
          {item.status === 'done' ? `finished ${item.finished_at?.slice(0, 10) ?? ''}` : dueText}
        </span>
      </span>
      <div style={{ display: 'grid', gap: 4 }}>
        <span style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>{item.readiness}% ready</span>
        <Bar percent={item.readiness} height={4} />
      </div>
      <select
        className="input"
        value={item.status}
        onChange={(event) => onStatus(event.target.value as AssignmentStatus)}
        aria-label={`Status of ${item.label}`}
        style={{ padding: '2px 6px', fontSize: 12 }}
      >
        {STATUSES.map((status) => (
          <option key={status} value={status}>
            {STATUS_LABEL[status]}
          </option>
        ))}
      </select>
      {canLog ? (
        <button type="button" className="btn btn-secondary" onClick={onToggleLog} style={{ padding: '2px 8px', fontSize: 12 }}>
          {logging ? 'Close' : 'Log'}
        </button>
      ) : (
        <span />
      )}
    </div>
    {logging ? <div style={{ padding: '0 var(--space-4) var(--space-3)' }}>{form}</div> : null}
    </div>
  );
}
