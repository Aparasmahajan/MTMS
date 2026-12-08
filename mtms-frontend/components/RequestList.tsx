'use client';

import { useState } from 'react';
import { ApiError, send } from '@/lib/client/api';
import { formatStamp } from '@/lib/shared/views';
import { kindLabel, moveLabel, shareLine, type RequestView } from '@/lib/shared/requests';

/**
 * Requests as a list: what was asked, of which project, about whom, where it stands and who moved
 * it, and the replies. The buttons are the moves the service says this reader may make, so a
 * project admin sees Accept and Decline and an Org admin sees none.
 */
export function RequestList({
  requests,
  onChanged,
  empty,
  showProject = true,
}: {
  requests: RequestView[];
  /** Called after a move or reply, to load the list (and the badge) again. */
  onChanged: () => void | Promise<void>;
  empty: string;
  showProject?: boolean;
}) {
  if (requests.length === 0) {
    return <div className="lede">{empty}</div>;
  }
  return (
    <div style={{ display: 'grid', gap: 'var(--space-3)' }}>
      {requests.map((request) => (
        <RequestCard
          key={request.id}
          request={request}
          onChanged={onChanged}
          showProject={showProject}
        />
      ))}
    </div>
  );
}

function RequestCard({
  request,
  onChanged,
  showProject,
}: {
  request: RequestView;
  onChanged: () => void | Promise<void>;
  showProject: boolean;
}) {
  const [reply, setReply] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const closed = request.status === 'done' || request.status === 'declined';

  async function run(call: () => Promise<unknown>) {
    setBusy(true);
    setError(null);
    try {
      await call();
      await onChanged();
      return true;
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
      return false;
    } finally {
      setBusy(false);
    }
  }

  return (
    <div
      className="bordered"
      data-request={request.id}
      style={{ padding: 'var(--space-3) var(--space-4)', opacity: closed ? 0.75 : 1 }}
    >
      <div style={{ display: 'flex', alignItems: 'baseline', gap: 'var(--space-2)', flexWrap: 'wrap' }}>
        <strong>{kindLabel(request.kind)}</strong>
        {showProject ? (
          <span style={{ fontFamily: 'var(--font-heading)', letterSpacing: '.06em' }}>
            {request.project_key}
          </span>
        ) : null}
        {request.subject_name ? (
          <span>
            · {request.subject_name}{' '}
            <span className="mono" style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
              {request.subject_email}
            </span>
          </span>
        ) : null}
        <span
          className={request.status === 'open' ? 'tag' : 'tag tag-outline'}
          data-status={request.status}
          style={
            request.status === 'open'
              ? { background: 'var(--color-text)', color: 'var(--color-bg)' }
              : undefined
          }
        >
          {request.status}
        </span>
        {request.due_date ? (
          <span style={{ fontSize: 12, color: 'var(--color-neutral-700)' }}>by {request.due_date}</span>
        ) : null}
        <span style={{ flex: 1 }} />
        {request.next.map((status) => (
          <button
            key={status}
            type="button"
            className={status === 'declined' ? 'btn btn-secondary' : 'btn btn-primary'}
            disabled={busy}
            onClick={() =>
              void run(() => send(`/api/v1/requests/${request.id}/status`, 'PATCH', { status }))
            }
          >
            {request.kind === 'share' && status === 'accepted' ? 'Accept and give' : moveLabel(status)}
          </button>
        ))}
      </div>

      {shareLine(request) ? (
        <div style={{ fontSize: 13, marginTop: 'var(--space-2)', fontWeight: 600 }} data-share>
          {shareLine(request)}
        </div>
      ) : null}

      <div style={{ fontSize: 13, marginTop: 'var(--space-2)', whiteSpace: 'pre-wrap' }}>
        {request.note}
      </div>

      <div style={{ fontSize: 12, color: 'var(--color-neutral-600)', marginTop: 'var(--space-2)' }}>
        Sent by {request.raised_by}, {formatStamp(request.raised_at)}
        {request.status_by && request.status_at
          ? ` · ${request.status} by ${request.status_by}, ${formatStamp(request.status_at)}`
          : null}
      </div>

      {request.comments.length ? (
        <div
          style={{
            marginTop: 'var(--space-2)',
            paddingLeft: 'var(--space-3)',
            borderLeft: '2px solid var(--color-divider)',
            display: 'grid',
            gap: 'var(--space-1)',
          }}
        >
          {request.comments.map((comment, index) => (
            <div key={`${comment.at}-${index}`} style={{ fontSize: 13 }}>
              <strong>{comment.author}</strong>{' '}
              <span style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
                {formatStamp(comment.at)}
              </span>
              <div style={{ whiteSpace: 'pre-wrap' }}>{comment.body}</div>
            </div>
          ))}
        </div>
      ) : null}

      {request.can_reply ? (
        <form
          style={{ display: 'flex', gap: 'var(--space-2)', marginTop: 'var(--space-2)' }}
          onSubmit={async (event) => {
            event.preventDefault();
            if (!reply.trim()) return;
            if (await run(() => send(`/api/v1/requests/${request.id}/comments`, 'POST', { body: reply }))) {
              setReply('');
            }
          }}
        >
          <input
            className="input"
            style={{ flex: 1, height: 30, fontSize: 13 }}
            value={reply}
            onChange={(event) => setReply(event.target.value)}
            placeholder="Reply"
            aria-label="Reply"
            maxLength={2000}
          />
          <button type="submit" className="btn btn-secondary" disabled={busy || !reply.trim()}>
            Reply
          </button>
        </form>
      ) : null}

      {error ? (
        <div className="error-note" role="alert" style={{ marginTop: 'var(--space-2)' }}>
          {error}
        </div>
      ) : null}
    </div>
  );
}
