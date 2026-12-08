'use client';

import { useCallback, useEffect, useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { AllocationPanel } from '@/components/AllocationPanel';
import { PageTitle } from '@/components/primitives';
import { ApiError, get } from '@/lib/client/api';
import type { AllocationsView } from '@/lib/shared/allocations';
import { todayIso } from '@/lib/shared/tickets';

/**
 * This project's share of each person's time, what they hold elsewhere, and who is free. For the
 * project's admins (allocation.view); nobody else sees allocation at all.
 */
export default function AllocationPage() {
  const { snapshot, can } = useTracker();
  const [view, setView] = useState<AllocationsView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const allowed = can('allocation.view') || snapshot.me.is_super_admin;

  const load = useCallback(async () => {
    try {
      const { data } = await get<AllocationsView>(`/api/v1/allocations?today=${todayIso()}`);
      setView(data);
      setError(null);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
    }
  }, []);

  useEffect(() => {
    if (allowed) void load();
  }, [allowed, load, snapshot.project.id]);

  if (!allowed) {
    return (
      <div className="page">
        <PageTitle
          title="Allocation"
          lede="How much of each person's time each project holds is shown to admins only (allocation.view)."
        />
      </div>
    );
  }

  return (
    <div className="page">
      <PageTitle
        kicker={snapshot.project.key}
        title="Allocation"
        lede="This project's share of each person, what other projects hold, and who has time free."
        actions={
          <button type="button" className="btn btn-secondary" onClick={() => void load()}>
            Refresh
          </button>
        }
      />
      {error ? (
        <div className="error-note" role="alert">
          {error}
        </div>
      ) : null}
      {!view && !error ? <div className="lede">Loading…</div> : null}
      {view ? (
        <AllocationPanel view={view} scope="project" projectId={snapshot.project.id} onChanged={load} />
      ) : null}
    </div>
  );
}
