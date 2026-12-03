'use client';

import Link from 'next/link';
import { useState } from 'react';
import { Blueprint, EmptyRow, SectionHeading } from '@/components/primitives';
import { isOpen, isOverdue, ticketLabel, todayIso } from '@/lib/shared/tickets';
import type { ThreadView } from '@/lib/shared/views';
import { NewTicketForm } from './NewTicketForm';
import { OverdueTag, StageTag, TypeTag } from './TicketBits';
import { TicketDetail } from './TicketDetail';

/**
 * The tickets on one module, sub-module or sub-activity — questions, issues, delays, redesigns
 * and defects, each with a stage and an assignee.
 *
 * **Open to anyone who can see the project.** The person who knows why something is stuck is
 * very often not the person allowed to change it, and a ticket only the writers can raise is a
 * ticket that gets raised in a chat instead. Moving one is for its assignee or a ticket manager.
 */
export function TicketsPanel({
  scopeType,
  scopeId,
  threads,
  heading = 'Tickets',
  boardHref,
}: {
  scopeType: 'module' | 'sub_module' | 'sub_activity';
  scopeId: string;
  threads: ThreadView[];
  heading?: string;
  /** The board, filtered to this. */
  boardHref?: string;
}) {
  const [open, setOpen] = useState<string | null>(null);
  const [showClosed, setShowClosed] = useState(false);
  const today = todayIso();
  const closed = threads.filter((thread) => !isOpen(thread)).length;
  const shown = showClosed ? threads : threads.filter(isOpen);

  return (
    <>
      <SectionHeading>
        {heading}
        {threads.some((thread) => thread.mentions_me) ? (
          <span className="tag tag-accent" style={{ marginLeft: 'var(--space-2)', verticalAlign: 'middle' }}>
            you were mentioned
          </span>
        ) : null}
        {boardHref ? (
          <Link
            href={boardHref}
            style={{
              marginLeft: 'var(--space-3)',
              fontSize: 12,
              fontWeight: 400,
              textTransform: 'none',
              letterSpacing: 0,
            }}
          >
            on the board →
          </Link>
        ) : null}
      </SectionHeading>

      <Blueprint padded={false}>
        {shown.length === 0 ? (
          <EmptyRow>
            {threads.length === 0
              ? 'No tickets yet. Raise one for anything that needs answering or tracking — a question, a blocker, a delay, a defect.'
              : 'Nothing open.'}
          </EmptyRow>
        ) : null}

        {shown.map((thread) => {
          const expanded = open === thread.id;
          return (
            <div key={thread.id} style={{ borderBottom: '1px solid var(--color-divider)' }}>
              <button
                type="button"
                onClick={() => setOpen(expanded ? null : thread.id)}
                className="hoverable"
                aria-expanded={expanded}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 'var(--space-2)',
                  width: '100%',
                  padding: 'var(--space-3) var(--space-4)',
                  border: 0,
                  background: 'transparent',
                  textAlign: 'left',
                  color: 'inherit',
                  cursor: 'pointer',
                  flexWrap: 'wrap',
                }}
              >
                <span className="mono tabular" style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                  {ticketLabel(thread)}
                </span>
                <TypeTag type={thread.type} />
                <span style={{ flex: 1, fontSize: 13, minWidth: 160, wordBreak: 'break-word' }}>
                  {thread.topic}
                  {thread.mentions_me ? (
                    <span className="tag tag-accent" style={{ marginLeft: 'var(--space-2)' }}>
                      @you
                    </span>
                  ) : null}
                </span>
                {isOverdue(thread, today) ? <OverdueTag /> : null}
                <StageTag ticket={thread} />
                <span style={{ fontSize: 11, color: 'var(--color-neutral-600)', flex: 'none' }}>
                  {thread.assignee_name ?? 'unassigned'} · {thread.comments.length}{' '}
                  {thread.comments.length === 1 ? 'comment' : 'comments'}
                </span>
              </button>
              {expanded ? (
                <div style={{ padding: '0 var(--space-4) var(--space-4)' }}>
                  <TicketDetail ticket={thread} />
                </div>
              ) : null}
            </div>
          );
        })}

        {closed > 0 ? (
          <div
            style={{
              padding: 'var(--space-2) var(--space-4)',
              borderBottom: '1px solid var(--color-divider)',
            }}
          >
            <button
              type="button"
              onClick={() => setShowClosed(!showClosed)}
              style={{
                fontSize: 12,
                color: 'var(--color-neutral-600)',
                border: 0,
                background: 'transparent',
                padding: 0,
                cursor: 'pointer',
              }}
            >
              {showClosed ? 'hide closed' : `show ${closed} closed`}
            </button>
          </div>
        ) : null}

        <div style={{ padding: 'var(--space-3) var(--space-4)' }}>
          <NewTicketForm scope={{ type: scopeType, id: scopeId }} />
        </div>
      </Blueprint>
    </>
  );
}
