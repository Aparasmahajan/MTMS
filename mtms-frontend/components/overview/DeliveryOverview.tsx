'use client';

import Link from 'next/link';
import { useMemo, type ReactNode } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint } from '@/components/primitives';
import { delayByCause, openTicketsByStage, overdueAssignments, processSummary } from '@/lib/shared/overview';
import { todayIso } from '@/lib/shared/tickets';

/**
 * The delivery half of the Overview: where every sub-module is in its process, what delays have
 * cost and why, what tickets are open, and which assignments are late. Every figure comes from
 * something recorded elsewhere — stages, delay tickets, assignments — so nothing here is typed in.
 */
export function DeliveryOverview() {
  const { snapshot, words, subModuleHref } = useTracker();
  const today = todayIso();
  const process = useMemo(() => processSummary(snapshot), [snapshot]);
  const delays = useMemo(() => delayByCause(snapshot.tickets ?? []), [snapshot.tickets]);
  const tickets = useMemo(
    () => openTicketsByStage(snapshot.tickets ?? [], snapshot.config.ticket_stages ?? [], today),
    [snapshot.tickets, snapshot.config.ticket_stages, today],
  );
  const late = useMemo(() => overdueAssignments(snapshot, today), [snapshot, today]);

  const daysLost = delays.reduce((total, row) => total + row.days, 0);
  const mostDays = Math.max(1, ...delays.map((row) => row.days));
  const openCount = tickets.reduce((total, row) => total + row.count, 0);
  const mostTickets = Math.max(1, ...tickets.map((row) => row.count));
  const processTotal = process
    ? process.finished + process.stages.reduce((total, row) => total + row.count, 0)
    : 0;

  return (
    <div style={{ display: 'grid', gap: 'var(--space-6)', marginBottom: 'var(--space-8)' }}>
      {process ? (
        <Panel
          title={`Where each ${words.subModule.lower} stands`}
          link={{ href: '/pipeline', label: 'Pipeline →' }}
        >
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: `repeat(${process.stages.length + 1}, minmax(90px, 1fr))`,
              gap: 1,
              background: 'var(--color-divider)',
              border: '1px solid var(--color-divider)',
              overflowX: 'auto',
            }}
          >
            {[...process.stages, { id: 'finished', name: 'Finished', count: process.finished, late: 0 }].map(
              (stage) => (
                <div key={stage.id} style={{ background: 'var(--color-bg)', padding: 'var(--space-3)' }}>
                  <div
                    className="tabular"
                    style={{
                      fontFamily: 'var(--font-heading)',
                      fontWeight: 600,
                      fontSize: 26,
                      lineHeight: 1,
                    }}
                  >
                    {stage.count}
                  </div>
                  <div style={{ fontSize: 11, lineHeight: 1.3, marginTop: 4, wordBreak: 'break-word' }}>
                    {stage.name}
                  </div>
                  {stage.late ? (
                    <div style={{ fontSize: 11, color: 'var(--color-danger)' }}>{stage.late} late</div>
                  ) : null}
                </div>
              ),
            )}
          </div>
          <span
            className="bar"
            style={{ display: 'block', height: 6, marginTop: 'var(--space-2)' }}
            aria-hidden
          >
            <span
              style={{ width: `${processTotal ? Math.round((process.finished / processTotal) * 100) : 0}%` }}
            />
          </span>
        </Panel>
      ) : null}

      <div
        className="split"
        style={{ display: 'grid', gridTemplateColumns: 'repeat(3, minmax(0, 1fr))', gap: 'var(--space-6)' }}
      >
        <Panel
          title={daysLost ? `Days lost to delays · ${daysLost}` : 'Days lost to delays'}
          link={{ href: '/tickets?type=delay', label: 'Delay tickets →' }}
        >
          {delays.length === 0 ? (
            <Empty>No delay tickets yet. Raise one when something slips, with its cause.</Empty>
          ) : (
            delays
              .slice(0, 6)
              .map((row) => (
                <Row
                  key={row.cause}
                  label={row.cause}
                  value={`${row.days} day${row.days === 1 ? '' : 's'}`}
                  hint={`${row.tickets} ticket${row.tickets === 1 ? '' : 's'}`}
                  share={row.days / mostDays}
                />
              ))
          )}
        </Panel>

        <Panel
          title={openCount ? `Open tickets · ${openCount}` : 'Open tickets'}
          link={{ href: '/tickets', label: 'Board →' }}
        >
          {openCount === 0 ? (
            <Empty>Nothing open.</Empty>
          ) : (
            tickets.map((row) => (
              <Row
                key={row.id}
                label={row.label}
                value={String(row.count)}
                hint={row.overdue ? `${row.overdue} overdue` : undefined}
                danger={row.overdue > 0}
                share={row.count / mostTickets}
              />
            ))
          )}
        </Panel>

        <Panel
          title={late.length ? `Overdue assignments · ${late.length}` : 'Overdue assignments'}
          link={{ href: '/schedule', label: 'Schedule →' }}
        >
          {late.length === 0 ? (
            <Empty>Nobody is past a due date.</Empty>
          ) : (
            <div className="scroll-subtle" style={{ maxHeight: 220, overflowY: 'auto' }}>
              {late.map((row) => (
                <Link
                  key={row.ownerId}
                  href={subModuleHref(row.subModuleId)}
                  className="hoverable"
                  style={{
                    display: 'grid',
                    gridTemplateColumns: 'minmax(0, 1fr) auto',
                    gap: 'var(--space-2)',
                    padding: '6px 0',
                    borderBottom: '1px solid var(--color-divider)',
                    color: 'inherit',
                    fontSize: 12,
                  }}
                >
                  <span style={{ minWidth: 0 }}>
                    {row.name}
                    <span style={{ color: 'var(--color-neutral-600)' }}> · {row.team}</span>
                    <span
                      style={{
                        display: 'block',
                        fontSize: 11,
                        color: 'var(--color-neutral-600)',
                        wordBreak: 'break-word',
                      }}
                    >
                      {row.label}
                    </span>
                  </span>
                  <span className="tabular" style={{ color: 'var(--color-danger)', whiteSpace: 'nowrap' }}>
                    {row.daysLate}d late
                  </span>
                </Link>
              ))}
            </div>
          )}
        </Panel>
      </div>
    </div>
  );
}

function Panel({
  title,
  link,
  children,
}: {
  title: string;
  link?: { href: string; label: string };
  children: ReactNode;
}) {
  return (
    <div>
      <div
        style={{
          display: 'flex',
          alignItems: 'baseline',
          justifyContent: 'space-between',
          gap: 'var(--space-3)',
          marginBottom: 'var(--space-3)',
        }}
      >
        <h4 className="section-heading" style={{ margin: 0 }}>
          {title}
        </h4>
        {link ? (
          <Link href={link.href} style={{ fontSize: 12 }}>
            {link.label}
          </Link>
        ) : null}
      </div>
      <Blueprint>{children}</Blueprint>
    </div>
  );
}

function Row({
  label,
  value,
  hint,
  share,
  danger = false,
}: {
  label: string;
  value: string;
  hint?: string;
  share: number;
  danger?: boolean;
}) {
  return (
    <div style={{ padding: '6px 0', borderBottom: '1px solid var(--color-divider)', fontSize: 12 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 'var(--space-2)' }}>
        <span style={{ wordBreak: 'break-word' }}>{label}</span>
        <span className="tabular" style={{ whiteSpace: 'nowrap' }}>
          {value}
          {hint ? (
            <span style={{ color: danger ? 'var(--color-danger)' : 'var(--color-neutral-600)' }}>
              {' '}
              · {hint}
            </span>
          ) : null}
        </span>
      </div>
      <span className="bar" style={{ display: 'block', height: 4, marginTop: 4 }} aria-hidden>
        <span style={{ width: `${Math.round(share * 100)}%` }} />
      </span>
    </div>
  );
}

function Empty({ children }: { children: ReactNode }) {
  return <div style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>{children}</div>;
}
