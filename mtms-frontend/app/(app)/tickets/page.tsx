'use client';

import Link from 'next/link';
import { useRouter, useSearchParams } from 'next/navigation';
import { Suspense, useEffect, useMemo, useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint, Chip } from '@/components/primitives';
import { SearchSelect } from '@/components/SearchSelect';
import { NewTicketForm } from '@/components/tickets/NewTicketForm';
import { OverdueTag, patchTicket, TypeTag } from '@/components/tickets/TicketBits';
import { TicketDetail } from '@/components/tickets/TicketDetail';
import { send } from '@/lib/client/api';
import {
  assignable,
  boardColumns,
  daysInStage,
  filterTickets,
  isOverdue,
  TICKET_TYPES,
  ticketLabel,
  todayIso,
} from '@/lib/shared/tickets';
import type { Snapshot, ThreadView, TicketType } from '@/lib/shared/views';
import { personLabel } from '@/lib/shared/views';

/**
 * Tickets — every question, issue, delay, redesign and defect raised in the project, as a board.
 *
 * One column per stage. A card moves by dragging it, or from its drawer; either is allowed for
 * its assignee and for anybody who manages tickets. Filters live in the URL so a filtered board
 * can be shared, and `?ticket=` opens one — which is where notifications point.
 */

/** A closed column keeps growing; show the latest and let the rest be asked for. */
const CLOSED_SHOWN = 12;

function TicketsBoard() {
  const { snapshot, apply, can, words, subModuleHref } = useTracker();
  const router = useRouter();
  const params = useSearchParams();
  const today = todayIso();
  const people = assignable(snapshot);

  const filters = {
    module: params.get('module') ?? '',
    subModule: params.get('sub_module') ?? '',
    type: (params.get('type') ?? '') as TicketType | '',
    assignee: params.get('assignee') ?? '',
    overdue: params.get('overdue') === '1',
    mine: params.get('mine') === '1',
    readerId: snapshot.me.user_id,
  };
  const openId = params.get('ticket');
  const [text, setText] = useState('');
  const [raising, setRaising] = useState(false);
  const [dragging, setDragging] = useState<ThreadView | null>(null);
  const [expandedClosed, setExpandedClosed] = useState<Set<string>>(new Set());

  function setParam(changes: Record<string, string | null>) {
    const query = new URLSearchParams(params.toString());
    for (const [key, value] of Object.entries(changes)) {
      if (value) query.set(key, value);
      else query.delete(key);
    }
    router.replace(query.size ? `/tickets?${query}` : '/tickets', { scroll: false });
  }

  const stages = snapshot.config.ticket_stages ?? [];
  const shown = useMemo(
    () => filterTickets(snapshot.tickets, { ...filters, text }, today),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [snapshot.tickets, params, text, today],
  );
  const columns = boardColumns(stages, shown);
  const timing = new Map((snapshot.ticket_timing ?? []).map((row) => [row.stage_id, row]));
  const opened = openId ? snapshot.tickets.find((ticket) => ticket.id === openId) : undefined;

  const subModulesShown = filters.module
    ? snapshot.sub_modules.filter((row) => row.module_name === filters.module)
    : snapshot.sub_modules;

  const counts = [
    { label: 'Open', value: snapshot.tickets.filter((t) => t.stage_category === 'open').length },
    { label: 'In progress', value: snapshot.tickets.filter((t) => t.stage_category === 'active').length },
    { label: 'Overdue', value: snapshot.tickets.filter((t) => isOverdue(t, today)).length },
    { label: 'Closed', value: snapshot.tickets.filter((t) => t.stage_category === 'closed').length },
  ];

  // Escape closes the drawer.
  useEffect(() => {
    if (!openId) return;
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') setParam({ ticket: null });
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [openId, params]);

  function move(ticket: ThreadView, stageId: string) {
    const stage = stages.find((option) => option.id === stageId);
    if (!stage || stage.id === ticket.stage_id) return;
    void apply(
      (current: Snapshot) =>
        patchTicket(current, ticket.id, {
          stage_id: stage.id,
          stage_label: stage.label,
          stage_category: stage.category,
        }),
      () => send<Snapshot>(`/api/v1/tickets/${ticket.id}`, 'PATCH', { stage_id: stage.id }),
    );
  }

  const small = { padding: '3px 6px', fontSize: 12 } as const;

  return (
    <div className="page page-full">
      <div
        style={{
          display: 'flex',
          alignItems: 'flex-end',
          justifyContent: 'space-between',
          gap: 'var(--space-6)',
          marginBottom: 'var(--space-4)',
          flexWrap: 'wrap',
        }}
      >
        <div>
          <h1>Tickets</h1>
          <div className="lede">
            Questions, issues, delays, redesigns and defects on every {words.module.lower} and{' '}
            {words.subModule.lower}. Anybody can raise one; its assignee moves it along.
          </div>
        </div>
        <div style={{ display: 'flex', gap: 'var(--space-6)', alignItems: 'flex-end' }}>
          {counts.map((figure) => (
            <div key={figure.label}>
              <div className="kicker" style={{ fontSize: 11, letterSpacing: '.13em' }}>
                {figure.label}
              </div>
              <div
                className="tabular"
                style={{ fontFamily: 'var(--font-heading)', fontWeight: 600, fontSize: 30, lineHeight: 1.1 }}
              >
                {figure.value}
              </div>
            </div>
          ))}
          <button type="button" className="btn btn-primary" onClick={() => setRaising(!raising)}>
            {raising ? 'Close' : 'Raise a ticket'}
          </button>
        </div>
      </div>

      {raising ? (
        <Blueprint style={{ marginBottom: 'var(--space-4)' }}>
          <NewTicketForm initialType={filters.type || 'question'} onDone={() => setRaising(false)} />
        </Blueprint>
      ) : null}

      <div
        style={{
          display: 'flex',
          gap: 'var(--space-2)',
          flexWrap: 'wrap',
          alignItems: 'center',
          marginBottom: 'var(--space-3)',
        }}
      >
        <input
          className="input"
          style={{ ...small, width: 200 }}
          value={text}
          onChange={(event) => setText(event.target.value)}
          placeholder="Search #, title, key…"
          aria-label="Search tickets"
        />
        <select
          className="input"
          style={{ ...small, width: 150 }}
          value={filters.module}
          onChange={(event) => setParam({ module: event.target.value || null, sub_module: null })}
          aria-label={words.module.one}
        >
          <option value="">Every {words.module.lower}</option>
          {snapshot.config.module_names.map((name) => (
            <option key={name} value={name}>
              {name}
            </option>
          ))}
        </select>
        <SearchSelect
          ariaLabel={words.subModule.one}
          placeholder={`Every ${words.subModule.lower} — type to search`}
          style={{ width: 240 }}
          value={filters.subModule}
          options={[
            { value: '', label: `Every ${words.subModule.lower}` },
            ...subModulesShown.map((row) => ({ value: row.id, label: row.name, hint: row.module_name })),
          ]}
          onChange={(next) => setParam({ sub_module: next || null })}
        />
        <select
          className="input"
          style={{ ...small, width: 150 }}
          value={filters.assignee}
          onChange={(event) => setParam({ assignee: event.target.value || null })}
          aria-label="Assignee"
        >
          <option value="">Anybody</option>
          <option value="none">Unassigned</option>
          {people.map((person) => (
            <option key={person.id} value={person.id}>
              {personLabel(person.name, person.email)}
            </option>
          ))}
        </select>
        <Chip label="All types" active={!filters.type} onClick={() => setParam({ type: null })} />
        {TICKET_TYPES.map((option) => (
          <Chip
            key={option.value}
            label={option.label}
            active={filters.type === option.value}
            onClick={() => setParam({ type: filters.type === option.value ? null : option.value })}
          />
        ))}
        <Chip
          label="Overdue"
          active={filters.overdue}
          onClick={() => setParam({ overdue: filters.overdue ? null : '1' })}
        />
        <Chip
          label="Mine"
          active={filters.mine}
          onClick={() => setParam({ mine: filters.mine ? null : '1' })}
        />
      </div>

      {stages.length === 0 ? (
        <Blueprint>
          <div style={{ fontSize: 13, color: 'var(--color-neutral-600)' }}>
            This project has no ticket stages yet.{' '}
            {can('project.config') ? <Link href="/configure?tab=workflow">Add them on Configure → Workflow.</Link> : null}
          </div>
        </Blueprint>
      ) : (
        <div
          className="scroll-subtle"
          style={{
            display: 'grid',
            gridAutoFlow: 'column',
            gridAutoColumns: 'minmax(260px, 1fr)',
            gap: 'var(--space-3)',
            overflowX: 'auto',
            paddingBottom: 'var(--space-3)',
            alignItems: 'start',
          }}
        >
          {columns.map(({ stage, tickets }) => {
            const stat = timing.get(stage.id);
            const droppable =
              Boolean(dragging?.can_move) && dragging?.stage_id !== stage.id && !stage.archived;
            const capped =
              stage.category === 'closed' && !expandedClosed.has(stage.id) && tickets.length > CLOSED_SHOWN;
            const cards = capped ? tickets.slice(0, CLOSED_SHOWN) : tickets;
            return (
              <section
                key={stage.id}
                aria-label={stage.label}
                onDragOver={(event) => {
                  if (droppable) event.preventDefault();
                }}
                onDrop={(event) => {
                  event.preventDefault();
                  if (dragging && droppable) move(dragging, stage.id);
                  setDragging(null);
                }}
                className="bordered"
                style={{
                  minHeight: 160,
                  outline: droppable ? '2px dashed var(--color-accent)' : 'none',
                  outlineOffset: -4,
                  opacity: stage.archived ? 0.75 : 1,
                }}
              >
                <header
                  style={{
                    padding: 'var(--space-2) var(--space-3)',
                    borderBottom: '1px solid var(--color-divider)',
                    display: 'flex',
                    alignItems: 'baseline',
                    gap: 'var(--space-2)',
                  }}
                >
                  <span className="section-heading" style={{ fontSize: 13 }}>
                    {stage.label}
                  </span>
                  <span className="tabular" style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                    {tickets.length}
                  </span>
                  {stage.archived ? <span className="tag tag-outline">archived</span> : null}
                  <span
                    style={{ marginLeft: 'auto', fontSize: 11, color: 'var(--color-neutral-600)' }}
                    title={
                      stat?.median_days != null
                        ? `Median time in this stage, over ${stat.measured} finished stay${stat.measured === 1 ? '' : 's'}`
                        : 'No ticket has left this stage yet'
                    }
                  >
                    {stat?.median_days != null ? `~${stat.median_days}d` : ''}
                  </span>
                </header>
                <div style={{ display: 'grid', gap: 'var(--space-2)', padding: 'var(--space-2)' }}>
                  {cards.map((ticket) => (
                    <Card
                      key={ticket.id}
                      ticket={ticket}
                      today={today}
                      onOpen={() => setParam({ ticket: ticket.id })}
                      onDragStart={() => setDragging(ticket)}
                      onDragEnd={() => setDragging(null)}
                    />
                  ))}
                  {tickets.length === 0 ? (
                    <div
                      style={{ fontSize: 12, color: 'var(--color-neutral-500)', padding: 'var(--space-2)' }}
                    >
                      Nothing here.
                    </div>
                  ) : null}
                  {capped ? (
                    <button
                      type="button"
                      className="btn"
                      style={{ fontSize: 12 }}
                      onClick={() => setExpandedClosed(new Set([...expandedClosed, stage.id]))}
                    >
                      show {tickets.length - CLOSED_SHOWN} older
                    </button>
                  ) : null}
                </div>
              </section>
            );
          })}
        </div>
      )}

      {openId ? (
        <>
          <div
            onClick={() => setParam({ ticket: null })}
            style={{ position: 'fixed', inset: 0, background: 'rgba(0,0,0,.25)', zIndex: 40 }}
          />
          <aside
            role="dialog"
            aria-label="Ticket"
            className="scroll-subtle"
            style={{
              position: 'fixed',
              top: 0,
              right: 0,
              bottom: 0,
              width: 'min(600px, 100vw)',
              background: 'var(--color-surface)',
              borderLeft: '1px solid var(--color-divider)',
              boxShadow: 'var(--shadow-md)',
              zIndex: 41,
              overflowY: 'auto',
              padding: 'var(--space-6)',
            }}
          >
            <div style={{ display: 'flex', alignItems: 'flex-start', gap: 'var(--space-3)' }}>
              <div style={{ flex: 1, minWidth: 0 }}>
                {opened ? (
                  <>
                    <div
                      style={{
                        display: 'flex',
                        gap: 'var(--space-2)',
                        alignItems: 'center',
                        marginBottom: 4,
                      }}
                    >
                      <span className="mono" style={{ fontSize: 13, color: 'var(--color-neutral-600)' }}>
                        {ticketLabel(opened)}
                      </span>
                      <TypeTag type={opened.type} />
                    </div>
                    <h2 style={{ margin: 0, fontSize: 20, wordBreak: 'break-word' }}>{opened.topic}</h2>
                    <div style={{ fontSize: 12, marginTop: 4 }}>
                      {opened.sub_module_id ? (
                        <Link href={subModuleHref(opened.sub_module_id)}>{opened.scope_label}</Link>
                      ) : (
                        <span>{opened.scope_label}</span>
                      )}
                    </div>
                  </>
                ) : (
                  <h2 style={{ margin: 0, fontSize: 18 }}>Ticket not found</h2>
                )}
              </div>
              <button
                type="button"
                className="btn"
                onClick={() => setParam({ ticket: null })}
                aria-label="Close"
              >
                ✕
              </button>
            </div>
            <div style={{ marginTop: 'var(--space-4)' }}>
              {opened ? (
                <TicketDetail ticket={opened} />
              ) : (
                <div style={{ fontSize: 13, color: 'var(--color-neutral-600)' }}>
                  It may have been archived, or it belongs to another project — switch project from the header
                  and open the link again.
                </div>
              )}
            </div>
          </aside>
        </>
      ) : null}
    </div>
  );
}

function Card({
  ticket,
  today,
  onOpen,
  onDragStart,
  onDragEnd,
}: {
  ticket: ThreadView;
  today: string;
  onOpen: () => void;
  onDragStart: () => void;
  onDragEnd: () => void;
}) {
  const overdue = isOverdue(ticket, today);
  const days = daysInStage(ticket);
  return (
    <button
      type="button"
      draggable={ticket.can_move}
      onDragStart={(event) => {
        event.dataTransfer.effectAllowed = 'move';
        event.dataTransfer.setData('text/plain', ticket.id);
        onDragStart();
      }}
      onDragEnd={onDragEnd}
      onClick={onOpen}
      className="hoverable"
      style={{
        textAlign: 'left',
        border: '1px solid var(--color-divider)',
        borderLeft: overdue ? '3px solid var(--color-text)' : '1px solid var(--color-divider)',
        background: 'var(--color-bg)',
        color: 'inherit',
        padding: 'var(--space-2) var(--space-3)',
        cursor: ticket.can_move ? 'grab' : 'pointer',
        display: 'grid',
        gap: 4,
      }}
    >
      <div style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-2)' }}>
        <span className="mono" style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
          {ticketLabel(ticket)}
        </span>
        <TypeTag type={ticket.type} />
        {ticket.severity ? (
          <span className="tag tag-outline" style={{ fontSize: 10 }}>
            {ticket.severity}
          </span>
        ) : null}
        {ticket.mentions_me ? (
          <span className="tag tag-accent" style={{ fontSize: 10 }}>
            @you
          </span>
        ) : null}
      </div>
      <div style={{ fontSize: 13, lineHeight: 1.35, wordBreak: 'break-word' }}>{ticket.topic}</div>
      <div style={{ fontSize: 11, color: 'var(--color-neutral-600)', wordBreak: 'break-word' }}>
        {ticket.scope_label}
      </div>
      <div
        style={{
          display: 'flex',
          gap: 'var(--space-2)',
          alignItems: 'center',
          fontSize: 11,
          color: 'var(--color-neutral-700)',
          flexWrap: 'wrap',
        }}
      >
        <span>{ticket.assignee_name ?? 'unassigned'}</span>
        {ticket.type === 'delay' && ticket.delay_days != null ? (
          <span>· {ticket.delay_days}d delay</span>
        ) : null}
        {ticket.stage_category !== 'closed' ? <span>· {days}d here</span> : null}
        {ticket.due_date ? <span>· due {ticket.due_date}</span> : null}
        {ticket.comments.length ? (
          <span>
            · {ticket.comments.length} comment{ticket.comments.length === 1 ? '' : 's'}
          </span>
        ) : null}
        {overdue ? <OverdueTag /> : null}
      </div>
    </button>
  );
}

export default function TicketsPage() {
  return (
    <Suspense fallback={null}>
      <TicketsBoard />
    </Suspense>
  );
}
