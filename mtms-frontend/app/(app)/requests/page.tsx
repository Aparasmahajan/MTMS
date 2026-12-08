'use client';

import { useCallback, useEffect, useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { RequestList } from '@/components/RequestList';
import { Chip, PageTitle } from '@/components/primitives';
import { ApiError, get } from '@/lib/client/api';
import type { Snapshot } from '@/lib/shared/views';
import { isOpenRequest, type RequestView } from '@/lib/shared/requests';

/**
 * What the organisation has asked of this project: release somebody, give somebody work, or a
 * note. For whoever manages people here. A request changes nothing by itself — make the change
 * on Access or the Schedule as usual, then mark it done.
 */
export default function RequestsPage() {
  const { snapshot, can, apply } = useTracker();
  const [requests, setRequests] = useState<RequestView[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [showAll, setShowAll] = useState(false);

  const allowed =
    can('assignment.manage') ||
    can('project.members.manage') ||
    can('allocation.manage') ||
    snapshot.me.is_super_admin ||
    (snapshot.me.organisation_permissions ?? []).includes('org.monitor');

  const load = useCallback(async () => {
    try {
      const { data } = await get<RequestView[]>('/api/v1/requests');
      setRequests(data);
      setError(null);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
    }
  }, []);

  useEffect(() => {
    if (allowed) void load();
  }, [allowed, load, snapshot.project.id]);

  /** The list, and the snapshot too, so the Admin menu's count follows. */
  const reload = useCallback(async () => {
    await load();
    await apply(null, () => get<Snapshot>('/api/v1/snapshot'));
  }, [load, apply]);

  if (!allowed) {
    return (
      <div className="page page-narrow">
        <PageTitle
          title="Requests"
          lede="Requests from the organisation go to whoever manages people on this project (assignment.manage or project.members.manage)."
        />
      </div>
    );
  }

  const open = (requests ?? []).filter(isOpenRequest);
  const shown = showAll ? requests ?? [] : open;

  return (
    <div className="page page-narrow">
      <PageTitle
        kicker={snapshot.project.key}
        title="Requests"
        lede="What the organisation has asked of this project, and shares of people's time asked of it or by it. Most requests change nothing by themselves: make the change as usual, then mark it done. Accepting a share moves the time at once."
      />
      <div style={{ display: 'flex', gap: 'var(--space-2)', marginBottom: 'var(--space-3)' }}>
        <Chip label={`Open (${open.length})`} active={!showAll} onClick={() => setShowAll(false)} />
        <Chip
          label={`All (${(requests ?? []).length})`}
          active={showAll}
          onClick={() => setShowAll(true)}
        />
      </div>
      {error ? (
        <div className="error-note" role="alert">
          {error}
        </div>
      ) : null}
      {!requests && !error ? <div className="lede">Loading…</div> : null}
      {requests ? (
        <RequestList
          requests={shown}
          onChanged={reload}
          showProject={false}
          empty={showAll ? 'No requests yet.' : 'Nothing open.'}
        />
      ) : null}
    </div>
  );
}
