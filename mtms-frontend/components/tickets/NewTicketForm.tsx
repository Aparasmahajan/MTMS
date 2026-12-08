'use client';

import { useState } from 'react';
import { SearchSelect } from '@/components/SearchSelect';
import { useTracker } from '@/components/TrackerProvider';
import { send } from '@/lib/client/api';
import { useBusy } from '@/lib/client/useBusy';
import { assignable, TICKET_TYPES } from '@/lib/shared/tickets';
import type { Snapshot, TicketType } from '@/lib/shared/views';
import { personLabel } from '@/lib/shared/views';
import { TypeFields } from './TicketDetail';

type ScopeType = 'module' | 'sub_module' | 'sub_activity';

/**
 * Raising a ticket. Anybody who can see the project raises one; assigning it or giving it a due
 * date as it is raised needs ticket.manage, so those two only show for people who hold it.
 *
 * @param scope where it attaches. Without one — on the board — the form asks.
 */
export function NewTicketForm({
  scope,
  initialType = 'question',
  onDone,
}: {
  scope?: { type: ScopeType; id: string };
  initialType?: TicketType;
  onDone?: () => void;
}) {
  const { snapshot, apply, can, words } = useTracker();
  const manager = can('ticket.manage');
  const people = assignable(snapshot);
  const [busy, run] = useBusy();

  const [where, setWhere] = useState(() =>
    scope
      ? `${scope.type}:${scope.id}`
      : snapshot.sub_modules[0]
        ? `sub_module:${snapshot.sub_modules[0].id}`
        : '',
  );
  const [subActivity, setSubActivity] = useState('');
  const [type, setType] = useState<TicketType>(initialType);
  const [topic, setTopic] = useState('');
  const [body, setBody] = useState('');
  const [severity, setSeverity] = useState('');
  const [phase, setPhase] = useState('');
  const [ticketKey, setTicketKey] = useState('');
  const [childReqId, setChildReqId] = useState('');
  const [delayDays, setDelayDays] = useState('');
  const [cause, setCause] = useState('');
  const [assignee, setAssignee] = useState('');
  const [due, setDue] = useState('');

  const [scopeType, scopeId] = where.split(':') as [ScopeType, string];
  const chosenSubModule =
    !scope && scopeType === 'sub_module' ? snapshot.sub_modules.find((row) => row.id === scopeId) : undefined;

  async function submit() {
    if (!topic.trim() || !scopeId) return;
    const target =
      subActivity && chosenSubModule
        ? { scope_type: 'sub_activity', scope_id: subActivity }
        : { scope_type: scopeType, scope_id: scopeId };
    const result = await run(() =>
      apply(null, () =>
        send<Snapshot>('/api/v1/tickets', 'POST', {
          ...target,
          type,
          topic: topic.trim(),
          body: body.trim(),
          severity: severity || null,
          phase: type === 'defect' ? phase || null : null,
          ticket_key: type === 'defect' ? ticketKey.trim() || null : null,
          child_req_id: type === 'defect' ? childReqId.trim() || null : null,
          delay_days: type === 'delay' ? delayDays || null : null,
          cause: type === 'delay' ? cause || null : null,
          assignee_id: manager ? assignee || null : null,
          due_date: manager ? due || null : null,
        }),
      ),
    );
    if (result) {
      setTopic('');
      setBody('');
      setTicketKey('');
      setChildReqId('');
      setDelayDays('');
      onDone?.();
    }
  }

  const small = { padding: '3px 6px', fontSize: 12 } as const;

  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        void submit();
      }}
      style={{ display: 'grid', gap: 'var(--space-2)' }}
    >
      {!scope ? (
        <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap' }}>
          <SearchSelect
            ariaLabel="Where"
            placeholder={`${words.module.one} or ${words.subModule.lower} — type to search`}
            style={{ minWidth: 260, flex: 1 }}
            value={where}
            options={[
              ...snapshot.config.modules.map((module) => ({
                value: `module:${module.id}`,
                label: module.name,
                hint: words.module.one,
              })),
              ...snapshot.sub_modules.map((row) => ({
                value: `sub_module:${row.id}`,
                label: row.name,
                hint: row.module_name,
              })),
            ]}
            onChange={(next) => {
              setWhere(next);
              setSubActivity('');
            }}
          />
          {chosenSubModule && chosenSubModule.sub_activities.length > 0 ? (
            <select
              className="input"
              style={{ ...small, minWidth: 180 }}
              value={subActivity}
              onChange={(event) => setSubActivity(event.target.value)}
              aria-label={words.subActivity.one}
            >
              <option value="">The whole {words.subModule.lower}</option>
              {chosenSubModule.sub_activities.map((sub) => (
                <option key={sub.id} value={sub.id}>
                  {sub.name}
                </option>
              ))}
            </select>
          ) : null}
        </div>
      ) : null}

      <input
        className="input"
        value={topic}
        maxLength={240}
        onChange={(event) => setTopic(event.target.value)}
        placeholder={`Raise a ticket — ${TICKET_TYPES.find((option) => option.value === type)?.hint ?? ''}`}
        aria-label="Title"
      />

      {topic.trim() ? (
        <>
          <TypeFields
            type={type}
            setType={setType}
            severity={severity}
            setSeverity={setSeverity}
            phase={phase}
            setPhase={setPhase}
            phases={snapshot.config.phases}
            ticketKey={ticketKey}
            setTicketKey={setTicketKey}
            childReqId={childReqId}
            setChildReqId={setChildReqId}
            delayDays={delayDays}
            setDelayDays={setDelayDays}
            cause={cause}
            setCause={setCause}
            causes={snapshot.config.delay_causes ?? []}
          />
          {manager ? (
            <div style={{ display: 'flex', gap: 'var(--space-2)', flexWrap: 'wrap', alignItems: 'center' }}>
              <select
                className="input"
                style={{ ...small, width: 180 }}
                value={assignee}
                onChange={(event) => setAssignee(event.target.value)}
                aria-label="Assignee"
              >
                <option value="">Unassigned</option>
                {people.map((person) => (
                  <option key={person.id} value={person.id}>
                    {personLabel(person.name, person.email)}
                  </option>
                ))}
              </select>
              <label
                style={{
                  fontSize: 12,
                  color: 'var(--color-neutral-600)',
                  display: 'flex',
                  gap: 6,
                  alignItems: 'center',
                }}
              >
                due
                <input
                  type="date"
                  className="input"
                  style={small}
                  value={due}
                  onChange={(event) => setDue(event.target.value)}
                  aria-label="Due date"
                />
              </label>
            </div>
          ) : null}
          <textarea
            className="input"
            rows={3}
            value={body}
            onChange={(event) => setBody(event.target.value)}
            placeholder="What is it? Use @name to bring somebody in."
            aria-label="Details"
          />
          <div>
            <button type="submit" className="btn btn-primary" disabled={busy}>
              {busy ? 'Raising…' : 'Raise it'}
            </button>
          </div>
        </>
      ) : null}
    </form>
  );
}
