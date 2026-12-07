'use client';

import { useMemo, useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint, EmptyRow, SectionHeading } from '@/components/primitives';
import { workOf } from '@/lib/shared/schedule';
import { PROCESS_STATUS_LABEL } from '@/lib/shared/process';
import { isOverdue, openTicketsOn, ticketLabel, todayIso } from '@/lib/shared/tickets';
import { KIND_LABEL, collapseRepeats, timelineItems, type TimelineItem, type TimelineKind } from '@/lib/shared/timeline';
import type { SubModuleView } from '@/lib/shared/views';

function timeOf(item: TimelineItem): string {
  return item.kind === 'work' ? 'day' : item.at.slice(11, 16);
}

function dayHeading(day: string): string {
  const date = new Date(`${day}T00:00:00Z`);
  if (Number.isNaN(date.getTime())) return day;
  return date.toLocaleDateString('en-GB', {
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  });
}

/**
 * One sub-module's story. The top says where it stands now; below, each day is one line until
 * opened, and opened it lists every event with its time, who, and the detail behind it.
 */
export function Timeline({ subModule }: { subModule: SubModuleView }) {
  const { snapshot } = useTracker();
  const [openDays, setOpenDays] = useState<Set<string>>(new Set());
  const [dayLimit, setDayLimit] = useState(14);
  const [kinds, setKinds] = useState<Set<TimelineKind>>(new Set());

  const items = useMemo(() => timelineItems(snapshot, subModule), [snapshot, subModule]);
  const filtered = kinds.size ? items.filter((item) => kinds.has(item.kind)) : items;
  const days = useMemo(() => {
    const byDay = new Map<string, TimelineItem[]>();
    for (const item of filtered) {
      const list = byDay.get(item.day) ?? [];
      list.push(item);
      byDay.set(item.day, list);
    }
    return Array.from(byDay.entries()).sort((a, b) => b[0].localeCompare(a[0]));
  }, [filtered]);
  const shownDays = days.slice(0, dayLimit);
  const allOpen = shownDays.length > 0 && shownDays.every(([day]) => openDays.has(day));

  // --- Now -------------------------------------------------------------------
  const process = subModule.process ?? [];
  const current = process.find((step) => step.status !== 'done' && step.status !== 'skipped');
  const lateStages = process.filter((step) => step.days_late > 0 && step.status !== 'done');
  const openTickets = openTicketsOn(snapshot.tickets, subModule.id);
  const today = todayIso();
  const overdueTickets = openTickets.filter((ticket) => isOverdue(ticket, today));
  const delays = openTickets.filter((ticket) => ticket.type === 'delay');
  const people = subModule.owners.flatMap((group) => group.people);
  const active = people.filter((person) => person.status === 'active').map((person) => person.display_name);
  const blockers = workOf(snapshot)
    .logs.filter((log) => log.sub_module_id === subModule.id && log.blocker)
    .sort((a, b) => b.work_date.localeCompare(a.work_date))
    .slice(0, 2);
  const latest = items[0];
  const notDone = subModule.missing;

  const nowRows: { label: string; value: string; tone?: 'danger' }[] = [
    {
      label: 'Status',
      value: subModule.closed
        ? `Signed off${subModule.closed_by ? ` by ${subModule.closed_by}` : ''}`
        : `${subModule.readiness}% in prod${notDone.length ? ` · waiting on ${notDone.slice(0, 4).join(', ')}${notDone.length > 4 ? ` +${notDone.length - 4}` : ''}` : ''}`,
    },
  ];
  if (process.length) {
    nowRows.push({
      label: 'Process',
      value: current
        ? `${current.name} — ${PROCESS_STATUS_LABEL[current.status].toLowerCase()}${current.planned_date ? `, planned ${current.planned_date}` : ''}`
        : 'every stage done',
    });
  }
  if (lateStages.length) {
    nowRows.push({
      label: 'Late',
      value: lateStages.map((step) => `${step.name} (${step.days_late}d)`).join(', '),
      tone: 'danger',
    });
  }
  nowRows.push({
    label: 'Working on it',
    value: active.length
      ? active.join(', ')
      : people.length
        ? `${people.length} assigned, nobody started`
        : 'nobody assigned',
  });
  if (openTickets.length) {
    nowRows.push({
      label: 'Tickets',
      value: `${openTickets.length} open${overdueTickets.length ? `, ${overdueTickets.length} overdue` : ''} — ${openTickets
        .slice(0, 2)
        .map((ticket) => `${ticketLabel(ticket)} ${ticket.topic}`)
        .join('; ')}`,
      tone: overdueTickets.length || openTickets.some((ticket) => ticket.type === 'defect') ? 'danger' : undefined,
    });
  }
  if (delays.length) {
    nowRows.push({
      label: 'Delays',
      value: delays
        .map((ticket) => `${ticket.delay_days ?? 0}d ${ticket.cause ?? ''} (${ticketLabel(ticket)})`)
        .join(', '),
      tone: 'danger',
    });
  }
  for (const log of blockers) {
    nowRows.push({
      label: 'Blocked',
      value: `${log.blocker} (${log.display_name}, ${log.work_date})`,
      tone: 'danger',
    });
  }
  if (latest) {
    nowRows.push({
      label: 'Last activity',
      value: `${latest.who}: ${latest.text} · ${latest.day}`,
    });
  }

  function toggleDay(day: string) {
    setOpenDays((currentDays) => {
      const next = new Set(currentDays);
      if (next.has(day)) next.delete(day);
      else next.add(day);
      return next;
    });
  }

  function toggleKind(kind: TimelineKind) {
    setKinds((currentKinds) => {
      const next = new Set(currentKinds);
      if (next.has(kind)) next.delete(kind);
      else next.add(kind);
      return next;
    });
  }

  const presentKinds = (Object.keys(KIND_LABEL) as TimelineKind[]).filter((kind) =>
    items.some((item) => item.kind === kind),
  );

  return (
    <>
      <SectionHeading>Timeline</SectionHeading>
      <Blueprint padded={false}>
        <div
          style={{
            padding: 'var(--space-3) var(--space-4)',
            borderBottom: '1px solid var(--color-divider)',
          }}
        >
          <div className="kicker" style={{ fontSize: 11, marginBottom: 'var(--space-2)' }}>
            Now
          </div>
          {nowRows.map((row) => (
            <div
              key={row.label + row.value}
              style={{
                display: 'grid',
                gridTemplateColumns: '96px minmax(0, 1fr)',
                gap: 'var(--space-3)',
                fontSize: 12,
                padding: '2px 0',
              }}
            >
              <span style={{ color: 'var(--color-neutral-600)' }}>{row.label}</span>
              <span
                style={{
                  wordBreak: 'break-word',
                  color: row.tone === 'danger' ? 'var(--color-danger)' : undefined,
                }}
              >
                {row.value}
              </span>
            </div>
          ))}
        </div>

        {items.length === 0 ? (
          <EmptyRow>
            Nothing has happened here yet. Work logged, checklist ticks, process stages and changes all show
            up here.
          </EmptyRow>
        ) : (
          <div
            style={{
              display: 'flex',
              gap: 'var(--space-2)',
              alignItems: 'center',
              flexWrap: 'wrap',
              padding: 'var(--space-2) var(--space-4)',
              borderBottom: '1px solid var(--color-divider)',
              fontSize: 12,
            }}
          >
            <span style={{ color: 'var(--color-neutral-600)' }}>History · {items.length} events</span>
            <span style={{ flex: 1 }} />
            {presentKinds.map((kind) => (
              <button
                key={kind}
                type="button"
                className={kinds.has(kind) ? 'tag tag-accent' : 'tag tag-neutral'}
                style={{ cursor: 'pointer', border: 0, fontSize: 11 }}
                aria-pressed={kinds.has(kind)}
                onClick={() => toggleKind(kind)}
              >
                {KIND_LABEL[kind]}
              </button>
            ))}
            <button
              type="button"
              className="btn btn-secondary"
              style={{ padding: '2px 10px', fontSize: 12 }}
              onClick={() => setOpenDays(allOpen ? new Set() : new Set(shownDays.map(([day]) => day)))}
            >
              {allOpen ? 'Collapse all' : 'Expand all'}
            </button>
          </div>
        )}

        {shownDays.map(([day, dayItems]) => {
          const open = openDays.has(day);
          const who = Array.from(new Set(dayItems.map((item) => item.who)));
          const counts = (Object.keys(KIND_LABEL) as TimelineKind[])
            .map((kind) => [kind, dayItems.filter((item) => item.kind === kind).length] as const)
            .filter(([, count]) => count > 0)
            .map(([kind, count]) => `${count} ${KIND_LABEL[kind]}`);
          const merged = collapseRepeats(dayItems);
          return (
            <div key={day} style={{ borderBottom: '1px solid var(--color-divider)' }}>
              <button
                type="button"
                onClick={() => toggleDay(day)}
                aria-expanded={open}
                style={{
                  width: '100%',
                  display: 'grid',
                  gridTemplateColumns: '14px 130px minmax(0, 1fr)',
                  gap: 'var(--space-2)',
                  alignItems: 'baseline',
                  padding: 'var(--space-2) var(--space-4)',
                  border: 0,
                  background: 'transparent',
                  cursor: 'pointer',
                  textAlign: 'left',
                  fontSize: 12,
                }}
              >
                <span aria-hidden style={{ color: 'var(--color-neutral-600)' }}>
                  {open ? '▾' : '▸'}
                </span>
                <span style={{ fontWeight: 600 }}>{dayHeading(day)}</span>
                <span
                  style={{
                    minWidth: 0,
                    color: 'var(--color-neutral-700)',
                    overflow: 'hidden',
                    textOverflow: 'ellipsis',
                    whiteSpace: open ? 'normal' : 'nowrap',
                  }}
                >
                  {counts.join(' · ')} — {who.slice(0, 3).join(', ')}
                  {who.length > 3 ? ` +${who.length - 3}` : ''}
                  {open ? '' : ` · ${merged[0]?.text ?? ''}`}
                </span>
              </button>
              {open
                ? merged.map((item) => (
                    <div
                      key={item.key}
                      style={{
                        display: 'grid',
                        gridTemplateColumns: '14px 44px 80px 110px minmax(0, 1fr)',
                        gap: 'var(--space-2)',
                        padding: '3px var(--space-4)',
                        fontSize: 12,
                        alignItems: 'baseline',
                      }}
                    >
                      <span />
                      <span className="tabular" style={{ color: 'var(--color-neutral-600)' }}>
                        {timeOf(item)}
                      </span>
                      <span
                        style={{
                          fontSize: 10,
                          textTransform: 'uppercase',
                          letterSpacing: '.06em',
                          color:
                            item.kind === 'work' || item.kind === 'process'
                              ? 'var(--color-accent-700)'
                              : 'var(--color-neutral-600)',
                        }}
                      >
                        {KIND_LABEL[item.kind]}
                      </span>
                      <span
                        style={{
                          color: 'var(--color-neutral-700)',
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                          whiteSpace: 'nowrap',
                        }}
                        title={item.who}
                      >
                        {item.who}
                      </span>
                      <span style={{ minWidth: 0, wordBreak: 'break-word' }}>
                        <span style={{ whiteSpace: 'pre-wrap' }}>{item.text}</span>
                        {item.repeat && item.repeat > 1 ? (
                          <span className="tag tag-neutral" style={{ marginLeft: 6, fontSize: 10 }}>
                            ×{item.repeat}
                          </span>
                        ) : null}
                        {item.detail ? (
                          <span
                            style={{
                              display: 'block',
                              color: 'var(--color-neutral-600)',
                              fontSize: 11,
                            }}
                          >
                            {item.detail}
                          </span>
                        ) : null}
                        {item.blocker ? (
                          <span
                            style={{
                              display: 'block',
                              color: 'var(--color-danger)',
                            }}
                          >
                            Blocked: {item.blocker}
                          </span>
                        ) : null}
                      </span>
                    </div>
                  ))
                : null}
            </div>
          );
        })}
        {days.length > dayLimit ? (
          <div style={{ padding: 'var(--space-3) var(--space-4)' }}>
            <button
              type="button"
              className="btn btn-secondary"
              onClick={() => setDayLimit((value) => value + 30)}
            >
              Show older days ({days.length - dayLimit} more)
            </button>
          </div>
        ) : null}
      </Blueprint>
    </>
  );
}
