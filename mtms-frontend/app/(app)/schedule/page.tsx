'use client';

import { useMemo, useState } from 'react';
import Link from 'next/link';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint, EmptyRow, PageTitle, SectionHeading } from '@/components/primitives';
import { PROCESS_STATUS_LABEL } from '@/lib/shared/process';
import {
  FLAG_HINT,
  FLAG_LABEL,
  STATUS_LABEL,
  addDays,
  flagsOf,
  isoDay,
  isWorkingDay,
  leaveOn,
  today,
  workOf,
  type Flag,
} from '@/lib/shared/schedule';
import type { AssignmentStatus, OwnerView, StepListView } from '@/lib/shared/views';
import { personLabel } from '@/lib/shared/views';
import { PersonName } from '@/components/PersonName';

/**
 * Planned against actual, per assignment, over a six-week window.
 *
 * Each row is one person on one thing. The pale bar is the plan (planned start → due), the dark
 * line underneath is what happened (started → finished, or → today), dots are days with work
 * logged, and hatched days are that person's leave or a holiday. Flags on the right say what
 * needs a lead's attention today.
 */

const WINDOW_DAYS = 42;

type Row = {
  key: string;
  href: string;
  label: string;
  team: string;
  person: OwnerView;
  percentDone: number;
  flags: Flag[];
  loggedDays: Set<string>;
  /** False when the reader cannot see this person's log, so "quiet" cannot be judged. */
  logsVisible: boolean;
};

function checklistPercent(lists: StepListView[], fallback: number): number {
  const total = lists.reduce((sum, list) => sum + list.entries.length, 0);
  if (total === 0) return fallback;
  const done = lists.reduce((sum, list) => sum + list.done_count, 0);
  return Math.round((done / total) * 100);
}

function mondayOf(date: string): string {
  return addDays(date, 1 - isoDay(date));
}

export default function SchedulePage() {
  const { snapshot, words } = useTracker();
  const work = workOf(snapshot);
  const me = snapshot.me.user_id;
  const now = today();

  const [start, setStart] = useState(() => addDays(mondayOf(now), -7));
  const [person, setPerson] = useState('');
  const [flagFilter, setFlagFilter] = useState<'all' | 'flagged' | Flag>('all');
  const [showDone, setShowDone] = useState(false);

  const days = useMemo(
    () => Array.from({ length: WINDOW_DAYS }, (_, index) => addDays(start, index)),
    [start],
  );
  const end = days[days.length - 1] ?? start;

  const rows = useMemo(() => {
    const logsByUserAndSub = new Map<string, Set<string>>();
    for (const log of work.logs) {
      const key = `${log.user_id}:${log.sub_module_id}`;
      if (!logsByUserAndSub.has(key)) logsByUserAndSub.set(key, new Set());
      logsByUserAndSub.get(key)!.add(log.work_date);
    }
    const latest = (dates: Set<string> | undefined) =>
      dates && dates.size ? Array.from(dates).sort().at(-1) ?? null : null;

    const list: Row[] = [];
    const push = (
      key: string,
      href: string,
      label: string,
      team: string,
      people: OwnerView[],
      percentDone: number,
      subModuleId: string | null,
    ) => {
      for (const owner of people) {
        const logged = subModuleId ? logsByUserAndSub.get(`${owner.user_id}:${subModuleId}`) ?? new Set<string>() : new Set<string>();
        const logsVisible = work.sees_all_logs || owner.user_id === me;
        const flags = flagsOf(
          { ...owner, user_id: owner.user_id },
          {
            lastLogDate: latest(logged),
            percentDone,
            work,
          },
          now,
        ).filter((flag) => flag !== 'quiet' || (logsVisible && subModuleId));
        list.push({ key: `${key}:${owner.owner_id}`, href, label, team, person: owner, percentDone, flags, loggedDays: logged, logsVisible });
      }
    };

    for (const module of snapshot.config.modules) {
      for (const group of module.owners) {
        push(`m${module.id}`, `/modules/${module.id}`, module.name, group.label, group.people, module.readiness, null);
      }
    }
    for (const subModule of snapshot.sub_modules) {
      const label = `${subModule.module_name} · ${subModule.name}`;
      const percent = checklistPercent(subModule.step_lists, subModule.readiness);
      for (const group of subModule.owners) {
        push(`s${subModule.id}`, `/sub-modules/${subModule.id}`, label, group.label, group.people, percent, subModule.id);
      }
      for (const sub of subModule.sub_activities) {
        const subPercent = checklistPercent(sub.step_lists, sub.readiness);
        for (const group of sub.owners) {
          push(`a${sub.id}`, `/sub-modules/${subModule.id}`, `${label} → ${sub.name}`, group.label, group.people, subPercent, subModule.id);
        }
      }
    }
    return list;
  }, [snapshot, work, me, now]);

  const people = useMemo(() => {
    const seen = new Map<string, string>();
    rows.forEach((row) =>
      seen.set(row.person.user_id, personLabel(row.person.display_name, row.person.email)),
    );
    return Array.from(seen.entries()).sort((a, b) => a[1].localeCompare(b[1]));
  }, [rows]);

  const counts: Record<Flag, number> = { slipping: 0, quiet: 0, at_risk: 0 };
  rows.forEach((row) => row.flags.forEach((flag) => counts[flag]++));

  const visible = rows
    .filter((row) => !person || row.person.user_id === person)
    .filter((row) => showDone || row.person.status !== 'done')
    .filter((row) =>
      flagFilter === 'all' ? true : flagFilter === 'flagged' ? row.flags.length > 0 : row.flags.includes(flagFilter),
    )
    .sort((a, b) => {
      if (b.flags.length !== a.flags.length) return b.flags.length - a.flags.length;
      return (a.person.due_date ?? '9999').localeCompare(b.person.due_date ?? '9999');
    });

  const pct = (date: string) => {
    const index = days.indexOf(date);
    if (index >= 0) return (index / WINDOW_DAYS) * 100;
    return date < start ? 0 : 100;
  };

  return (
    <>
      <PageTitle
        kicker={snapshot.project.name}
        title="Schedule"
        lede={`${counts.slipping} slipping, ${counts.at_risk} at risk, ${counts.quiet} quiet. Days off and leave are left out of every count.`}
        actions={
          <>
            <button type="button" className="btn btn-secondary" onClick={() => setStart(addDays(start, -14))}>
              ◀ 2 weeks
            </button>
            <button type="button" className="btn btn-secondary" onClick={() => setStart(addDays(mondayOf(now), -7))}>
              Today
            </button>
            <button type="button" className="btn btn-secondary" onClick={() => setStart(addDays(start, 14))}>
              2 weeks ▶
            </button>
          </>
        }
      />

      <div style={{ display: 'flex', gap: 'var(--space-2)', marginBottom: 'var(--space-4)', flexWrap: 'wrap', alignItems: 'center', fontSize: 13 }}>
        <select className="input" value={person} onChange={(event) => setPerson(event.target.value)} style={{ width: 280 }} aria-label="Person">
          <option value="">Everyone</option>
          {people.map(([id, name]) => (
            <option key={id} value={id}>
              {name}
            </option>
          ))}
        </select>
        <select className="input" value={flagFilter} onChange={(event) => setFlagFilter(event.target.value as typeof flagFilter)} style={{ width: 170 }} aria-label="Flags">
          <option value="all">All assignments</option>
          <option value="flagged">Anything flagged</option>
          <option value="slipping">Slipping</option>
          <option value="at_risk">At risk</option>
          <option value="quiet">Quiet</option>
        </select>
        <label style={{ display: 'inline-flex', gap: 6, alignItems: 'center' }}>
          <input type="checkbox" checked={showDone} onChange={(event) => setShowDone(event.target.checked)} />
          show done
        </label>
        <span style={{ marginLeft: 'auto', fontSize: 12, color: 'var(--color-neutral-600)' }}>
          {start} → {end}
          {work.sees_all_logs ? '' : ' · quiet is only judged on your own work'}
        </span>
      </div>

      <Blueprint padded={false}>
        <div style={{ overflowX: 'auto' }}>
          <div style={{ minWidth: 980 }}>
            <div style={{ ...gridRow, borderBottom: '1px solid var(--color-divider)', fontSize: 10, color: 'var(--color-neutral-600)' }}>
              <span style={{ padding: '6px 12px' }} className="kicker">
                Assignment
              </span>
              <span style={{ padding: '6px 0' }} className="kicker">
                Who
              </span>
              <div style={{ position: 'relative', height: 30 }}>
                {days.map((day, index) => (
                  <span
                    key={day}
                    style={{
                      position: 'absolute',
                      left: `${(index / WINDOW_DAYS) * 100}%`,
                      width: `${100 / WINDOW_DAYS}%`,
                      top: 0,
                      bottom: 0,
                      textAlign: 'center',
                      lineHeight: '30px',
                      background: isWorkingDay(day, work.settings) ? undefined : 'var(--color-neutral-100, rgba(0,0,0,.04))',
                      color: day === now ? 'var(--color-danger)' : undefined,
                      fontWeight: day === now ? 700 : 400,
                    }}
                    title={day}
                  >
                    {isoDay(day) === 1 || index === 0 ? day.slice(5).replace('-', '/') : ''}
                  </span>
                ))}
              </div>
              <span style={{ padding: '6px 12px' }} className="kicker">
                Flags
              </span>
            </div>

            {visible.length === 0 ? (
              <EmptyRow>
                {rows.length === 0
                  ? `Nobody is assigned to anything yet. Assign people on a ${words.module.lower} or ${words.subModule.lower}, or in Configure → Team & assignments.`
                  : 'Nothing matches these filters.'}
              </EmptyRow>
            ) : null}

            {visible.map((row) => {
              const owner = row.person;
              const planStart = owner.planned_start ?? owner.started_at?.slice(0, 10) ?? owner.due_date ?? null;
              const planEnd = owner.due_date ?? null;
              const actualStart = owner.started_at?.slice(0, 10) ?? null;
              const actualEnd = owner.finished_at?.slice(0, 10) ?? (owner.status === 'done' ? actualStart : now);
              const inWindow = (from: string | null, to: string | null) => !!from && !!to && to >= start && from <= end;
              return (
                <div key={row.key} style={{ ...gridRow, borderBottom: '1px solid var(--color-divider)', fontSize: 12 }}>
                  <div style={{ padding: '6px 12px', minWidth: 0 }}>
                    <Link href={row.href} style={{ color: 'inherit', wordBreak: 'break-word' }}>
                      {row.label}
                    </Link>
                    <div style={{ fontSize: 11, color: 'var(--color-neutral-600)' }}>
                      {row.team} · {STATUS_LABEL[owner.status as AssignmentStatus]} · {row.percentDone}% done
                    </div>
                  </div>
                  <span style={{ padding: '6px 0', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                    <PersonName userId={owner.user_id}>{owner.display_name}</PersonName>
                  </span>
                  <div style={{ position: 'relative', height: 36 }}>
                    {days.map((day, index) => {
                      const away = leaveOn(owner.user_id, day, work.leave);
                      const off = !isWorkingDay(day, work.settings);
                      if (!away && !off) return null;
                      return (
                        <span
                          key={day}
                          title={away ? `${away.type}${away.half_day ? ' (half day)' : ''} · ${day}` : undefined}
                          style={{
                            position: 'absolute',
                            left: `${(index / WINDOW_DAYS) * 100}%`,
                            width: `${100 / WINDOW_DAYS}%`,
                            top: 0,
                            bottom: 0,
                            background: away
                              ? 'repeating-linear-gradient(45deg, rgba(181,71,8,.18) 0 3px, transparent 3px 6px)'
                              : 'var(--color-neutral-100, rgba(0,0,0,.04))',
                          }}
                        />
                      );
                    })}
                    {inWindow(planStart, planEnd) ? (
                      <span
                        title={`Planned ${owner.planned_start ?? '—'} → ${owner.due_date ?? '—'}`}
                        style={{
                          position: 'absolute',
                          top: 8,
                          height: 12,
                          left: `${pct(planStart! < start ? start : planStart!)}%`,
                          width: `${Math.max(pct(planEnd! > end ? end : planEnd!) - pct(planStart! < start ? start : planStart!) + 100 / WINDOW_DAYS, 100 / WINDOW_DAYS)}%`,
                          background: row.flags.includes('slipping') ? 'rgba(180,35,24,.25)' : 'var(--color-accent-200)',
                          border: '1px solid var(--color-accent-400, rgba(0,0,0,.2))',
                        }}
                      />
                    ) : null}
                    {inWindow(actualStart, actualEnd) ? (
                      <span
                        title={`Actual ${actualStart} → ${owner.finished_at?.slice(0, 10) ?? 'ongoing'}`}
                        style={{
                          position: 'absolute',
                          top: 23,
                          height: 3,
                          left: `${pct(actualStart! < start ? start : actualStart!)}%`,
                          width: `${Math.max(pct(actualEnd! > end ? end : actualEnd!) - pct(actualStart! < start ? start : actualStart!) + 100 / WINDOW_DAYS, 100 / WINDOW_DAYS)}%`,
                          background: 'var(--color-text)',
                        }}
                      />
                    ) : null}
                    {Array.from(row.loggedDays)
                      .filter((day) => day >= start && day <= end)
                      .map((day) => (
                        <span
                          key={day}
                          title={`work logged ${day}`}
                          style={{
                            position: 'absolute',
                            top: 28,
                            left: `calc(${pct(day) + 50 / WINDOW_DAYS}% - 2px)`,
                            width: 4,
                            height: 4,
                            borderRadius: 2,
                            background: 'var(--color-accent-700)',
                          }}
                        />
                      ))}
                    {now >= start && now <= end ? (
                      <span
                        style={{
                          position: 'absolute',
                          top: 0,
                          bottom: 0,
                          left: `${pct(now) + 50 / WINDOW_DAYS}%`,
                          width: 1,
                          background: 'var(--color-danger)',
                        }}
                      />
                    ) : null}
                  </div>
                  <div style={{ padding: '6px 12px', display: 'flex', gap: 4, flexWrap: 'wrap' }}>
                    {row.flags.map((flag) => (
                      <span
                        key={flag}
                        title={FLAG_HINT[flag]}
                        style={{
                          fontSize: 10,
                          padding: '1px 6px',
                          border: '1px solid currentColor',
                          color: flag === 'slipping' ? 'var(--color-danger)' : 'var(--color-warning)',
                        }}
                      >
                        {FLAG_LABEL[flag]}
                      </span>
                    ))}
                  </div>
                </div>
              );
            })}
          </div>
        </div>
      </Blueprint>

      <div style={{ marginTop: 'var(--space-3)', fontSize: 11, color: 'var(--color-neutral-600)', display: 'flex', gap: 'var(--space-4)', flexWrap: 'wrap' }}>
        <span>pale bar: planned start → due</span>
        <span>dark line: started → finished (or today)</span>
        <span>dots: work logged</span>
        <span>hatched: leave or holiday</span>
        <span>grey: not a working day</span>
      </div>

      <ProcessDates />
    </>
  );
}

/**
 * Process stages with a planned date that are late, or due in the next two weeks, across every
 * sub-module. Planned dates are set on each sub-module's Process panel.
 */
function ProcessDates() {
  const { snapshot } = useTracker();
  const now = today();
  const horizon = addDays(now, 14);
  const rows = snapshot.sub_modules
    .flatMap((subModule) =>
      (subModule.process ?? [])
        .filter((step) => step.status !== 'done' && step.status !== 'skipped' && step.planned_date)
        .filter((step) => step.days_late > 0 || (step.planned_date as string) <= horizon)
        .map((step) => ({ subModule, step })),
    )
    .sort(
      (a, b) =>
        b.step.days_late - a.step.days_late ||
        (a.step.planned_date as string).localeCompare(b.step.planned_date as string),
    );
  if (!snapshot.sub_modules.some((subModule) => (subModule.process ?? []).length > 0)) return null;
  const late = rows.filter((row) => row.step.days_late > 0).length;

  return (
    <>
      <SectionHeading>
        Process dates · {late} late, {rows.length - late} due in the next two weeks
      </SectionHeading>
      <Blueprint padded={false}>
        {rows.length === 0 ? (
          <EmptyRow>
            Nothing late or due soon. Planned dates are set per stage on each sub-module&apos;s Process panel.
          </EmptyRow>
        ) : null}
        {rows.map(({ subModule, step }) => (
          <div
            key={`${subModule.id}-${step.stage_id}`}
            style={{
              display: 'grid',
              gridTemplateColumns: 'minmax(0, 1.2fr) minmax(0, 1fr) 110px 110px 130px',
              gap: 'var(--space-3)',
              alignItems: 'center',
              padding: 'var(--space-2) var(--space-4)',
              borderBottom: '1px solid var(--color-divider)',
              fontSize: 12,
            }}
          >
            <Link href={`/sub-modules/${subModule.id}`} style={{ color: 'inherit', overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {subModule.module_name} · {subModule.name}
            </Link>
            <span>
              {step.name}
              {step.role_name ? <span style={{ color: 'var(--color-neutral-600)' }}> · {step.role_name}</span> : null}
            </span>
            <span>{PROCESS_STATUS_LABEL[step.status]}</span>
            <span className="tabular">{step.planned_date}</span>
            <span style={{ color: step.days_late > 0 ? 'var(--color-danger)' : 'var(--color-neutral-700)' }}>
              {step.days_late > 0
                ? `${step.days_late} day${step.days_late === 1 ? '' : 's'} late`
                : step.planned_date === now
                  ? 'due today'
                  : 'due soon'}
            </span>
          </div>
        ))}
      </Blueprint>
    </>
  );
}

const gridRow = {
  display: 'grid',
  gridTemplateColumns: '260px 130px minmax(0, 1fr) 150px',
  alignItems: 'center',
} as const;
