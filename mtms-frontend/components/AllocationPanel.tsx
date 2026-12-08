'use client';

import { useMemo, useState, type ReactNode } from 'react';
import { Chip, SectionHeading } from '@/components/primitives';
import { ApiError, send } from '@/lib/client/api';
import {
  allocationLine,
  heldOn,
  holdersBetween,
  PERCENT_STEPS,
  rangeLabel,
  type AllocationPerson,
  type AllocationsView,
} from '@/lib/shared/allocations';

/**
 * How much of each person's time each project holds, and who is free.
 *
 * On a project (scope "project") it shows that project's people with their shares here and
 * elsewhere, and everybody with free time, so its admin can take free time or ask another project
 * for some of theirs. On the Organisation screen (scope "organisation") it shows everybody, and an
 * Org admin sets any project's share. What the service refuses is explained, never hidden.
 */
export function AllocationPanel({
  view,
  scope,
  projectId,
  onChanged,
  onPick,
}: {
  view: AllocationsView;
  scope: 'project' | 'organisation';
  /** The open project, for scope "project". */
  projectId?: string;
  onChanged: () => Promise<void> | void;
  /** Opens a person's page, where there is one. */
  onPick?: (userId: string) => void;
}) {
  const today = view.today;
  const keyOf = useMemo(() => new Map(view.projects.map((project) => [project.id, project.key])), [view.projects]);
  const here = projectId ? keyOf.get(projectId) ?? 'this project' : null;
  const managesHere = !!projectId && view.manageable.includes(projectId);

  const [editing, setEditing] = useState<{ person: AllocationPerson; project: string } | null>(null);
  const [asking, setAsking] = useState<AllocationPerson | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const [minFree, setMinFree] = useState(0);
  const [onDay, setOnDay] = useState(today);
  const [search, setSearch] = useState('');

  const needle = search.trim().toLowerCase();
  const matches = (person: AllocationPerson) =>
    !needle ||
    person.display_name.toLowerCase().includes(needle) ||
    person.email.toLowerCase().includes(needle);

  const team = useMemo(() => {
    if (scope === 'organisation' || !projectId) return view.people;
    return view.people.filter(
      (person) =>
        person.member_of.includes(projectId) || person.rows.some((row) => row.project_id === projectId),
    );
  }, [view.people, scope, projectId]);

  const free = useMemo(
    () =>
      view.people
        .map((person) => ({ person, free: Math.max(0, 100 - heldOn(person, onDay)) }))
        .filter((entry) => entry.free > 0 && entry.free >= minFree)
        .sort((a, b) => b.free - a.free || a.person.display_name.localeCompare(b.person.display_name)),
    [view.people, onDay, minFree],
  );

  async function done(message: string) {
    setEditing(null);
    setAsking(null);
    setNotice(message);
    await onChanged();
  }

  function openEditor(person: AllocationPerson) {
    setAsking(null);
    setNotice(null);
    const project =
      projectId && managesHere ? projectId : view.manageable.find((id) => person.rows.some((row) => row.project_id === id)) ?? view.manageable[0] ?? '';
    setEditing({ person, project });
  }

  function openAsk(person: AllocationPerson) {
    setEditing(null);
    setNotice(null);
    setAsking(person);
  }

  const mayEditAnything = view.manageable.length > 0;

  return (
    <div data-allocation={scope}>
      <p className="lede" style={{ marginTop: 0 }}>
        The share of each person&apos;s time a project holds, as agreed: set by hand, not counted from
        assignments. Whatever no project holds is free.{' '}
        {scope === 'project'
          ? managesHere
            ? `You can give ${here} free time; for time another project holds, ask it.`
            : `You can see this, but not set ${here}'s shares (allocation.manage).`
          : mayEditAnything
            ? view.may_over_allocate
              ? 'You can set any project’s share, and over-allocate when it is meant.'
              : 'You can set the shares of the projects you manage.'
            : 'You can see this, but not set shares (allocation.manage).'}
      </p>

      {notice ? (
        <div className="bordered" role="status" style={{ padding: 'var(--space-2) var(--space-3)', marginBottom: 'var(--space-3)', fontSize: 13 }}>
          {notice}
        </div>
      ) : null}

      {editing ? (
        <SetShareForm
          view={view}
          person={editing.person}
          initialProject={editing.project}
          fixedProject={scope === 'project' ? projectId : undefined}
          onCancel={() => setEditing(null)}
          onDone={done}
          onAsk={scope === 'project' && projectId ? () => openAsk(editing.person) : undefined}
        />
      ) : null}
      {asking && projectId ? (
        <AskForm
          view={view}
          person={asking}
          forProject={projectId}
          onCancel={() => setAsking(null)}
          onDone={done}
        />
      ) : null}

      <div style={{ display: 'flex', gap: 'var(--space-2)', alignItems: 'center', flexWrap: 'wrap', margin: 'var(--space-3) 0' }}>
        <input
          className="input"
          style={{ height: 30, fontSize: 12, width: 220 }}
          value={search}
          onChange={(event) => setSearch(event.target.value)}
          placeholder="Name or email"
          aria-label="Find a person"
        />
      </div>

      <SectionHeading first>{scope === 'project' ? `On ${here}` : 'Everybody'}</SectionHeading>
      <table className="table" data-allocation-team>
        <thead>
          <tr>
            <th style={{ width: 220 }}>Person</th>
            {scope === 'project' ? <th style={{ width: 80 }}>Here</th> : null}
            <th>Today</th>
            <th style={{ width: 70 }}>Free</th>
            <th>Shares, now and to come</th>
            <th style={{ width: 110 }} />
          </tr>
        </thead>
        <tbody>
          {team.filter(matches).length === 0 ? (
            <Empty span={scope === 'project' ? 6 : 5}>
              {scope === 'project' ? `Nobody is on ${here} or holds a share of it.` : 'Nobody matches.'}
            </Empty>
          ) : (
            team.filter(matches).map((person) => (
              <tr key={person.user_id} data-person={person.email}>
                <td>
                  <PersonCell person={person} onPick={onPick} />
                </td>
                {scope === 'project' && projectId ? (
                  <td className="mono">{heldOn(person, today, projectId) || '—'}</td>
                ) : null}
                <td style={{ fontSize: 12 }}>
                  <ShareBar person={person} day={today} />
                  <div className="mono" style={{ fontSize: 11, marginTop: 2 }}>
                    {allocationLine(person, today)}
                  </div>
                </td>
                <td className="mono" style={{ fontWeight: person.allocated_today > 100 ? 600 : 400 }}>
                  {person.allocated_today > 100 ? `−${person.allocated_today - 100}` : person.free_today}
                </td>
                <td style={{ fontSize: 12 }}>
                  {person.rows.length === 0 ? (
                    <span style={{ color: 'var(--color-neutral-500)' }}>none</span>
                  ) : (
                    person.rows.map((row, index) => (
                      <div key={`${row.project_id}-${row.from_date}-${index}`} title={`Set by ${row.set_by}`}>
                        <strong style={{ fontFamily: 'var(--font-heading)', letterSpacing: '.06em' }}>
                          {row.project_key}
                        </strong>{' '}
                        <span className="mono">{row.percent}%</span> · {rangeLabel(row)}
                        {row.note ? <span style={{ color: 'var(--color-neutral-600)' }}> · {row.note}</span> : null}
                      </div>
                    ))
                  )}
                </td>
                <td>
                  {(scope === 'project' ? managesHere : mayEditAnything) ? (
                    <button type="button" className="btn btn-secondary" onClick={() => openEditor(person)}>
                      Set share
                    </button>
                  ) : null}
                </td>
              </tr>
            ))
          )}
        </tbody>
      </table>

      <SectionHeading>Who is free</SectionHeading>
      <div style={{ display: 'flex', gap: 'var(--space-2)', alignItems: 'center', flexWrap: 'wrap', marginBottom: 'var(--space-3)' }}>
        {[0, 20, 50, 100].map((value) => (
          <Chip
            key={value}
            label={value === 0 ? 'Any free time' : value === 100 ? 'Wholly free' : `At least ${value}%`}
            active={minFree === value}
            onClick={() => setMinFree(value)}
          />
        ))}
        <label style={{ fontSize: 12, display: 'flex', alignItems: 'center', gap: 6 }}>
          on
          <input
            className="input"
            type="date"
            style={{ height: 30, fontSize: 12, width: 150 }}
            value={onDay}
            min={today}
            onChange={(event) => setOnDay(event.target.value || today)}
            aria-label="Free on"
          />
        </label>
      </div>
      <table className="table" data-allocation-free>
        <thead>
          <tr>
            <th style={{ width: 220 }}>Person</th>
            <th style={{ width: 80 }}>Free</th>
            <th>Held by</th>
            <th style={{ width: 230 }} />
          </tr>
        </thead>
        <tbody>
          {free.filter((entry) => matches(entry.person)).length === 0 ? (
            <Empty span={4}>Nobody has that much free time then.</Empty>
          ) : (
            free
              .filter((entry) => matches(entry.person))
              .map(({ person, free: freePercent }) => {
                const others = holdersBetween(person, onDay, null).filter((id) => id !== projectId);
                return (
                  <tr key={person.user_id} data-free={person.email}>
                    <td>
                      <PersonCell person={person} onPick={onPick} />
                    </td>
                    <td className="mono">{freePercent}%</td>
                    <td style={{ fontSize: 12 }}>{allocationLine(person, onDay)}</td>
                    <td>
                      <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap' }}>
                        {(scope === 'project' ? managesHere : mayEditAnything) ? (
                          <button type="button" className="btn btn-secondary" onClick={() => openEditor(person)}>
                            {scope === 'project' ? `Allocate to ${here}` : 'Set share'}
                          </button>
                        ) : null}
                        {scope === 'project' && managesHere && others.length ? (
                          <button type="button" className="btn btn-secondary" onClick={() => openAsk(person)}>
                            Ask for more…
                          </button>
                        ) : null}
                      </div>
                    </td>
                  </tr>
                );
              })
          )}
        </tbody>
      </table>
    </div>
  );
}

// ---------------------------------------------------------------------------

function PersonCell({ person, onPick }: { person: AllocationPerson; onPick?: (userId: string) => void }) {
  const name = onPick ? (
    <button
      type="button"
      onClick={() => onPick(person.user_id)}
      style={{ background: 'none', border: 0, padding: 0, color: 'var(--color-accent-700)', cursor: 'pointer', font: 'inherit' }}
    >
      {person.display_name}
    </button>
  ) : (
    person.display_name
  );
  return (
    <>
      <div>
        {name}
        {person.status === 'invited' ? (
          <span className="tag tag-outline" style={{ marginLeft: 6 }}>
            invited
          </span>
        ) : null}
      </div>
      <div className="mono" style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
        {person.email}
      </div>
    </>
  );
}

/** One bar per person: each project's share, then what is free. */
function ShareBar({ person, day }: { person: AllocationPerson; day: string }) {
  const shares = new Map<string, number>();
  for (const row of person.rows) {
    if (row.from_date <= day && (!row.to_date || row.to_date >= day)) {
      shares.set(row.project_key, (shares.get(row.project_key) ?? 0) + row.percent);
    }
  }
  const tones = ['var(--color-accent-600)', 'var(--color-accent-400)', 'var(--color-accent-800)', 'var(--color-accent-300)'];
  const entries = Array.from(shares.entries()).sort((a, b) => a[0].localeCompare(b[0]));
  const total = entries.reduce((sum, [, percent]) => sum + percent, 0);
  const scale = Math.max(100, total);
  return (
    <div
      style={{ display: 'flex', height: 8, width: 160, background: 'var(--color-neutral-200)', outline: total > 100 ? '1px solid var(--color-danger)' : undefined }}
      aria-hidden
    >
      {entries.map(([key, percent], index) => (
        <div key={key} title={`${key} ${percent}%`} style={{ width: `${(percent / scale) * 100}%`, background: tones[index % tones.length] }} />
      ))}
    </div>
  );
}

function Empty({ span, children }: { span: number; children: ReactNode }) {
  return (
    <tr>
      <td colSpan={span} style={{ color: 'var(--color-neutral-600)', fontSize: 13 }}>
        {children}
      </td>
    </tr>
  );
}

function useSubmit() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function run(call: () => Promise<unknown>): Promise<boolean> {
    setBusy(true);
    setError(null);
    try {
      await call();
      return true;
    } catch (caught) {
      setError(caught instanceof ApiError ? caught.message : 'Could not reach the server.');
      return false;
    } finally {
      setBusy(false);
    }
  }
  return { busy, error, run };
}

const FORM_STYLE = {
  padding: 'var(--space-3) var(--space-4)',
  marginBottom: 'var(--space-4)',
  display: 'grid',
  gap: 'var(--space-2)',
} as const;

function SetShareForm({
  view,
  person,
  initialProject,
  fixedProject,
  onCancel,
  onDone,
  onAsk,
}: {
  view: AllocationsView;
  person: AllocationPerson;
  initialProject: string;
  fixedProject?: string;
  onCancel: () => void;
  onDone: (message: string) => Promise<void>;
  onAsk?: () => void;
}) {
  const [project, setProject] = useState(fixedProject ?? initialProject);
  const [percent, setPercent] = useState(() => heldOn(person, view.today, fixedProject ?? initialProject));
  const [from, setFrom] = useState(view.today);
  const [to, setTo] = useState('');
  const [note, setNote] = useState('');
  const [over, setOver] = useState(false);
  const { busy, error, run } = useSubmit();
  const key = view.projects.find((entry) => entry.id === project)?.key ?? '—';

  async function submit() {
    const ok = await run(() =>
      send('/api/v1/allocations', 'POST', {
        user_id: person.user_id,
        project_id: project,
        percent,
        from_date: from,
        to_date: to || null,
        note,
        over_allocate: over,
        today: view.today,
      }),
    );
    if (ok) {
      await onDone(
        percent === 0
          ? `${key} no longer holds any of ${person.display_name}'s time ${to ? `from ${from} to ${to}` : `from ${from}`}.`
          : `${key} now holds ${percent}% of ${person.display_name} ${to ? `from ${from} to ${to}` : `from ${from}`}.`,
      );
    }
  }

  return (
    <div className="bordered" style={FORM_STYLE} data-allocation-form>
      <strong>
        {person.display_name}&apos;s share of {fixedProject ? key : 'a project'}
      </strong>
      <div style={{ fontSize: 12, color: 'var(--color-neutral-700)' }}>Today: {allocationLine(person, view.today)}</div>
      <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap', alignItems: 'center' }}>
        {fixedProject ? null : (
          <select
            className="input"
            style={{ height: 30, width: 150 }}
            value={project}
            onChange={(event) => {
              setProject(event.target.value);
              setPercent(heldOn(person, view.today, event.target.value));
            }}
            aria-label="Project"
          >
            {view.manageable.map((id) => (
              <option key={id} value={id}>
                {view.projects.find((entry) => entry.id === id)?.key ?? id}
              </option>
            ))}
          </select>
        )}
        <select
          className="input"
          style={{ height: 30, width: 110 }}
          value={percent}
          onChange={(event) => setPercent(Number(event.target.value))}
          aria-label="Share"
        >
          {PERCENT_STEPS.map((value) => (
            <option key={value} value={value}>
              {value === 0 ? 'None (0%)' : `${value}%`}
            </option>
          ))}
        </select>
        <label style={{ fontSize: 12 }}>
          from{' '}
          <input className="input" type="date" style={{ height: 30, width: 150 }} value={from} min={view.today} onChange={(event) => setFrom(event.target.value)} aria-label="From" />
        </label>
        <label style={{ fontSize: 12 }}>
          until{' '}
          <input className="input" type="date" style={{ height: 30, width: 150 }} value={to} min={from} onChange={(event) => setTo(event.target.value)} aria-label="Until (optional)" />
        </label>
        {to ? null : <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>no end</span>}
      </div>
      <input className="input" style={{ height: 30 }} value={note} onChange={(event) => setNote(event.target.value)} maxLength={300} placeholder="Why (optional)" aria-label="Note" />
      {view.may_over_allocate ? (
        <label style={{ fontSize: 12, display: 'flex', gap: 6, alignItems: 'center' }}>
          <input type="checkbox" checked={over} onChange={(event) => setOver(event.target.checked)} />
          Over-allocate if needed: take {person.display_name} past 100% on purpose
        </label>
      ) : null}
      {error ? (
        <div className="error-note" role="alert">
          {error}
          {onAsk && /free/.test(error) ? (
            <div style={{ marginTop: 'var(--space-2)' }}>
              <button type="button" className="btn btn-secondary" onClick={onAsk}>
                Ask for it instead…
              </button>
            </div>
          ) : null}
        </div>
      ) : null}
      <div style={{ display: 'flex', gap: 'var(--space-2)' }}>
        <button type="button" className="btn btn-primary" disabled={busy || !project || !from} onClick={() => void submit()}>
          Save
        </button>
        <button type="button" className="btn btn-secondary" onClick={onCancel}>
          Cancel
        </button>
      </div>
    </div>
  );
}

/** A share request: ask the project holding some of a person's time to give part of it here. */
function AskForm({
  view,
  person,
  forProject,
  onCancel,
  onDone,
}: {
  view: AllocationsView;
  person: AllocationPerson;
  forProject: string;
  onCancel: () => void;
  onDone: (message: string) => Promise<void>;
}) {
  const [from, setFrom] = useState(view.today);
  const [to, setTo] = useState('');
  const holders = holdersBetween(person, from, to || null).filter((id) => id !== forProject);
  const [giving, setGiving] = useState(holders[0] ?? '');
  const [percent, setPercent] = useState(10);
  const [note, setNote] = useState('');
  const { busy, error, run } = useSubmit();
  const keyOf = (id: string) => view.projects.find((entry) => entry.id === id)?.key ?? '—';
  const givingId = holders.includes(giving) ? giving : holders[0] ?? '';
  const heldThen = givingId ? heldOn(person, from, givingId) : 0;

  async function submit() {
    const ok = await run(() =>
      send('/api/v1/requests', 'POST', {
        project_id: givingId,
        kind: 'share',
        subject_user_id: person.user_id,
        note: note.trim() || `Can ${keyOf(forProject)} have ${percent}% of ${person.display_name}?`,
        share_project_id: forProject,
        share_percent: percent,
        share_from: from,
        share_to: to || null,
        today: view.today,
      }),
    );
    if (ok) {
      await onDone(
        `Asked ${keyOf(givingId)} for ${percent}% of ${person.display_name}. Its admins will see it under Requests; if they accept, the share moves at once.`,
      );
    }
  }

  return (
    <div className="bordered" style={FORM_STYLE} data-allocation-ask>
      <strong>
        Ask for {person.display_name}&apos;s time for {keyOf(forProject)}
      </strong>
      <div style={{ fontSize: 12, color: 'var(--color-neutral-700)' }}>On {from}: {allocationLine(person, from)}</div>
      <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap', alignItems: 'center' }}>
        <label style={{ fontSize: 12 }}>
          from{' '}
          <select className="input" style={{ height: 30, width: 130 }} value={givingId} onChange={(event) => setGiving(event.target.value)} aria-label="Project to ask">
            {holders.length === 0 ? <option value="">nobody holds any</option> : null}
            {holders.map((id) => (
              <option key={id} value={id}>
                {keyOf(id)}
              </option>
            ))}
          </select>
        </label>
        <select className="input" style={{ height: 30, width: 100 }} value={percent} onChange={(event) => setPercent(Number(event.target.value))} aria-label="Share">
          {PERCENT_STEPS.filter((value) => value > 0).map((value) => (
            <option key={value} value={value}>
              {value}%
            </option>
          ))}
        </select>
        <label style={{ fontSize: 12 }}>
          from{' '}
          <input className="input" type="date" style={{ height: 30, width: 150 }} value={from} min={view.today} onChange={(event) => setFrom(event.target.value || view.today)} aria-label="From" />
        </label>
        <label style={{ fontSize: 12 }}>
          until{' '}
          <input className="input" type="date" style={{ height: 30, width: 150 }} value={to} min={from} onChange={(event) => setTo(event.target.value)} aria-label="Until (optional)" />
        </label>
      </div>
      {givingId ? (
        <div style={{ fontSize: 12, color: 'var(--color-neutral-700)' }}>
          {keyOf(givingId)} holds {heldThen}% on {from}.
        </div>
      ) : null}
      <input className="input" style={{ height: 30 }} value={note} onChange={(event) => setNote(event.target.value)} maxLength={2000} placeholder="Why (optional)" aria-label="Note" />
      {error ? (
        <div className="error-note" role="alert">
          {error}
        </div>
      ) : null}
      <div style={{ display: 'flex', gap: 'var(--space-2)' }}>
        <button type="button" className="btn btn-primary" disabled={busy || !givingId} onClick={() => void submit()}>
          Send request
        </button>
        <button type="button" className="btn btn-secondary" onClick={onCancel}>
          Cancel
        </button>
      </div>
    </div>
  );
}
