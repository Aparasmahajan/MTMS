'use client';

import { Suspense, useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import { usePathname, useRouter, useSearchParams } from 'next/navigation';
import { AllocationPanel } from '@/components/AllocationPanel';
import { RequestList } from '@/components/RequestList';
import { TabBar } from '@/components/TabBar';
import { useTracker } from '@/components/TrackerProvider';
import { Bar, Chip, PageTitle, SectionHeading } from '@/components/primitives';
import { ApiError, get, send } from '@/lib/client/api';
import type { Snapshot } from '@/lib/shared/views';
import { formatStamp } from '@/lib/shared/views';
import { todayIso } from '@/lib/shared/tickets';
import {
  allocationLine,
  rangeLabel,
  type AllocationPerson,
  type AllocationsView,
} from '@/lib/shared/allocations';
import {
  formatHours,
  isFree,
  leaveSoon,
  weekStarts,
  workloadOf,
  type OversightAssignment,
  type OversightPerson,
  type OversightView,
} from '@/lib/shared/oversight';
import {
  isOpenRequest,
  namesPerson,
  REQUEST_KINDS,
  type RequestKind,
  type RequestView,
} from '@/lib/shared/requests';

/**
 * The organisation at a glance — every project and every person — for an Org admin or the super
 * admin. Facts only: there is no "overloaded" or "at risk" label, the reader judges.
 *
 * Every figure is counted by the service over the same projection each project's own screens
 * render, so a number here is the number that project's Overview, Schedule or Pipeline shows.
 */
const TABS = [
  { key: 'projects', label: 'Projects' },
  { key: 'people', label: 'People' },
  { key: 'workload', label: 'Workload' },
  { key: 'allocation', label: 'Allocation' },
  { key: 'person', label: 'Person' },
  { key: 'requests', label: 'Requests' },
] as const;

type Tab = (typeof TABS)[number]['key'];

export default function OrganisationPage() {
  return (
    <Suspense fallback={null}>
      <Organisation />
    </Suspense>
  );
}

function Organisation() {
  const { snapshot, apply } = useTracker();
  const router = useRouter();
  const pathname = usePathname();
  const params = useSearchParams();
  const requested = params.get('tab');
  const tab: Tab = TABS.some((entry) => entry.key === requested) ? (requested as Tab) : 'projects';
  const personId = params.get('person');

  const [view, setView] = useState<OversightView | null>(null);
  const [requests, setRequests] = useState<RequestView[]>([]);
  const [allocations, setAllocations] = useState<AllocationsView | null>(null);
  const [error, setError] = useState<string | null>(null);

  const allowed =
    snapshot.me.is_super_admin || (snapshot.me.organisation_permissions ?? []).includes('org.monitor');
  const mayRaise =
    snapshot.me.is_super_admin || (snapshot.me.organisation_permissions ?? []).includes('org.request');
  const seesAllocation =
    snapshot.me.is_super_admin ||
    (snapshot.me.organisation_permissions ?? []).includes('allocation.view');
  const tabs = useMemo(
    () => TABS.filter((entry) => entry.key !== 'allocation' || seesAllocation),
    [seesAllocation],
  );

  const loadAllocations = useCallback(async () => {
    if (!seesAllocation) return;
    const { data } = await get<AllocationsView>(`/api/v1/allocations?today=${todayIso()}`);
    setAllocations(data);
  }, [seesAllocation]);

  const loadRequests = useCallback(async () => {
    const { data } = await get<RequestView[]>('/api/v1/requests?scope=organisation');
    setRequests(data);
  }, []);

  const load = useCallback(async () => {
    try {
      const [{ data }] = await Promise.all([
        get<OversightView>(`/api/v1/organisation/oversight?today=${todayIso()}`),
        loadRequests(),
        loadAllocations(),
      ]);
      setView(data);
      setError(null);
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
    }
  }, [loadRequests, loadAllocations]);

  useEffect(() => {
    if (allowed) void load();
  }, [allowed, load]);

  function go(next: Tab, person?: string) {
    const query = new URLSearchParams();
    if (next !== 'projects') query.set('tab', next);
    if (person) query.set('person', person);
    const text = query.toString();
    router.replace(text ? `${pathname}?${text}` : pathname, { scroll: false });
  }

  async function openProject(projectId: string) {
    if (projectId === snapshot.project.id) {
      router.push('/');
      return;
    }
    const switched = await apply(null, () =>
      send<Snapshot>('/api/v1/projects/select', 'POST', { project_id: projectId }),
    );
    if (switched) router.push('/');
  }

  if (!allowed) {
    return (
      <div className="page">
        <PageTitle
          title="Organisation"
          lede="Only an Org admin or the super admin sees every project and person (org.monitor, held across the organisation)."
        />
      </div>
    );
  }

  const person = view?.people.find((entry) => entry.user_id === personId) ?? null;

  return (
    <div className="page">
      <PageTitle
        kicker={snapshot.org.name}
        title="Organisation"
        lede="Every project and every person in the organisation. Figures only; you judge what they mean."
        actions={
          <button type="button" className="btn btn-secondary" onClick={() => void load()}>
            Refresh
          </button>
        }
      />

      <TabBar
        tabs={tabs}
        tab={tab}
        counts={
          view
            ? {
                projects: String(view.projects.length),
                people: String(view.people.length),
                requests: String(requests.filter(isOpenRequest).length),
              }
            : {}
        }
        onChange={(next) => go(next, next === 'person' ? personId ?? undefined : undefined)}
        label="Organisation sections"
      />

      {error ? (
        <div className="error-note" role="alert">
          {error}
        </div>
      ) : null}
      {!view && !error ? <div className="lede">Loading…</div> : null}

      {view && tab === 'projects' ? (
        <ProjectsTab view={view} onOpen={(id) => void openProject(id)} />
      ) : null}
      {view && tab === 'people' ? (
        <PeopleTab view={view} allocations={allocations} onPick={(id) => go('person', id)} />
      ) : null}
      {view && tab === 'workload' ? (
        <WorkloadTab view={view} allocations={allocations} onPick={(id) => go('person', id)} />
      ) : null}
      {view && tab === 'allocation' ? (
        allocations ? (
          <AllocationPanel
            view={allocations}
            scope="organisation"
            onChanged={loadAllocations}
            onPick={(id) => go('person', id)}
          />
        ) : (
          <div className="lede">Loading…</div>
        )
      ) : null}
      {view && tab === 'person' ? (
        person ? (
          <PersonTab
            allocation={allocations?.people.find((entry) => entry.user_id === person.user_id) ?? null}
            allocationsToday={allocations?.today ?? null}
            view={view}
            person={person}
            onOpen={(id) => void openProject(id)}
            requests={requests.filter((request) => request.subject_user_id === person.user_id)}
            onRequestsChanged={loadRequests}
            onRaise={mayRaise ? () => go('requests', person.user_id) : undefined}
          />
        ) : (
          <div className="lede">Pick somebody on the People tab to see everything they are on.</div>
        )
      ) : null}
      {view && tab === 'requests' ? (
        <RequestsTab
          view={view}
          requests={requests}
          mayRaise={mayRaise}
          initialPerson={personId}
          onChanged={loadRequests}
        />
      ) : null}
    </div>
  );
}

// ---------------------------------------------------------------------------
// Projects
// ---------------------------------------------------------------------------

function ProjectsTab({ view, onOpen }: { view: OversightView; onOpen: (id: string) => void }) {
  const [showArchived, setShowArchived] = useState(false);
  const rows = view.projects.filter((project) => showArchived || !project.archived);
  const archived = view.projects.filter((project) => project.archived).length;

  return (
    <>
      {archived ? (
        <div style={{ display: 'flex', gap: 'var(--space-2)', marginBottom: 'var(--space-3)' }}>
          <Chip
            label={`Show ${archived} archived`}
            active={showArchived}
            onClick={() => setShowArchived((current) => !current)}
          />
        </div>
      ) : null}
      <table className="table">
        <thead>
          <tr>
            <th style={{ width: 170 }}>Project</th>
            <th style={{ width: 200 }}>Readiness</th>
            <th>Where the work is</th>
            <th style={{ width: 70 }}>Late</th>
            <th style={{ width: 110 }}>Tickets</th>
            <th style={{ width: 90 }}>Overdue work</th>
            <th style={{ width: 70 }}>People</th>
            <th style={{ width: 130 }}>Last change</th>
          </tr>
        </thead>
        <tbody>
          {rows.length === 0 ? (
            <NoRows span={8}>No projects yet.</NoRows>
          ) : (
            rows.map((project) => (
              <tr
                key={project.id}
                onClick={() => onOpen(project.id)}
                style={{ cursor: 'pointer' }}
                title={`Open ${project.key}`}
              >
                <td>
                  <div style={{ fontFamily: 'var(--font-heading)', letterSpacing: '.06em' }}>
                    {project.key}
                    {project.archived ? (
                      <span className="tag tag-outline" style={{ marginLeft: 6 }}>
                        archived
                      </span>
                    ) : null}
                  </div>
                  <div style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                    {project.name}
                  </div>
                </td>
                <td>
                  {project.sub_modules === 0 ? (
                    <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                      {project.configured ? 'Nothing added yet' : 'Not configured'}
                    </span>
                  ) : (
                    <>
                      <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                        <Bar percent={project.readiness} />
                        <span className="mono" style={{ fontSize: 12 }}>
                          {project.readiness}%
                        </span>
                      </div>
                      <div style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                        {project.fully_done} of {project.sub_modules} in prod ·{' '}
                        {project.not_started} not started
                      </div>
                    </>
                  )}
                </td>
                <td style={{ fontSize: 12 }}>
                  {project.stages.length === 0 ? (
                    <span style={{ color: 'var(--color-neutral-600)' }}>No process stages</span>
                  ) : (
                    project.stages
                      .filter((stage) => stage.count > 0)
                      .map((stage) => `${stage.label} ${stage.count}`)
                      .join(' · ') || <span style={{ color: 'var(--color-neutral-600)' }}>—</span>
                  )}
                </td>
                <td className="mono">{project.late || '—'}</td>
                <td style={{ fontSize: 12 }}>
                  {project.open_tickets} open
                  {project.overdue_tickets ? (
                    <div style={{ fontWeight: 600 }}>{project.overdue_tickets} overdue</div>
                  ) : null}
                </td>
                <td className="mono">{project.overdue_assignments || '—'}</td>
                <td className="mono">{project.people}</td>
                <td style={{ fontSize: 12, color: 'var(--color-neutral-700)' }}>
                  {project.last_activity ? formatStamp(project.last_activity) : '—'}
                </td>
              </tr>
            ))
          )}
        </tbody>
      </table>
    </>
  );
}

// ---------------------------------------------------------------------------
// People
// ---------------------------------------------------------------------------

type PeopleFilter = 'all' | 'free' | 'leave';

function PeopleTab({
  view,
  allocations,
  onPick,
}: {
  view: OversightView;
  allocations: AllocationsView | null;
  onPick: (id: string) => void;
}) {
  const allocated = useMemo(
    () => new Map((allocations?.people ?? []).map((person) => [person.user_id, person])),
    [allocations],
  );
  const [minFree, setMinFree] = useState(0);
  const [filter, setFilter] = useState<PeopleFilter>('all');
  const [project, setProject] = useState('');
  const [search, setSearch] = useState('');

  const rows = useMemo(() => {
    const needle = search.trim().toLowerCase();
    return view.people.filter((person) => {
      if (filter === 'free' && !isFree(person)) return false;
      if (filter === 'leave' && leaveSoon(person, view.today).length === 0) return false;
      if (minFree && (allocated.get(person.user_id)?.free_today ?? 100) < minFree) return false;
      if (
        project &&
        !person.org_wide_role &&
        !person.projects.some((entry) => entry.project_id === project)
      ) {
        return false;
      }
      if (
        needle &&
        !person.display_name.toLowerCase().includes(needle) &&
        !person.email.toLowerCase().includes(needle)
      ) {
        return false;
      }
      return true;
    });
  }, [view.people, view.today, filter, project, search, minFree, allocated]);

  return (
    <>
      <div
        style={{
          display: 'flex',
          gap: 'var(--space-2)',
          alignItems: 'center',
          flexWrap: 'wrap',
          marginBottom: 'var(--space-3)',
        }}
      >
        <Chip label="Everybody" active={filter === 'all'} onClick={() => setFilter('all')} />
        <Chip
          label="Not on anything"
          active={filter === 'free'}
          onClick={() => setFilter('free')}
        />
        <Chip label="On leave" active={filter === 'leave'} onClick={() => setFilter('leave')} />
        {allocations ? (
          <select
            className="input"
            style={{ height: 30, fontSize: 12, width: 150 }}
            value={minFree}
            onChange={(event) => setMinFree(Number(event.target.value))}
            aria-label="Free time at least"
          >
            <option value={0}>Any allocation</option>
            <option value={20}>At least 20% free</option>
            <option value={50}>At least 50% free</option>
            <option value={100}>Wholly free</option>
          </select>
        ) : null}
        <select
          className="input"
          style={{ height: 30, fontSize: 12, width: 180 }}
          value={project}
          onChange={(event) => setProject(event.target.value)}
          aria-label="Only people on one project"
        >
          <option value="">Every project</option>
          {view.projects.map((entry) => (
            <option key={entry.id} value={entry.id}>
              {entry.key}
            </option>
          ))}
        </select>
        <input
          className="input"
          style={{ height: 30, fontSize: 12, width: 220 }}
          value={search}
          onChange={(event) => setSearch(event.target.value)}
          placeholder="Name or email"
          aria-label="Find a person"
        />
        <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          {rows.length} of {view.people.length}
        </span>
      </div>

      <table className="table">
        <thead>
          <tr>
            <th style={{ width: 230 }}>Person</th>
            <th>Projects and roles</th>
            <th style={{ width: 70 }}>Open</th>
            <th style={{ width: 90 }}>Due this week</th>
            <th style={{ width: 70 }}>Overdue</th>
            <th style={{ width: 120 }}>Hours this / last week</th>
            <th style={{ width: 160 }}>Leave</th>
            {allocations ? <th style={{ width: 190 }}>Allocated today</th> : null}
          </tr>
        </thead>
        <tbody>
          {rows.length === 0 ? (
            <NoRows span={allocations ? 8 : 7}>Nobody matches.</NoRows>
          ) : (
            rows.map((person) => (
              <tr
                key={person.user_id}
                onClick={() => onPick(person.user_id)}
                style={{ cursor: 'pointer' }}
                title={`Everything ${person.display_name} is on`}
              >
                <td>
                  <div>
                    {person.display_name}
                    {person.status === 'invited' ? (
                      <span className="tag tag-outline" style={{ marginLeft: 6 }}>
                        invited
                      </span>
                    ) : null}
                  </div>
                  <div className="mono" style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
                    {person.email}
                  </div>
                </td>
                <td style={{ fontSize: 12 }}>
                  <ProjectRoles person={person} />
                </td>
                <td className="mono">{person.active || '—'}</td>
                <td className="mono">{person.due_this_week || '—'}</td>
                <td className="mono" style={{ fontWeight: person.overdue ? 600 : 400 }}>
                  {person.overdue || '—'}
                </td>
                <td className="mono">
                  {formatHours(person.hours_this_week)} / {formatHours(person.hours_last_week)}
                </td>
                <td style={{ fontSize: 12 }}>
                  <LeaveSoonCell person={person} today={view.today} />
                </td>
                {allocations ? (
                  <td className="mono" style={{ fontSize: 11 }}>
                    {allocated.has(person.user_id)
                      ? allocationLine(allocated.get(person.user_id)!, allocations.today)
                      : '—'}
                  </td>
                ) : null}
              </tr>
            ))
          )}
        </tbody>
      </table>
    </>
  );
}

function LeaveSoonCell({ person, today }: { person: OversightPerson; today: string }) {
  const soon = leaveSoon(person, today);
  if (person.on_leave_today) return <strong>Today</strong>;
  return soon[0] ? <span>from {soon[0].start_date}</span> : <>—</>;
}

function ProjectRoles({ person }: { person: OversightPerson }) {
  if (!person.org_wide_role && person.projects.length === 0) {
    return <span style={{ color: 'var(--color-neutral-600)' }}>No project</span>;
  }
  return (
    <>
      {person.org_wide_role ? (
        <div>
          <strong>All projects</strong> · {person.org_wide_role}
        </div>
      ) : null}
      {person.projects.map((entry) => (
        <div key={entry.project_id}>
          {entry.project_key} · {entry.role}
        </div>
      ))}
    </>
  );
}

// ---------------------------------------------------------------------------
// Workload
// ---------------------------------------------------------------------------

const WEEK_CHOICES = [4, 8, 12] as const;
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const LEAVE_HATCH = 'repeating-linear-gradient(45deg, rgba(181,71,8,.16) 0 3px, transparent 3px 7px)';

/** "7 Dec" */
function shortDate(date: string): string {
  return `${Number(date.slice(8, 10))} ${MONTHS[Number(date.slice(5, 7)) - 1]}`;
}

/** "3d", "½d", "2½d" */
function dayCount(days: number): string {
  const whole = Math.floor(days);
  const half = days - whole >= 0.5 ? '½' : '';
  return `${whole || half ? `${whole || ''}${half}` : '0'}d`;
}

/** Darker the more open assignments a week holds. A shade, not a verdict: nothing says "too many". */
function shadeFor(total: number): string | undefined {
  if (total <= 0) return undefined;
  if (total === 1) return 'var(--color-accent-100)';
  if (total === 2) return 'var(--color-accent-200)';
  return 'var(--color-accent-300)';
}

/**
 * Who is busy where, week by week: one row per person, one column per week, and in each cell
 * the open assignments that week touches, per project, with that person's leave hatched in.
 * Counted from the same assignments the Person tab draws, so the two always agree.
 */
function WorkloadTab({
  view,
  allocations,
  onPick,
}: {
  view: OversightView;
  allocations: AllocationsView | null;
  onPick: (id: string) => void;
}) {
  const allocated = useMemo(
    () => new Map((allocations?.people ?? []).map((person) => [person.user_id, person])),
    [allocations],
  );
  const [weekCount, setWeekCount] = useState<number>(8);
  const [project, setProject] = useState('');
  const [busyOnly, setBusyOnly] = useState(false);
  const [search, setSearch] = useState('');

  const weeks = useMemo(() => weekStarts(view.today, weekCount), [view.today, weekCount]);

  const rows = useMemo(() => {
    const needle = search.trim().toLowerCase();
    return view.people
      .filter(
        (person) =>
          !project ||
          person.projects.some((entry) => entry.project_id === project) ||
          person.assignments.some((entry) => entry.project_id === project),
      )
      .filter(
        (person) =>
          !needle ||
          person.display_name.toLowerCase().includes(needle) ||
          person.email.toLowerCase().includes(needle),
      )
      .map((person) => workloadOf(person, weeks, view.today, project || undefined))
      .filter((row) => !busyOnly || row.weeks.some((week) => week.total > 0) || row.undated.length > 0)
      .sort((a, b) => a.person.display_name.localeCompare(b.person.display_name));
  }, [view.people, view.today, weeks, project, busyOnly, search]);

  const freeThisWeek = rows.filter((row) => row.weeks[0]?.total === 0 && row.weeks[0]?.leave_days === 0).length;
  const awayThisWeek = rows.filter((row) => (row.weeks[0]?.leave_days ?? 0) > 0).length;

  return (
    <>
      <div
        style={{
          display: 'flex',
          gap: 'var(--space-2)',
          alignItems: 'center',
          flexWrap: 'wrap',
          marginBottom: 'var(--space-3)',
        }}
      >
        {WEEK_CHOICES.map((count) => (
          <Chip
            key={count}
            label={`${count} weeks`}
            active={weekCount === count}
            onClick={() => setWeekCount(count)}
          />
        ))}
        <Chip
          label="Only people with work"
          active={busyOnly}
          onClick={() => setBusyOnly((value) => !value)}
        />
        <select
          className="input"
          style={{ height: 30, fontSize: 12, width: 180 }}
          value={project}
          onChange={(event) => setProject(event.target.value)}
          aria-label="Only one project's work"
        >
          <option value="">Every project</option>
          {view.projects
            .filter((entry) => !entry.archived)
            .map((entry) => (
              <option key={entry.id} value={entry.id}>
                {entry.key}
              </option>
            ))}
        </select>
        <input
          className="input"
          style={{ height: 30, fontSize: 12, width: 200 }}
          value={search}
          onChange={(event) => setSearch(event.target.value)}
          placeholder="Name or email"
          aria-label="Find a person"
        />
        <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          {rows.length} people · this week {freeThisWeek} with nothing due, {awayThisWeek} with leave
        </span>
      </div>

      <div style={{ overflowX: 'auto' }}>
        <table className="table" style={{ minWidth: 260 + 120 * (weeks.length + 1) }} data-workload>
          <thead>
            <tr>
              <th
                style={{
                  width: 220,
                  position: 'sticky',
                  left: 0,
                  background: 'var(--color-surface)',
                  zIndex: 1,
                }}
              >
                Person
              </th>
              {weeks.map((start, index) => (
                <th key={start} style={{ width: 120, whiteSpace: 'nowrap' }}>
                  {index === 0 ? 'This week' : `w/c ${shortDate(start)}`}
                  {index === 0 ? (
                    <div style={{ fontWeight: 400, fontSize: 11 }}>w/c {shortDate(start)}</div>
                  ) : null}
                </th>
              ))}
              <th style={{ width: 120 }} title="Open work with no due date: on their plate, in no week">
                No due date
              </th>
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 ? (
              <NoRows span={weeks.length + 2}>Nobody matches.</NoRows>
            ) : (
              rows.map((row) => (
                <tr
                  key={row.person.user_id}
                  onClick={() => onPick(row.person.user_id)}
                  style={{ cursor: 'pointer' }}
                  title={`Everything ${row.person.display_name} is on`}
                  data-person={row.person.email}
                >
                  <td
                    style={{
                      position: 'sticky',
                      left: 0,
                      background: 'var(--color-surface)',
                      zIndex: 1,
                    }}
                  >
                    <div>{row.person.display_name}</div>
                    <div className="mono" style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
                      {row.person.email}
                    </div>
                    {allocations && allocated.has(row.person.user_id) ? (
                      <div
                        className="mono"
                        style={{ fontSize: 11, color: 'var(--color-accent-700)' }}
                        title="Allocated today: each project's share, and what is free"
                      >
                        {allocationLine(allocated.get(row.person.user_id)!, allocations.today)}
                      </div>
                    ) : null}
                  </td>
                  {row.weeks.map((week) => {
                    const shade = shadeFor(week.total);
                    const background =
                      week.leave_days > 0
                        ? shade
                          ? `${LEAVE_HATCH}, ${shade}`
                          : LEAVE_HATCH
                        : shade;
                    return (
                      <td
                        key={week.start}
                        data-week={week.start}
                        data-total={week.total}
                        style={{ background, fontSize: 12, verticalAlign: 'top', lineHeight: 1.4 }}
                        title={
                          `${week.total} open assignment${week.total === 1 ? '' : 's'}` +
                          (week.leave_days ? ` · ${dayCount(week.leave_days)} leave` : '')
                        }
                      >
                        {week.projects.map((entry) => (
                          <div key={entry.project_key}>
                            <span style={{ fontFamily: 'var(--font-heading)', letterSpacing: '.06em' }}>
                              {entry.project_key}
                            </span>{' '}
                            <span className="mono">{entry.count}</span>
                            {entry.overdue ? (
                              <span style={{ color: 'var(--color-danger)' }}> · {entry.overdue} late</span>
                            ) : null}
                          </div>
                        ))}
                        {week.leave_days ? (
                          <div style={{ color: 'var(--color-warning)', fontWeight: 600 }}>
                            Leave {dayCount(week.leave_days)}
                          </div>
                        ) : null}
                        {week.total === 0 && !week.leave_days ? (
                          <span style={{ color: 'var(--color-neutral-400)' }}>—</span>
                        ) : null}
                      </td>
                    );
                  })}
                  <td style={{ fontSize: 12, verticalAlign: 'top' }}>
                    {row.undated.length === 0 ? (
                      <span style={{ color: 'var(--color-neutral-400)' }}>—</span>
                    ) : (
                      row.undated.map((entry) => (
                        <div key={entry.project_key}>
                          <span style={{ fontFamily: 'var(--font-heading)', letterSpacing: '.06em' }}>
                            {entry.project_key}
                          </span>{' '}
                          <span className="mono">{entry.count}</span>
                        </div>
                      ))
                    )}
                  </td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>

      <div
        style={{
          display: 'flex',
          gap: 'var(--space-4)',
          flexWrap: 'wrap',
          fontSize: 12,
          color: 'var(--color-neutral-600)',
          marginTop: 'var(--space-3)',
        }}
      >
        <span>Each cell: open assignments that week touches, per project (planned start → due date).</span>
        <span>Darker: more assignments.</span>
        <span>
          <span style={{ display: 'inline-block', width: 14, height: 10, background: LEAVE_HATCH, verticalAlign: 'middle' }} />{' '}
          leave (Mon–Fri days)
        </span>
        <span>Late work stays in this week until it is done.</span>
      </div>
    </>
  );
}

// ---------------------------------------------------------------------------
// Person
// ---------------------------------------------------------------------------

function PersonTab({
  view,
  person,
  onOpen,
  requests,
  onRequestsChanged,
  onRaise,
  allocation,
  allocationsToday,
}: {
  allocation: AllocationPerson | null;
  allocationsToday: string | null;
  view: OversightView;
  person: OversightPerson;
  onOpen: (id: string) => void;
  requests: RequestView[];
  onRequestsChanged: () => Promise<void>;
  /** Absent when the reader may not send requests. */
  onRaise?: () => void;
}) {
  const open = person.assignments.filter((assignment) => assignment.status !== 'done');
  const done = person.assignments.length - open.length;
  const soon = leaveSoon(person, view.today);

  return (
    <>
      <div style={{ marginBottom: 'var(--space-4)' }}>
        <h2 style={{ margin: 0 }}>{person.display_name}</h2>
        <div className="mono" style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          {person.email}
        </div>
        <div style={{ fontSize: 13, marginTop: 'var(--space-2)' }}>
          <ProjectRoles person={person} />
        </div>
        <div style={{ fontSize: 13, marginTop: 'var(--space-2)', color: 'var(--color-neutral-700)' }}>
          {person.active} open · {person.due_this_week} due this week · {person.overdue} overdue ·{' '}
          {formatHours(person.hours_this_week)}h this week, {formatHours(person.hours_last_week)}h
          last week
        </div>
      </div>

      <SectionHeading first>Assignments across every project</SectionHeading>
      {open.length === 0 ? (
        <div className="lede">Nothing open{done ? ` (${done} done)` : ''}.</div>
      ) : (
        <Timeline today={view.today} assignments={open} onOpen={onOpen} />
      )}

      {allocation && allocationsToday ? (
        <>
          <SectionHeading>Allocation</SectionHeading>
          <div className="mono" style={{ fontSize: 12, marginBottom: 'var(--space-2)' }}>
            Today: {allocationLine(allocation, allocationsToday)}
          </div>
          {allocation.rows.length === 0 ? (
            <div className="lede">No project holds any of {person.display_name}&apos;s time.</div>
          ) : (
            <ul style={{ margin: 0, paddingLeft: 18, fontSize: 13 }}>
              {allocation.rows.map((row, index) => (
                <li key={`${row.project_id}-${row.from_date}-${index}`}>
                  {row.project_key} · {row.percent}% · {rangeLabel(row)} · set by {row.set_by}
                  {row.note ? ` · ${row.note}` : ''}
                </li>
              ))}
            </ul>
          )}
        </>
      ) : null}

      <SectionHeading>Leave, next two weeks</SectionHeading>
      {soon.length === 0 ? (
        <div className="lede">None recorded.</div>
      ) : (
        <ul style={{ margin: 0, paddingLeft: 18, fontSize: 13 }}>
          {soon.map((leave, index) => (
            <li key={`${leave.project_key}-${leave.start_date}-${index}`}>
              {leave.start_date === leave.end_date
                ? leave.start_date
                : `${leave.start_date} to ${leave.end_date}`}{' '}
              · {leave.type}
              {leave.half_day ? ' · half day' : ''} · recorded in {leave.project_key}
            </li>
          ))}
        </ul>
      )}

      <SectionHeading>Requests about {person.display_name}</SectionHeading>
      {onRaise ? (
        <div style={{ marginBottom: 'var(--space-2)' }}>
          <button type="button" className="btn btn-secondary" onClick={onRaise}>
            Send a request about {person.display_name}
          </button>
        </div>
      ) : null}
      <RequestList requests={requests} onChanged={onRequestsChanged} empty="None." />

      <SectionHeading>Recent work log</SectionHeading>
      <table className="table">
        <thead>
          <tr>
            <th style={{ width: 100 }}>Date</th>
            <th style={{ width: 90 }}>Project</th>
            <th style={{ width: 260 }}>On</th>
            <th style={{ width: 60 }}>Hours</th>
            <th>Summary</th>
          </tr>
        </thead>
        <tbody>
          {person.recent_logs.length === 0 ? (
            <NoRows span={5}>Nothing logged recently.</NoRows>
          ) : (
            person.recent_logs.map((log, index) => (
              <tr key={`${log.work_date}-${index}`}>
                <td className="mono">{log.work_date}</td>
                <td>{log.project_key}</td>
                <td style={{ fontSize: 12 }}>{log.label}</td>
                <td className="mono">{log.hours == null ? '—' : formatHours(log.hours)}</td>
                <td style={{ fontSize: 13 }}>
                  {log.summary}
                  {log.blocker ? (
                    <div style={{ fontSize: 12, fontWeight: 600 }}>Blocked: {log.blocker}</div>
                  ) : null}
                </td>
              </tr>
            ))
          )}
        </tbody>
      </table>
    </>
  );
}

// ---------------------------------------------------------------------------
// Requests
// ---------------------------------------------------------------------------

function RequestsTab({
  view,
  requests,
  mayRaise,
  initialPerson,
  onChanged,
}: {
  view: OversightView;
  requests: RequestView[];
  mayRaise: boolean;
  initialPerson: string | null;
  onChanged: () => Promise<void>;
}) {
  const [showAll, setShowAll] = useState(false);
  const open = requests.filter(isOpenRequest);
  return (
    <>
      {mayRaise ? <RaiseForm view={view} initialPerson={initialPerson} onRaised={onChanged} /> : null}
      <SectionHeading first={!mayRaise}>Sent to projects</SectionHeading>
      <div style={{ display: 'flex', gap: 'var(--space-2)', marginBottom: 'var(--space-3)' }}>
        <Chip label={`Open (${open.length})`} active={!showAll} onClick={() => setShowAll(false)} />
        <Chip label={`All (${requests.length})`} active={showAll} onClick={() => setShowAll(true)} />
      </div>
      <RequestList
        requests={showAll ? requests : open}
        onChanged={onChanged}
        empty={showAll ? 'No requests yet.' : 'Nothing open.'}
      />
    </>
  );
}

/**
 * Ask a project's admins for something. Sends a notification to whoever manages people on that
 * project; nothing changes until they act.
 */
function RaiseForm({
  view,
  initialPerson,
  onRaised,
}: {
  view: OversightView;
  initialPerson: string | null;
  onRaised: () => Promise<void>;
}) {
  const subject = view.people.find((entry) => entry.user_id === initialPerson) ?? null;
  const live = view.projects.filter((project) => !project.archived);
  const [kind, setKind] = useState<RequestKind>(subject ? 'release' : 'note');
  const [personId, setPersonId] = useState(subject?.user_id ?? '');
  const [projectId, setProjectId] = useState(
    subject?.projects.length === 1 ? subject.projects[0]!.project_id : '',
  );
  const [note, setNote] = useState('');
  const [due, setDue] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [sent, setSent] = useState<string | null>(null);

  const people = useMemo(
    () =>
      view.people
        .filter((entry) => entry.status !== 'deactivated')
        .sort((a, b) => a.display_name.localeCompare(b.display_name)),
    [view.people],
  );

  async function submit() {
    setBusy(true);
    setError(null);
    setSent(null);
    try {
      await send('/api/v1/requests', 'POST', {
        project_id: projectId,
        kind,
        subject_user_id: namesPerson(kind) ? personId : null,
        note,
        due_date: due || null,
      });
      const key = view.projects.find((project) => project.id === projectId)?.key ?? 'the project';
      setSent(`Sent to ${key}'s admins.`);
      setNote('');
      setDue('');
      await onRaised();
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
    } finally {
      setBusy(false);
    }
  }

  const ready =
    projectId !== '' && note.trim() !== '' && (!namesPerson(kind) || personId !== '');

  return (
    <form
      className="bordered"
      style={{ padding: 'var(--space-3) var(--space-4)', display: 'grid', gap: 'var(--space-2)' }}
      onSubmit={(event) => {
        event.preventDefault();
        if (ready) void submit();
      }}
    >
      <div style={{ fontWeight: 600 }}>Send a request to a project</div>
      <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap', alignItems: 'center' }}>
        {REQUEST_KINDS.map((entry) => (
          <Chip
            key={entry.key}
            label={`${entry.label}: ${entry.hint.toLowerCase()}`}
            active={kind === entry.key}
            onClick={() => setKind(entry.key)}
          />
        ))}
      </div>
      <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap', alignItems: 'center' }}>
        <select
          className="input"
          style={{ height: 30, fontSize: 13, width: 220 }}
          value={projectId}
          onChange={(event) => setProjectId(event.target.value)}
          aria-label="Project"
        >
          <option value="">Project…</option>
          {live.map((project) => (
            <option key={project.id} value={project.id}>
              {project.key} · {project.name}
            </option>
          ))}
        </select>
        {namesPerson(kind) ? (
          <select
            className="input"
            style={{ height: 30, fontSize: 13, width: 300 }}
            value={personId}
            onChange={(event) => setPersonId(event.target.value)}
            aria-label="Person"
          >
            <option value="">Person…</option>
            {people.map((entry) => (
              <option key={entry.user_id} value={entry.user_id}>
                {entry.display_name} · {entry.email}
              </option>
            ))}
          </select>
        ) : null}
        <label style={{ fontSize: 12, display: 'flex', gap: 6, alignItems: 'center' }}>
          by
          <input
            type="date"
            className="input"
            style={{ height: 30, fontSize: 13 }}
            value={due}
            onChange={(event) => setDue(event.target.value)}
            aria-label="Wanted by"
          />
        </label>
      </div>
      <textarea
        className="input"
        rows={3}
        value={note}
        onChange={(event) => setNote(event.target.value)}
        placeholder="What you are asking for, and why"
        aria-label="Request"
        maxLength={2000}
      />
      <div style={{ display: 'flex', gap: 'var(--space-3)', alignItems: 'center' }}>
        <button type="submit" className="btn btn-primary" disabled={busy || !ready}>
          {busy ? 'Sending…' : 'Send'}
        </button>
        <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          It changes nothing by itself; the project&rsquo;s admins act on it and mark it done.
        </span>
      </div>
      {sent ? <div style={{ fontSize: 13 }}>{sent}</div> : null}
      {error ? (
        <div className="error-note" role="alert">
          {error}
        </div>
      ) : null}
    </form>
  );
}

function NoRows({ span, children }: { span: number; children: ReactNode }) {
  return (
    <tr>
      <td colSpan={span} style={{ color: 'var(--color-neutral-600)', fontSize: 13 }}>
        {children}
      </td>
    </tr>
  );
}

/** Days between two ISO dates. */
function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / 86_400_000);
}

/**
 * Open assignments on one date scale, like the Schedule bars: from the planned start (or the due
 * date, when there is none) to the due date, with today marked. Undated work is listed under it.
 */
function Timeline({
  today,
  assignments,
  onOpen,
}: {
  today: string;
  assignments: OversightAssignment[];
  onOpen: (projectId: string) => void;
}) {
  const dated = assignments.filter((assignment) => assignment.due_date);
  const undated = assignments.filter((assignment) => !assignment.due_date);
  const starts = dated.map((assignment) => assignment.planned_start ?? assignment.due_date ?? today);
  const ends = dated.map((assignment) => assignment.due_date as string);
  const first = [today, ...starts].sort()[0] as string;
  const last = [today, ...ends].sort().slice(-1)[0] as string;
  const span = Math.max(daysBetween(first, last), 1);
  const at = (date: string) => (daysBetween(first, date) / span) * 100;

  return (
    <div className="bordered" style={{ padding: 'var(--space-3) var(--space-4)' }}>
      <div
        style={{
          display: 'flex',
          justifyContent: 'space-between',
          fontSize: 11,
          color: 'var(--color-neutral-600)',
          marginLeft: 280,
          marginBottom: 4,
        }}
      >
        <span>{first}</span>
        <span>{last}</span>
      </div>
      {dated.map((assignment) => {
        const start = assignment.planned_start ?? (assignment.due_date as string);
        const overdue = (assignment.due_date as string) < today;
        return (
          <div
            key={assignment.owner_id}
            style={{ display: 'flex', alignItems: 'center', gap: 'var(--space-3)', minHeight: 26 }}
          >
            <button
              type="button"
              onClick={() => onOpen(assignment.project_id)}
              title={`Open ${assignment.project_key}`}
              style={{
                width: 268,
                flex: 'none',
                textAlign: 'left',
                border: 0,
                background: 'transparent',
                padding: 0,
                cursor: 'pointer',
                fontSize: 12,
                overflow: 'hidden',
                textOverflow: 'ellipsis',
                whiteSpace: 'nowrap',
              }}
            >
              <span style={{ fontWeight: 600 }}>{assignment.project_key}</span> · {assignment.label}
              <span style={{ color: 'var(--color-neutral-600)' }}> · {assignment.team}</span>
            </button>
            <div style={{ position: 'relative', flex: 1, height: 14 }}>
              <span
                aria-hidden
                style={{
                  position: 'absolute',
                  left: `${at(today)}%`,
                  top: -4,
                  bottom: -4,
                  width: 1,
                  background: 'var(--color-text)',
                  opacity: 0.4,
                }}
              />
              <span
                title={`${start} → ${assignment.due_date} · ${assignment.readiness}% ready${overdue ? ' · overdue' : ''}`}
                style={{
                  position: 'absolute',
                  left: `${at(start)}%`,
                  width: `max(${at(assignment.due_date as string) - at(start)}%, 4px)`,
                  top: 2,
                  height: 10,
                  background: overdue ? 'var(--color-text)' : 'var(--color-accent-500)',
                  border: overdue ? '1px solid var(--color-text)' : undefined,
                }}
              />
            </div>
            <span className="mono" style={{ fontSize: 11, width: 84, flex: 'none' }}>
              {assignment.due_date}
              {overdue ? ' !' : ''}
            </span>
          </div>
        );
      })}
      {undated.length ? (
        <div style={{ fontSize: 12, marginTop: 'var(--space-2)', color: 'var(--color-neutral-700)' }}>
          No dates: {undated.map((assignment) => `${assignment.project_key} · ${assignment.label}`).join('; ')}
        </div>
      ) : null}
    </div>
  );
}
