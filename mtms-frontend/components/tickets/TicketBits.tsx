'use client';

import type { CSSProperties } from 'react';
import { typeLabel } from '@/lib/shared/tickets';
import type { Snapshot, ThreadView, TicketType } from '@/lib/shared/views';

/** Small shared pieces of the ticket screens. */

const TYPE_STYLE: Record<TicketType, CSSProperties> = {
  defect: { background: 'var(--color-text)', color: 'var(--color-bg)' },
  delay: { background: 'var(--color-accent-200)', color: 'var(--color-accent-800)' },
  issue: { background: 'var(--color-neutral-200)', color: 'var(--color-neutral-800)' },
  redesign: { borderColor: 'var(--color-accent-800)', color: 'var(--color-accent-800)' },
  question: { borderColor: 'var(--color-neutral-400)', color: 'var(--color-neutral-700)' },
};

export function TypeTag({ type }: { type: TicketType }) {
  return (
    <span className="tag" style={{ fontSize: 11, ...TYPE_STYLE[type] }}>
      {typeLabel(type)}
    </span>
  );
}

export function StageTag({ ticket }: { ticket: Pick<ThreadView, 'stage_label' | 'stage_category'> }) {
  const style: CSSProperties =
    ticket.stage_category === 'closed'
      ? { background: 'var(--color-accent)', color: 'var(--color-bg)' }
      : ticket.stage_category === 'active'
        ? { background: 'var(--color-accent-200)', color: 'var(--color-accent-800)' }
        : { borderColor: 'var(--color-neutral-400)', color: 'var(--color-neutral-700)' };
  return (
    <span className="tag" style={{ fontSize: 11, ...style }}>
      {ticket.stage_label ?? 'Open'}
    </span>
  );
}

export function OverdueTag() {
  return (
    <span className="tag" style={{ fontSize: 11, background: 'var(--color-text)', color: 'var(--color-bg)' }}>
      overdue
    </span>
  );
}

/** Highlights an @name without rendering HTML — the server never sends markup and nor do we. */
export function withMentions(body: string) {
  return body.split(/(@[\w.-]+)/g).map((part, index) =>
    part.startsWith('@') ? (
      <strong key={index} style={{ color: 'var(--color-accent-800)' }}>
        {part}
      </strong>
    ) : (
      <span key={index}>{part}</span>
    ),
  );
}

/**
 * Applies a change to one ticket on the board list, for an optimistic render. The server's
 * snapshot replaces it a moment later, including the copies hanging off modules and sub-modules.
 */
export function patchTicket(snapshot: Snapshot, id: string, change: Partial<ThreadView>): Snapshot {
  return {
    ...snapshot,
    tickets: snapshot.tickets.map((ticket) => (ticket.id === id ? { ...ticket, ...change } : ticket)),
  };
}

export const quietButton: CSSProperties = {
  fontSize: 11,
  color: 'var(--color-neutral-600)',
  border: 0,
  background: 'transparent',
  padding: 0,
  cursor: 'pointer',
};
