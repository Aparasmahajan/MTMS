'use client';

import { Fragment, useState } from 'react';
import Link from 'next/link';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint } from '@/components/primitives';
import { send } from '@/lib/client/api';
import { leaveOn, today, urgencyColor, urgencyOf, workOf } from '@/lib/shared/schedule';
import type { OwnerGroupView, Snapshot } from '@/lib/shared/views';
import { personLabel } from '@/lib/shared/views';
import { PersonName } from '@/components/PersonName';

/**
 * Team & assignments — every module and sub-module against every team, in one grid.
 *
 * The place an admin staffs a project: one row per module, its sub-modules underneath, one
 * column per team plus the overall owner. Each cell lists who is on it and has a picker to add
 * one more person, so two developers on the same app is two names in one cell.
 *
 * Adding on a module row assigns on every sub-module of it too (now and later) — staffing a
 * module is the common case. Dates and status are set on the module or sub-module page itself,
 * where there is room for them; a red name here is somebody overdue.
 */

type Row =
  | { kind: 'module'; id: string; name: string; groups: OwnerGroupView[]; count: number }
  | { kind: 'sub_module'; id: string; name: string; groups: OwnerGroupView[] };

export function AssignmentsGrid() {
  const { snapshot, apply, can, reasonFor, words } = useTracker();
  const canManage = can('assignment.manage');
  const [open, setOpen] = useState<Record<string, boolean>>({});

  const teams: { id: string | null; label: string }[] = [
    { id: null, label: 'Overall' },
    ...snapshot.roles.filter((role) => !role.hidden).map((role) => ({ id: role.id, label: role.name })),
  ];
  const people = snapshot.users.filter((user) => user.status !== 'removed');
  const { leave } = workOf(snapshot);
  const now = today();

  const rows: Row[] = [];
  for (const module of snapshot.config.modules) {
    const children = snapshot.sub_modules.filter((subModule) => subModule.module_name === module.name);
    rows.push({ kind: 'module', id: module.id, name: module.name, groups: module.owners, count: children.length });
    if (open[module.id]) {
      for (const subModule of children) {
        rows.push({ kind: 'sub_module', id: subModule.id, name: subModule.name, groups: subModule.owners });
      }
    }
  }

  function assign(row: Row, roleId: string | null, userId: string) {
    void apply(null, () =>
      send<Snapshot>('/api/v1/owners', 'POST', {
        scope_type: row.kind,
        scope_id: row.id,
        role_id: roleId,
        user_id: userId,
        cascade: row.kind === 'module',
      }),
    );
  }

  return (
    <Blueprint>
      <div
        style={{
          display: 'flex',
          alignItems: 'baseline',
          justifyContent: 'space-between',
          gap: 'var(--space-3)',
          marginBottom: 'var(--space-4)',
          flexWrap: 'wrap',
        }}
      >
        <h4 className="section-heading" style={{ margin: 0 }}>
          Team &amp; assignments
        </h4>
        <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          adding on a {words.module.lower} also adds on all its {words.subModule.lowerMany} · dates on each page
        </span>
      </div>

      {rows.length === 0 ? (
        <div style={{ fontSize: 13, color: 'var(--color-neutral-600)' }}>
          Add a {words.module.lower} first; people are assigned to {words.module.lowerMany} and{' '}
          {words.subModule.lowerMany}.
        </div>
      ) : (
        <div style={{ overflowX: 'auto' }}>
          <div
            style={{
              display: 'grid',
              gridTemplateColumns: `minmax(200px, 1.4fr) repeat(${teams.length}, minmax(150px, 1fr))`,
              fontSize: 12,
              minWidth: 200 + teams.length * 150,
            }}
          >
            <div style={headStyle}>{words.module.one}</div>
            {teams.map((team) => (
              <div key={team.id ?? 'overall'} style={headStyle}>
                {team.label}
              </div>
            ))}

            {rows.map((row) => (
              <Fragment key={`${row.kind}:${row.id}`}>
                <div
                  style={{
                    ...cellStyle,
                    paddingLeft: row.kind === 'module' ? 8 : 28,
                    fontWeight: row.kind === 'module' ? 600 : 400,
                  }}
                >
                  {row.kind === 'module' ? (
                    <button
                      type="button"
                      onClick={() => setOpen((current) => ({ ...current, [row.id]: !current[row.id] }))}
                      disabled={row.count === 0}
                      style={{ border: 0, background: 'transparent', padding: 0, marginRight: 6, cursor: row.count ? 'pointer' : 'default', font: 'inherit', color: 'var(--color-accent-700)' }}
                      aria-label={open[row.id] ? 'Collapse' : 'Expand'}
                    >
                      {row.count === 0 ? '·' : open[row.id] ? '▾' : '▸'}
                    </button>
                  ) : null}
                  <Link
                    href={row.kind === 'module' ? `/modules/${row.id}` : `/sub-modules/${row.id}`}
                    style={{ color: 'inherit', wordBreak: 'break-word' }}
                  >
                    {row.name}
                  </Link>
                  {row.kind === 'module' ? (
                    <span style={{ color: 'var(--color-neutral-500)', marginLeft: 6, fontWeight: 400 }}>
                      {row.count}
                    </span>
                  ) : null}
                </div>
                {teams.map((team) => {
                  const group = row.groups.find((entry) => (entry.role_id ?? null) === team.id);
                  const taken = new Set(group?.people.map((person) => person.user_id));
                  return (
                    <div key={team.id ?? 'overall'} style={cellStyle}>
                      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 4 }}>
                        {group?.people.map((person) => (
                          <span
                            key={person.owner_id}
                            title={`${person.email}${person.due_date ? ` · due ${person.due_date}` : ''}`}
                            style={{
                              padding: '0 6px',
                              border: '1px solid var(--color-neutral-300)',
                              color: urgencyColor(urgencyOf(person)),
                              textDecoration: person.status === 'done' ? 'line-through' : undefined,
                            }}
                          >
                            <PersonName userId={person.user_id}>{person.display_name}</PersonName>
                            {leaveOn(person.user_id, now, leave) ? (
                              <span style={{ color: 'var(--color-warning)', marginLeft: 4 }} title={`${leaveOn(person.user_id, now, leave)?.type} today`}>
                                · away
                              </span>
                            ) : null}
                          </span>
                        ))}
                      </div>
                      {canManage ? (
                        <select
                          className="input"
                          value=""
                          aria-label={`Add to ${team.label} on ${row.name}`}
                          onChange={(event) => {
                            if (event.target.value) assign(row, team.id, event.target.value);
                          }}
                          style={{ marginTop: 4, padding: '1px 4px', fontSize: 11, width: '100%' }}
                        >
                          <option value="">+ add</option>
                          {people
                            .filter((person) => !taken.has(person.id))
                            .map((person) => (
                              <option key={person.id} value={person.id}>
                                {personLabel(person.display_name, person.email)}
                              </option>
                            ))}
                        </select>
                      ) : null}
                    </div>
                  );
                })}
              </Fragment>
            ))}
          </div>
        </div>
      )}
      {canManage ? null : (
        <div style={{ marginTop: 'var(--space-3)', fontSize: 12, color: 'var(--color-neutral-600)' }}>
          {reasonFor('assignment.manage')}
        </div>
      )}
    </Blueprint>
  );
}

const headStyle = {
  padding: '6px 8px',
  borderBottom: '1px solid var(--color-divider)',
  fontFamily: 'var(--font-heading)',
  fontSize: 11,
  letterSpacing: '.08em',
  textTransform: 'uppercase',
  color: 'var(--color-neutral-700)',
} as const;

const cellStyle = {
  padding: '6px 8px',
  borderBottom: '1px solid var(--color-divider)',
  minWidth: 0,
} as const;
