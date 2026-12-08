'use client';

import { useState } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint, EmptyRow, SectionHeading } from '@/components/primitives';
import { send } from '@/lib/client/api';
import {
  STATUS_LABEL,
  STATUSES,
  leaveOn,
  today,
  urgencyColor,
  urgencyOf,
  workingDueLine,
  workOf,
} from '@/lib/shared/schedule';
import type { AssignmentStatus, OwnerGroupView, OwnerView, Snapshot } from '@/lib/shared/views';
import { personLabel } from '@/lib/shared/views';
import { PersonName } from '@/components/PersonName';

/**
 * Who works on this thing, for which team, by when.
 *
 * One overall owner plus any number of people per team, each with their own planned start, due
 * date and status. The teams are the project's roles, so there is no second list to maintain.
 *
 * Who may do what — the same rules the server enforces:
 * - `assignment.manage` adds and removes people and sets dates.
 * - The person assigned may move their own status; nobody else may without the permission.
 */

type ScopeType = 'module' | 'sub_module' | 'sub_activity';

export function TeamPanel({
  scopeType,
  scopeId,
  groups,
  heading = 'Team',
  compact = false,
}: {
  scopeType: ScopeType;
  scopeId: string;
  groups: OwnerGroupView[];
  heading?: string;
  /** Smaller, without the explanation underneath — for sub-activities. */
  compact?: boolean;
}) {
  const { snapshot, apply, can, reasonFor, words } = useTracker();
  const canManage = can('assignment.manage');
  const scopeWord =
    scopeType === 'module'
      ? words.module.lower
      : scopeType === 'sub_module'
        ? words.subModule.lower
        : words.subActivity.lower;

  const [roleId, setRoleId] = useState('');
  const [userId, setUserId] = useState('');
  const [start, setStart] = useState('');
  const [due, setDue] = useState('');
  const [cascade, setCascade] = useState(scopeType === 'module');

  // Hidden roles are not teams anybody can be assigned for: the server refuses it.
  const teams = snapshot.roles.filter((role) => !role.hidden);
  const people = snapshot.users.filter((user) => user.status !== 'removed');

  function assign() {
    if (!userId) return;
    void apply(null, () =>
      send<Snapshot>('/api/v1/owners', 'POST', {
        scope_type: scopeType,
        scope_id: scopeId,
        role_id: roleId || null,
        user_id: userId,
        planned_start: start || null,
        due_date: due || null,
        cascade: scopeType === 'module' && cascade,
      }),
    ).then((result) => {
      if (result) {
        setUserId('');
        setStart('');
        setDue('');
      }
    });
  }

  function update(person: OwnerView, body: Record<string, string | null>) {
    void apply(null, () => send<Snapshot>(`/api/v1/owners/${person.owner_id}`, 'PATCH', body));
  }

  return (
    <>
      {compact ? null : <SectionHeading>{heading}</SectionHeading>}
      <Blueprint padded={false}>
        {groups.length === 0 ? (
          <EmptyRow>
            Nobody is assigned to this {scopeWord} yet. The overall owner is the one name to ask
            when you do not know whose problem it is; the rest are per team, as many people as
            the work needs.
          </EmptyRow>
        ) : null}

        {groups.map((group) => (
          <div
            key={group.role_id ?? 'overall'}
            style={{
              display: 'flex',
              alignItems: 'flex-start',
              gap: 'var(--space-3)',
              padding: 'var(--space-3) var(--space-4)',
              borderBottom: '1px solid var(--color-divider)',
            }}
          >
            <span
              className="kicker"
              style={{ width: 120, flex: 'none', fontSize: 11, letterSpacing: '.09em', paddingTop: 4 }}
            >
              {group.label}
            </span>
            <div style={{ flex: 1, display: 'grid', gap: 'var(--space-2)', minWidth: 0 }}>
              {group.people.map((person) => (
                <PersonRow
                  key={person.owner_id}
                  person={person}
                  overall={!group.role_id}
                  isModule={scopeType === 'module'}
                  canManage={canManage}
                  isMe={person.user_id === snapshot.me.user_id}
                  manageReason={reasonFor('assignment.manage')}
                  dueText={workingDueLine(person.due_date, person.user_id, workOf(snapshot))}
                  away={leaveOn(person.user_id, today(), workOf(snapshot).leave)?.type ?? null}
                  onUpdate={(body) => update(person, body)}
                  onRemove={() =>
                    void apply(null, () =>
                      send<Snapshot>(`/api/v1/owners/${person.owner_id}`, 'DELETE'),
                    )
                  }
                />
              ))}
            </div>
          </div>
        ))}

        <form
          onSubmit={(event) => {
            event.preventDefault();
            assign();
          }}
          style={{
            display: 'flex',
            gap: 'var(--space-2)',
            padding: 'var(--space-3) var(--space-4)',
            alignItems: 'center',
            flexWrap: 'wrap',
          }}
        >
          <select
            className="input"
            style={{ width: 150 }}
            value={roleId}
            onChange={(event) => setRoleId(event.target.value)}
            aria-label="Team"
            disabled={!canManage}
          >
            <option value="">Overall owner</option>
            {teams.map((role) => (
              <option key={role.id} value={role.id}>
                {role.name}
              </option>
            ))}
          </select>
          <select
            className="input"
            style={{ flex: 1, minWidth: 160 }}
            value={userId}
            onChange={(event) => setUserId(event.target.value)}
            aria-label="Person"
            disabled={!canManage}
          >
            <option value="">Choose somebody…</option>
            {people.map((person) => (
              <option key={person.id} value={person.id}>
                {personLabel(person.display_name, person.email)}
              </option>
            ))}
          </select>
          <label style={labelStyle}>
            Start
            <input
              type="date"
              className="input"
              value={start}
              max={due || undefined}
              onChange={(event) => setStart(event.target.value)}
              disabled={!canManage}
              style={{ width: 140 }}
            />
          </label>
          <label style={labelStyle}>
            Due
            <input
              type="date"
              className="input"
              value={due}
              min={start || undefined}
              onChange={(event) => setDue(event.target.value)}
              disabled={!canManage}
              style={{ width: 140 }}
            />
          </label>
          {scopeType === 'module' ? (
            <label style={labelStyle} title={`Also assign them on every ${words.subModule.lower} of this ${words.module.lower}, including ones added later`}>
              <input
                type="checkbox"
                checked={cascade}
                onChange={(event) => setCascade(event.target.checked)}
                disabled={!canManage}
              />
              and every {words.subModule.lower}
            </label>
          ) : null}
          <button
            type="submit"
            className="btn btn-secondary"
            disabled={!canManage || !userId}
            title={canManage ? undefined : reasonFor('assignment.manage')}
          >
            Assign
          </button>
        </form>
      </Blueprint>
      {compact ? null : (
        <div style={{ marginTop: 'var(--space-2)', fontSize: 11, color: 'var(--color-neutral-600)' }}>
          Each person has their own dates and status. The person assigned updates their own
          status; dates and who is assigned are set by somebody who can assign people.
        </div>
      )}
    </>
  );
}

const labelStyle = {
  display: 'inline-flex',
  alignItems: 'center',
  gap: 6,
  fontSize: 12,
  color: 'var(--color-neutral-600)',
} as const;

function PersonRow({
  person,
  overall,
  isModule,
  canManage,
  isMe,
  manageReason,
  dueText,
  away,
  onUpdate,
  onRemove,
}: {
  dueText: string;
  away: string | null;
  person: OwnerView;
  overall: boolean;
  isModule: boolean;
  canManage: boolean;
  isMe: boolean;
  manageReason: string;
  onUpdate: (body: Record<string, string | null>) => void;
  onRemove: () => void;
}) {
  const urgency = urgencyOf(person);
  const canSetStatus = canManage || isMe;

  return (
    <div
      style={{
        display: 'flex',
        alignItems: 'center',
        gap: 'var(--space-2)',
        flexWrap: 'wrap',
        fontSize: 12,
      }}
    >
      <span
        title={person.email}
        style={{
          padding: '1px 8px',
          border: '1px solid var(--color-neutral-400)',
          background: overall ? 'var(--color-accent-100)' : 'transparent',
          minWidth: 120,
        }}
      >
        <PersonName userId={person.user_id}>{person.display_name}</PersonName>
        {isMe ? ' (you)' : ''}
        {away ? <span style={{ color: 'var(--color-warning)' }}> · {away.toLowerCase()} today</span> : null}
      </span>

      <select
        className="input"
        value={person.status}
        disabled={!canSetStatus}
        title={canSetStatus ? 'Where this stands' : 'Only the person assigned, or somebody who can assign people, may change this'}
        onChange={(event) => onUpdate({ status: event.target.value as AssignmentStatus })}
        style={{ width: 120, padding: '2px 6px', fontSize: 12 }}
      >
        {STATUSES.map((status) => (
          <option key={status} value={status}>
            {STATUS_LABEL[status]}
          </option>
        ))}
      </select>

      <input
        type="date"
        className="input"
        aria-label="Planned start"
        title={canManage ? 'Planned start' : manageReason}
        value={person.planned_start ?? ''}
        max={person.due_date ?? undefined}
        disabled={!canManage}
        onChange={(event) => onUpdate({ planned_start: event.target.value || null })}
        style={{ width: 130, padding: '2px 6px', fontSize: 12 }}
      />
      <span style={{ color: 'var(--color-neutral-500)' }}>→</span>
      <input
        type="date"
        className="input"
        aria-label="Due date"
        title={canManage ? 'Due date' : manageReason}
        value={person.due_date ?? ''}
        min={person.planned_start ?? undefined}
        disabled={!canManage}
        onChange={(event) => onUpdate({ due_date: event.target.value || null })}
        style={{ width: 130, padding: '2px 6px', fontSize: 12 }}
      />

      <span style={{ color: urgencyColor(urgency), fontWeight: urgency === 'overdue' ? 600 : 400 }}>
        {person.status === 'done' ? 'done' : dueText}
      </span>
      {isModule && person.cascade_down ? (
        <span className="kicker" style={{ fontSize: 10 }} title="Also on every sub-module of this module, including new ones">
          cascades
        </span>
      ) : null}

      <button
        type="button"
        className="mono"
        disabled={!canManage}
        title={canManage ? `Unassign ${person.display_name}` : manageReason}
        onClick={onRemove}
        style={{
          marginLeft: 'auto',
          border: 0,
          background: 'transparent',
          padding: 0,
          cursor: canManage ? 'pointer' : 'not-allowed',
          color: 'var(--color-neutral-600)',
        }}
      >
        ×
      </button>
    </div>
  );
}
