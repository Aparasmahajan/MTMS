'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { send } from '@/lib/client/api';
import { assignable, daysInStage, isOverdue, TICKET_TYPES, todayIso } from '@/lib/shared/tickets';
import { formatStamp, personLabel, type Snapshot, type ThreadView, type TicketType } from '@/lib/shared/views';
import { OverdueTag, patchTicket, quietButton, withMentions } from './TicketBits';

/**
 * One ticket: its stage, assignee and due date, the fields its type carries, the conversation
 * and the history. Used in the board's drawer and expanded inside a module or sub-module panel.
 *
 * Controls follow the `can_*` flags the server sent for this reader; the server re-checks all of
 * them. Anybody who can see the project comments.
 */
export function TicketDetail({ ticket }: { ticket: ThreadView }) {
  const { snapshot, apply, reasonFor } = useTracker();
  const stages = snapshot.config.ticket_stages ?? [];
  const people = assignable(snapshot);
  const [editing, setEditing] = useState(false);
  const [showHistory, setShowHistory] = useState(false);
  const overdue = isOverdue(ticket, todayIso());

  function update(body: Record<string, unknown>, optimistic?: Partial<ThreadView>) {
    return apply(optimistic ? (current) => patchTicket(current, ticket.id, optimistic) : null, () =>
      send<Snapshot>(`/api/v1/tickets/${ticket.id}`, 'PATCH', body),
    );
  }

  const stageOptions = stages.filter((stage) => !stage.archived || stage.id === ticket.stage_id);
  const manageReason = reasonFor('ticket.manage');

  return (
    <div style={{ display: 'grid', gap: 'var(--space-3)' }}>
      <div
        style={{
          display: 'grid',
          gridTemplateColumns: 'repeat(auto-fit, minmax(150px, 1fr))',
          gap: 'var(--space-2)',
          alignItems: 'end',
        }}
      >
        <label style={{ display: 'grid', gap: 2, fontSize: 11, color: 'var(--color-neutral-600)' }}>
          Stage
          <select
            className="input"
            style={{ padding: '3px 6px', fontSize: 12 }}
            value={ticket.stage_id ?? stageOptions[0]?.id ?? ''}
            disabled={!ticket.can_move}
            title={ticket.can_move ? 'Move this ticket' : `Only the assignee moves it. ${manageReason}`}
            onChange={(event) => {
              const stage = stages.find((option) => option.id === event.target.value);
              if (!stage) return;
              void update(
                { stage_id: stage.id },
                { stage_id: stage.id, stage_label: stage.label, stage_category: stage.category },
              );
            }}
          >
            {stageOptions.map((stage) => (
              <option key={stage.id} value={stage.id}>
                {stage.label}
                {stage.archived ? ' (archived)' : ''}
              </option>
            ))}
          </select>
        </label>
        <label style={{ display: 'grid', gap: 2, fontSize: 11, color: 'var(--color-neutral-600)' }}>
          Assignee
          <select
            className="input"
            style={{ padding: '3px 6px', fontSize: 12 }}
            value={ticket.assignee_id ?? ''}
            disabled={!ticket.can_assign}
            title={ticket.can_assign ? 'Assign this ticket' : manageReason}
            onChange={(event) => {
              const id = event.target.value || null;
              void update(
                { assignee_id: id },
                {
                  assignee_id: id ?? undefined,
                  assignee_name: people.find((person) => person.id === id)?.name,
                },
              );
            }}
          >
            <option value="">Unassigned</option>
            {people.map((person) => (
              <option key={person.id} value={person.id}>
                {personLabel(person.name, person.email)}
              </option>
            ))}
            {ticket.assignee_id && !people.some((person) => person.id === ticket.assignee_id) ? (
              <option value={ticket.assignee_id}>{ticket.assignee_name ?? 'Former member'}</option>
            ) : null}
          </select>
        </label>
        <label style={{ display: 'grid', gap: 2, fontSize: 11, color: 'var(--color-neutral-600)' }}>
          Due
          <input
            type="date"
            className="input"
            style={{ padding: '2px 6px', fontSize: 12 }}
            value={ticket.due_date ?? ''}
            disabled={!ticket.can_assign}
            title={ticket.can_assign ? 'When it must be resolved by' : manageReason}
            onChange={(event) =>
              void update(
                { due_date: event.target.value || null },
                { due_date: event.target.value || undefined },
              )
            }
          />
        </label>
      </div>

      <div
        style={{
          fontSize: 12,
          color: 'var(--color-neutral-700)',
          display: 'flex',
          gap: 'var(--space-3)',
          flexWrap: 'wrap',
        }}
      >
        <span>
          Raised by {ticket.opened_by || 'somebody'}, {formatStamp(ticket.opened_at)}
        </span>
        <span>
          {daysInStage(ticket)} day{daysInStage(ticket) === 1 ? '' : 's'} in{' '}
          {ticket.stage_label ?? 'this stage'}
        </span>
        {ticket.resolved_at ? <span>resolved {formatStamp(ticket.resolved_at)}</span> : null}
        {overdue ? <OverdueTag /> : null}
      </div>

      <Fields ticket={ticket} />

      {editing ? (
        <EditForm ticket={ticket} onDone={() => setEditing(false)} />
      ) : ticket.can_edit ? (
        <div>
          <button type="button" style={quietButton} onClick={() => setEditing(true)}>
            edit title and details
          </button>
        </div>
      ) : null}

      <div>
        <div className="kicker" style={{ fontSize: 11, marginBottom: 'var(--space-1)' }}>
          Conversation
        </div>
        {ticket.comments.length === 0 ? (
          <div style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>Nothing said yet.</div>
        ) : null}
        {ticket.comments.map((comment) => (
          <div
            key={comment.id}
            style={{
              padding: 'var(--space-2) 0',
              borderTop: '1px dashed var(--color-divider)',
              fontSize: 12,
            }}
          >
            <div style={{ color: 'var(--color-neutral-700)' }}>
              {comment.author}, {formatStamp(comment.created_at)}
              {comment.mentions_me ? ' · mentions you' : ''}
            </div>
            <div style={{ textWrap: 'pretty', wordBreak: 'break-word', whiteSpace: 'pre-wrap' }}>
              {withMentions(comment.body)}
            </div>
            {comment.mine ? (
              <button
                type="button"
                style={quietButton}
                onClick={() =>
                  void apply(null, () =>
                    send<Snapshot>(`/api/v1/discussions/comments/${comment.id}`, 'DELETE'),
                  )
                }
              >
                remove
              </button>
            ) : null}
          </div>
        ))}
        <Reply threadId={ticket.id} />
      </div>

      <div>
        <button type="button" style={quietButton} onClick={() => setShowHistory(!showHistory)}>
          {showHistory ? 'hide history' : `history (${ticket.history.length})`}
        </button>
        {showHistory ? (
          <ol
            style={{
              margin: 'var(--space-2) 0 0',
              paddingLeft: 18,
              fontSize: 12,
              color: 'var(--color-neutral-700)',
            }}
          >
            {ticket.history.map((event) => (
              <li key={event.id}>
                {event.what}
                {event.by ? ` — ${event.by}` : ''}, {formatStamp(event.at)}
              </li>
            ))}
          </ol>
        ) : null}
      </div>

      {ticket.can_archive ? (
        <div>
          <button
            type="button"
            style={quietButton}
            onClick={() => {
              if (
                !window.confirm(
                  `Archive #${ticket.number} "${ticket.topic}"?\n\nIt leaves the board. Everything said on it is kept.`,
                )
              ) {
                return;
              }
              void apply(null, () => send<Snapshot>(`/api/v1/discussions/threads/${ticket.id}`, 'DELETE'));
            }}
          >
            archive this ticket
          </button>
        </div>
      ) : null}
    </div>
  );
}

/** What this type of ticket carries beyond a title. */
function Fields({ ticket }: { ticket: ThreadView }) {
  const rows: [string, React.ReactNode][] = [];
  if (ticket.type === 'delay') {
    rows.push(['Delay', `${ticket.delay_days ?? 0} day${ticket.delay_days === 1 ? '' : 's'}`]);
    rows.push(['Cause', ticket.cause ?? '—']);
  }
  if (ticket.type === 'defect') {
    rows.push(['Phase', ticket.phase ?? '—']);
    rows.push([
      'Ticket',
      ticket.ticket_url ? (
        <a className="mono" href={ticket.ticket_url} target="_blank" rel="noreferrer noopener">
          {ticket.ticket_key}
        </a>
      ) : (
        'not linked'
      ),
    ]);
    rows.push([
      'Run',
      <span className="mono" key="run">
        {ticket.child_req_id || '—'}
      </span>,
    ]);
  }
  if (ticket.severity) rows.push(['Severity', ticket.severity]);
  if (rows.length === 0) return null;
  return (
    <div style={{ display: 'flex', gap: 'var(--space-4)', flexWrap: 'wrap', fontSize: 12 }}>
      {rows.map(([label, value]) => (
        <div key={label}>
          <div className="kicker" style={{ fontSize: 10 }}>
            {label}
          </div>
          <div>{value}</div>
        </div>
      ))}
    </div>
  );
}

function EditForm({ ticket, onDone }: { ticket: ThreadView; onDone: () => void }) {
  const { snapshot, apply } = useTracker();
  const [topic, setTopic] = useState(ticket.topic);
  const [type, setType] = useState<TicketType>(ticket.type);
  const [severity, setSeverity] = useState(ticket.severity ?? '');
  const [phase, setPhase] = useState<string>(ticket.phase ?? '');
  const [ticketKey, setTicketKey] = useState(ticket.ticket_key ?? '');
  const [childReqId, setChildReqId] = useState(ticket.child_req_id ?? '');
  const [delayDays, setDelayDays] = useState(ticket.delay_days == null ? '' : String(ticket.delay_days));
  const [cause, setCause] = useState(ticket.cause ?? '');
  const causes = snapshot.config.delay_causes ?? [];

  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        void apply(null, () =>
          send<Snapshot>(`/api/v1/tickets/${ticket.id}`, 'PATCH', {
            topic: topic.trim(),
            type,
            severity: severity || null,
            phase: type === 'defect' ? phase || null : null,
            ticket_key: type === 'defect' ? ticketKey.trim() || null : null,
            child_req_id: type === 'defect' ? childReqId.trim() || null : null,
            delay_days: type === 'delay' ? delayDays || null : null,
            cause: type === 'delay' ? cause || null : null,
          }),
        ).then((saved) => {
          if (saved) onDone();
        });
      }}
      style={{ display: 'grid', gap: 'var(--space-2)' }}
    >
      <input
        className="input"
        value={topic}
        maxLength={240}
        onChange={(event) => setTopic(event.target.value)}
        aria-label="Title"
      />
      <TypeFields
        type={type}
        setType={setType}
        severity={severity}
        setSeverity={setSeverity}
        phase={phase}
        setPhase={setPhase}
        phases={snapshot.config.phases}
        ticketKey={ticketKey}
        setTicketKey={setTicketKey}
        childReqId={childReqId}
        setChildReqId={setChildReqId}
        delayDays={delayDays}
        setDelayDays={setDelayDays}
        cause={cause}
        setCause={setCause}
        causes={causes}
      />
      <div style={{ display: 'flex', gap: 'var(--space-2)' }}>
        <button type="submit" className="btn btn-secondary">
          Save
        </button>
        <button type="button" className="btn" onClick={onDone}>
          Cancel
        </button>
      </div>
    </form>
  );
}

/** The type picker and the fields each type asks for. Shared by the new-ticket and edit forms. */
export function TypeFields(props: {
  type: TicketType;
  setType: (value: TicketType) => void;
  severity: string;
  setSeverity: (value: string) => void;
  phase: string;
  setPhase: (value: string) => void;
  phases: readonly string[];
  ticketKey: string;
  setTicketKey: (value: string) => void;
  childReqId: string;
  setChildReqId: (value: string) => void;
  delayDays: string;
  setDelayDays: (value: string) => void;
  cause: string;
  setCause: (value: string) => void;
  causes: readonly string[];
}) {
  const small = { padding: '3px 6px', fontSize: 12 } as const;
  return (
    <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap', alignItems: 'center' }}>
      <select
        className="input"
        style={{ ...small, width: 120 }}
        value={props.type}
        onChange={(event) => props.setType(event.target.value as TicketType)}
        aria-label="Type"
      >
        {TICKET_TYPES.map((option) => (
          <option key={option.value} value={option.value} title={option.hint}>
            {option.label}
          </option>
        ))}
      </select>
      <select
        className="input"
        style={{ ...small, width: 120 }}
        value={props.severity}
        onChange={(event) => props.setSeverity(event.target.value)}
        aria-label="Severity"
      >
        <option value="">{props.type === 'defect' ? 'Severity…' : 'No severity'}</option>
        {['High', 'Med', 'Low'].map((option) => (
          <option key={option} value={option}>
            {option}
          </option>
        ))}
      </select>
      {props.type === 'defect' ? (
        <>
          <select
            className="input"
            style={{ ...small, width: 150 }}
            value={props.phase}
            onChange={(event) => props.setPhase(event.target.value)}
            aria-label="Phase"
          >
            <option value="">Found in…</option>
            {props.phases.map((option) => (
              <option key={option} value={option}>
                {option}
              </option>
            ))}
          </select>
          <input
            className="input"
            style={{ ...small, width: 150 }}
            value={props.ticketKey}
            maxLength={40}
            onChange={(event) => props.setTicketKey(event.target.value)}
            placeholder="Ticket, e.g. CRAUT-2291"
            aria-label="Ticket key"
          />
          <input
            className="input"
            style={{ ...small, width: 120 }}
            value={props.childReqId}
            inputMode="numeric"
            onChange={(event) => props.setChildReqId(event.target.value)}
            placeholder="CHILD_REQ_ID"
            aria-label="CHILD_REQ_ID"
          />
        </>
      ) : null}
      {props.type === 'delay' ? (
        <>
          <input
            className="input"
            style={{ ...small, width: 100 }}
            type="number"
            min={0}
            max={3650}
            value={props.delayDays}
            onChange={(event) => props.setDelayDays(event.target.value)}
            placeholder="Days"
            aria-label="Days of delay"
          />
          <select
            className="input"
            style={{ ...small, width: 160 }}
            value={props.cause}
            onChange={(event) => props.setCause(event.target.value)}
            aria-label="Cause"
          >
            <option value="">Cause…</option>
            {props.causes.map((option) => (
              <option key={option} value={option}>
                {option}
              </option>
            ))}
          </select>
        </>
      ) : null}
    </div>
  );
}

function Reply({ threadId }: { threadId: string }) {
  const { apply } = useTracker();
  const [body, setBody] = useState('');
  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        if (!body.trim()) return;
        void apply(null, () =>
          send<Snapshot>(`/api/v1/discussions/threads/${threadId}/comments`, 'POST', { body: body.trim() }),
        ).then((result) => {
          if (result) setBody('');
        });
      }}
      style={{ display: 'flex', gap: 'var(--space-2)', paddingTop: 'var(--space-2)' }}
    >
      <input
        className="input"
        style={{ flex: 1 }}
        value={body}
        onChange={(event) => setBody(event.target.value)}
        placeholder="Reply — @name to bring somebody in"
        aria-label="Reply"
      />
      <button type="submit" className="btn btn-secondary">
        Reply
      </button>
    </form>
  );
}
