'use client';

import { useState } from 'react';
import Link from 'next/link';
import { notFound, useParams, usePathname, useRouter, useSearchParams } from 'next/navigation';
import { useTracker } from '@/components/TrackerProvider';
import { Blueprint, SectionHeading } from '@/components/primitives';
import { SearchSelect } from '@/components/SearchSelect';
import { DeliverablesEditor } from '@/components/DeliverablesEditor';
import { ProcessPanel } from '@/components/process/ProcessPanel';
import { TicketsPanel } from '@/components/tickets/TicketsPanel';
import { TeamPanel } from '@/components/TeamPanel';
import { LogWorkForm } from '@/components/work/LogWorkForm';
import { Timeline } from '@/components/work/Timeline';
import { loggableSubModules } from '@/components/work/loggable';
import { StepChecklist } from '@/components/StepChecklist';
import { SubModuleTabs, subModuleTabOf, type SubModuleTab } from './SubModuleTabs';
import { send } from '@/lib/client/api';
import { pipelinePosition } from '@/lib/shared/process';
import { assigneeLine } from '@/lib/shared/schedule';
import { toneOf, TONE_STYLE } from '@/lib/shared/vocabulary';
import { formatStamp, type SubModuleView, type Snapshot } from '@/lib/shared/views';

/**
 * The module screen — everything about one module, and the only place the FNI chain
 * can be closed.
 *
 * The blockers computed here are for the disabled control's explanation only. The
 * server recomputes them from the store before it will close anything.
 */

/** The quiet inline actions on a sub-activity row — same weight as "remove" on a link. */
function subActivityActionStyle(enabled: boolean) {
  return {
    fontSize: 12,
    color: 'var(--color-neutral-600)',
    border: 0,
    background: 'transparent',
    cursor: enabled ? 'pointer' : 'not-allowed',
    padding: 0,
  } as const;
}

function peopleOn(groups: SubModuleView['owners']): number {
  return groups.reduce((sum, group) => sum + group.people.length, 0);
}

function blockersFor(subModule: SubModuleView): string[] {
  const blockers: string[] = [];
  if (subModule.readiness !== 100) {
    blockers.push('DevOps has not confirmed every deliverable loaded in prod');
  }
  const fni = subModule.cells.find((cell) => cell.column_key === 'fni');
  if (!fni || toneOf(fni.status) !== 'done') blockers.push('FNI final submission is not complete');
  return blockers;
}

export function SubModuleScreen() {
  const { id } = useParams<{ id: string }>();
  const { snapshot, apply, can, reasonFor, setNotice, words, subModuleHref } = useTracker();
  const router = useRouter();
  const subModule = snapshot.sub_modules.find((candidate) => candidate.id === id);

  const [linkType, setLinkType] = useState(snapshot.config.link_types[0] ?? 'RITM');
  const [linkLabel, setLinkLabel] = useState('');
  const [linkUrl, setLinkUrl] = useState('');
  const [newSubActivity, setNewSubActivity] = useState('');
  const [renaming, setRenaming] = useState<{ id: string; value: string } | null>(null);
  const [nameDraft, setNameDraft] = useState<string | null>(null);
  const [teamOpen, setTeamOpen] = useState<string | null>(null);
  // The open section lives in the URL, so a link can point at a sub-module's tickets or process.
  const searchParams = useSearchParams();
  const pathname = usePathname();
  const tab = subModuleTabOf(searchParams.get('tab'));

  if (!subModule) notFound();

  function chooseTab(next: SubModuleTab) {
    router.replace(next === 'deliverables' ? pathname : `${pathname}?tab=${next}`, { scroll: false });
  }

  const { stages, link_types: linkTypes, module_names: moduleNames } = snapshot.config;
  // Where it stands: the process stage it has reached when the project has process stages (the
  // same placement as the Pipeline), otherwise the readiness bucket.
  const processSteps = subModule.process ?? [];
  const position = processSteps.length ? pipelinePosition(processSteps) : null;
  const stageLabel = position
    ? position.step
      ? `at ${position.step.name}`
      : 'every process stage finished'
    : stages[subModule.stage_index]?.label;
  const blockers = blockersFor(subModule);
  const canSignOff = can('fni.signoff');
  const canSetDate = can('fni.date');
  const canEdit = can('module.edit');
  const canConfirmProd = can('prod.confirm');
  // Only this sub-module, and only if the reader may log on it — the server's rule.
  const logOptions = loggableSubModules(snapshot, can('assignment.manage')).filter(
    (option) => option.id === subModule.id,
  );

  const openTickets = snapshot.tickets.filter(
    (ticket) => ticket.sub_module_id === subModule.id && ticket.stage_category !== 'closed',
  ).length;
  const processDone = processSteps.filter((step) => step.status === 'done' || step.status === 'skipped').length;
  const tabCounts: Partial<Record<SubModuleTab, string>> = {
    deliverables: `${subModule.readiness}%`,
    process: processSteps.length ? `${processDone}/${processSteps.length}` : undefined,
    team: peopleOn(subModule.owners) ? String(peopleOn(subModule.owners)) : undefined,
    tickets: openTickets ? String(openTickets) : undefined,
    links: subModule.links.length ? String(subModule.links.length) : undefined,
  };

  const gateOpen = blockers.length === 0;
  const signOffDisabled = !canSignOff || (!subModule.closed && !gateOpen);
  const signOffReason = !canSignOff
    ? reasonFor('fni.signoff')
    : subModule.closed
      ? ''
      : blockers.length
        ? `Blocked — ${blockers.join('; ')}`
        : '';

  const handover = [
    { label: 'Dev complete, handed to testing', by: 'development team', ok: subModule.readiness >= 50 },
    { label: 'Testing signed off on lab / preprod', by: 'QA', ok: subModule.readiness >= 75 },
    {
      label: 'DevOps confirms every deliverable loaded in prod',
      by: 'DevOps',
      ok: subModule.readiness === 100,
    },
    {
      label: 'FNI final submission raised',
      by: 'FNI column on the matrix',
      ok: !blockers.includes('FNI final submission is not complete'),
    },
    {
      label: `PM marks FNI done — closes the ${words.subModule.lower} and its ${words.subActivity.lowerMany}`,
      by: subModule.closed
        ? `${subModule.closed_by ?? 'PM'}, closed`
        : 'waiting on the PM',
      ok: subModule.closed,
    },
  ];

  return (
    <div className="page page-narrow">
      <div
        style={{
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 'var(--space-3)',
          flexWrap: 'wrap',
          marginBottom: 'var(--space-2)',
        }}
      >
      <div style={{ fontSize: 13, color: 'var(--color-neutral-600)' }}>
        <Link href="/matrix" style={{ color: 'inherit' }}>
          {snapshot.project.key}
        </Link>{' '}
        /{' '}
        {/*
          A picker rather than a label. A sub-module filed under the wrong module used to be
          fixable only from the matrix, two screens away from where you noticed it — and the
          server keeps every cell when it moves, because what was loaded is a fact about the
          work, not about which heading it was filed under.
        */}
        <select
          className="input"
          style={{ width: 'auto', padding: '1px 6px', fontSize: 13 }}
          value={subModule.module_name}
          disabled={!canEdit || subModule.closed}
          title={
            canEdit
              ? subModule.closed
                ? `This ${words.subModule.lower} is closed. Reopen it before moving it.`
                : `Move this ${words.subModule.lower} to another ${words.module.lower}`
              : reasonFor('module.edit')
          }
          aria-label={`${words.module.one} this ${words.subModule.lower} sits on`}
          onChange={(event) => {
            const value = event.target.value;
            if (value === subModule.module_name) return;
            void apply(null, () =>
              send<Snapshot>(`/api/v1/sub-modules/${subModule.id}`, 'PATCH', {
                module_name: value,
              }),
            );
          }}
        >
          {(moduleNames.includes(subModule.module_name)
            ? moduleNames
            : [subModule.module_name, ...moduleNames]
          ).map((moduleName) => (
            <option key={moduleName} value={moduleName}>
              {moduleName}
            </option>
          ))}
        </select>
      </div>
      {/* Jump to any other sub-module without going back through the matrix. */}
      <SearchSelect
        ariaLabel={`Find a ${words.subModule.lower}`}
        placeholder={`Find a ${words.subModule.lower}…`}
        style={{ width: 320, maxWidth: '100%' }}
        value=""
        options={snapshot.sub_modules.map((row) => ({
          value: row.id,
          label: row.name,
          hint: `${row.module_name}${row.closed ? ' · closed' : ''}`,
        }))}
        onChange={(next) => {
          if (next !== subModule.id) router.push(subModuleHref(next));
        }}
      />
      </div>

      <div
        style={{
          display: 'flex',
          alignItems: 'flex-start',
          justifyContent: 'space-between',
          gap: 'var(--space-8)',
          marginBottom: 'var(--space-6)',
          flexWrap: 'wrap',
        }}
      >
        <div style={{ minWidth: 0 }}>
          {nameDraft === null ? (
            <div style={{ display: 'flex', alignItems: 'baseline', gap: 'var(--space-3)', flexWrap: 'wrap' }}>
              <h1 style={{ wordBreak: 'break-word' }}>{subModule.name}</h1>
              <button
                type="button"
                disabled={!canEdit || subModule.closed}
                title={
                  canEdit
                    ? subModule.closed
                      ? `This ${words.subModule.lower} is closed. Reopen it before renaming it.`
                      : `Rename this ${words.subModule.lower}`
                    : reasonFor('module.edit')
                }
                onClick={() => setNameDraft(subModule.name)}
                style={subActivityActionStyle(canEdit && !subModule.closed)}
              >
                rename
              </button>
            </div>
          ) : (
            <form
              onSubmit={(event) => {
                event.preventDefault();
                const value = nameDraft.trim();
                if (!value || value === subModule.name) {
                  setNameDraft(null);
                  return;
                }
                void apply(null, () =>
                  send<Snapshot>(`/api/v1/sub-modules/${subModule.id}`, 'PATCH', { name: value }),
                ).then((saved) => {
                  if (saved) setNameDraft(null);
                });
              }}
              style={{ display: 'flex', gap: 'var(--space-2)', alignItems: 'center', flexWrap: 'wrap' }}
            >
              <input
                className="input"
                autoFocus
                style={{ minWidth: 320, fontSize: 18 }}
                value={nameDraft}
                maxLength={240}
                onChange={(event) => setNameDraft(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Escape') setNameDraft(null);
                }}
                aria-label={`New name for ${subModule.name}`}
              />
              <button type="submit" className="btn btn-primary">
                Save
              </button>
              <button type="button" className="btn btn-secondary" onClick={() => setNameDraft(null)}>
                Cancel
              </button>
            </form>
          )}
          <div
            style={{
              display: 'flex',
              gap: 'var(--space-3)',
              marginTop: 'var(--space-2)',
              alignItems: 'center',
              flexWrap: 'wrap',
            }}
          >
            <span className="tag tag-accent">{subModule.module_name}</span>
            <span style={{ fontSize: 13, color: 'var(--color-neutral-700)' }}>
              {subModule.readiness}% of counted deliverables in prod
              {stageLabel ? ` · ${stageLabel}` : ''}
            </span>
            <span style={{ fontSize: 13, color: 'var(--color-neutral-700)' }}>
              target {subModule.fni_target_date ?? 'not set'}
            </span>
            <span style={{ fontSize: 13, color: 'var(--color-neutral-700)' }}>
              {assigneeLine(subModule.owners) ?? 'nobody assigned yet'}
              {/* The old typed-in name, shown until somebody is assigned for real. */}
              {subModule.owner && subModule.owners.length === 0 ? ` · was "${subModule.owner}"` : ''}
            </span>
          </div>
        </div>

        <div style={{ display: 'flex', gap: 'var(--space-2)', flex: 'none' }}>
          <Link href="/drift" className="btn btn-secondary">
            Check drift
          </Link>
          <button
            type="button"
            className="btn btn-primary"
            disabled={!canConfirmProd || subModule.closed}
            title={canConfirmProd ? undefined : reasonFor('prod.confirm')}
            onClick={async () => {
              const meta = await apply(null, () =>
                send<Snapshot>(`/api/v1/sub-modules/${subModule.id}/confirm-prod`, 'POST'),
              );
              if (meta) {
                setNotice(
                  `Marked ${meta.cells_changed} cell${meta.cells_changed === 1 ? '' : 's'} loaded in prod. Every change is stamped with your name.`,
                );
              }
            }}
          >
            Mark loaded in prod
          </button>
        </div>
      </div>

      <SubModuleTabs tab={tab} counts={tabCounts} onChange={chooseTab} />

      {tab === 'deliverables' ? (
        <div
          className="split"
          style={{
            display: 'grid',
            gridTemplateColumns: '1.1fr 1fr',
            gap: 'var(--space-8)',
            alignItems: 'start',
          }}
        >
          <div>
            <DeliverablesEditor subModule={subModule} />
          </div>
          <div>
            <SectionHeading first>Handover &amp; closure</SectionHeading>
            <Blueprint style={{ marginBottom: 'var(--space-8)' }}>
              {handover.map((step) => {
                const tone = step.ok ? TONE_STYLE.done : TONE_STYLE.none;
                return (
                  <div
                    key={step.label}
                    style={{
                      display: 'flex',
                      alignItems: 'flex-start',
                      gap: 'var(--space-3)',
                      padding: 'var(--space-3) 0',
                      borderBottom: '1px solid var(--color-divider)',
                    }}
                  >
                    <span
                      aria-hidden
                      style={{
                        width: 20,
                        height: 20,
                        flex: 'none',
                        marginTop: 2,
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        fontSize: 11,
                        background: tone.bg,
                        color: tone.fg,
                        border: `1px solid ${tone.border}`,
                      }}
                    >
                      {step.ok ? '●' : '○'}
                    </span>
                    <div style={{ flex: 1, minWidth: 0 }}>
                      <div style={{ fontSize: 13 }}>{step.label}</div>
                      <div style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>{step.by}</div>
                    </div>
                    <span
                      style={{
                        fontFamily: 'var(--font-heading)',
                        fontSize: 13,
                        letterSpacing: '.07em',
                        textTransform: 'uppercase',
                        color: 'var(--color-neutral-700)',
                        flex: 'none',
                      }}
                    >
                      {step.ok ? 'done' : 'pending'}
                    </span>
                  </div>
                );
              })}

              <div
                style={{
                  display: 'flex',
                  gap: 'var(--space-2)',
                  alignItems: 'center',
                  flexWrap: 'wrap',
                  paddingTop: 'var(--space-4)',
                }}
              >
                <span style={{ fontSize: 13, color: 'var(--color-neutral-700)' }}>FNI target date</span>
                <input
                  className="input"
                  type="date"
                  style={{ width: 170 }}
                  value={subModule.fni_target_date ?? ''}
                  disabled={!canSetDate}
                  title={canSetDate ? undefined : reasonFor('fni.date')}
                  onChange={(event) => {
                    const value = event.target.value;
                    void apply(null, () =>
                      send<Snapshot>(`/api/v1/sub-modules/${subModule.id}`, 'PATCH', {
                        fni_target_date: value || null,
                      }),
                    );
                  }}
                />
                <button
                  type="button"
                  className="btn btn-primary"
                  disabled={signOffDisabled}
                  title={signOffReason || undefined}
                  onClick={() =>
                    void apply(null, () =>
                      send<Snapshot>(`/api/v1/sub-modules/${subModule.id}/fni`, 'POST', {
                        close: !subModule.closed,
                      }),
                    )
                  }
                >
                  {subModule.closed ? 'Reopen activity' : 'Mark FNI done'}
                </button>
              </div>

              {signOffReason ? (
                <div
                  style={{
                    marginTop: 'var(--space-3)',
                    fontSize: 12,
                    color: 'var(--color-neutral-700)',
                    textWrap: 'pretty',
                  }}
                >
                  {signOffReason}
                </div>
              ) : null}

              {subModule.closed ? (
                <div
                  style={{
                    marginTop: 'var(--space-4)',
                    padding: 'var(--space-3) var(--space-4)',
                    background: 'var(--color-accent)',
                    color: 'var(--color-bg)',
                    fontFamily: 'var(--font-heading)',
                    fontSize: 15,
                    letterSpacing: '.05em',
                    textTransform: 'uppercase',
                  }}
                >
                  Closed — prod FNI signed off, our part is complete
                </div>
              ) : null}
            </Blueprint>

            <SectionHeading first>{words.subActivity.many}</SectionHeading>
            <div className="bordered">
              {subModule.sub_activities.map((subActivity) => {
                const editing = renaming?.id === subActivity.id;
                return (
                  <div key={subActivity.id} style={{ borderBottom: '1px solid var(--color-divider)' }}>
                  <div
                    style={{
                      display: 'flex',
                      alignItems: 'center',
                      gap: 'var(--space-3)',
                      padding: 'var(--space-3) var(--space-4)',
                    }}
                  >
                    {editing ? (
                      <form
                        onSubmit={(event) => {
                          event.preventDefault();
                          const value = renaming.value.trim();
                          if (!value || value === subActivity.name) {
                            setRenaming(null);
                            return;
                          }
                          void apply(null, () =>
                            send<Snapshot>(
                              `/api/v1/sub-modules/${subModule.id}/sub-activities/${subActivity.id}`,
                              'PATCH',
                              { name: value },
                            ),
                            // Closed only on success. On a failure the editor stays open with what
                            // was typed, beside the error, rather than discarding it.
                          ).then((saved) => {
                            if (saved) setRenaming(null);
                          });
                        }}
                        style={{ flex: 1, display: 'flex', gap: 'var(--space-2)' }}
                      >
                        <input
                          className="input"
                          autoFocus
                          style={{ flex: 1 }}
                          value={renaming.value}
                          onChange={(event) => setRenaming({ id: subActivity.id, value: event.target.value })}
                          onKeyDown={(event) => {
                            if (event.key === 'Escape') setRenaming(null);
                          }}
                          aria-label={`Rename ${subActivity.name}`}
                        />
                        <button type="submit" className="btn btn-secondary">
                          Save
                        </button>
                      </form>
                    ) : (
                      <span style={{ flex: 1, fontSize: 13 }}>{subActivity.name}</span>
                    )}

                    {editing ? null : (
                      <>
                        <span className="bar" style={{ width: 110, flex: 'none', height: 6 }} aria-hidden>
                          <span style={{ width: `${subActivity.readiness}%` }} />
                        </span>
                        <span
                          className="tabular"
                          style={{
                            width: 38,
                            flex: 'none',
                            textAlign: 'right',
                            fontFamily: 'var(--font-heading)',
                            fontSize: 15,
                          }}
                        >
                          {subActivity.readiness}
                        </span>
                        <div style={{ display: 'flex', gap: 'var(--space-2)', flex: 'none' }}>
                          <button
                            type="button"
                            aria-expanded={teamOpen === subActivity.id}
                            title={`People and dates on ${subActivity.name}`}
                            onClick={() => setTeamOpen(teamOpen === subActivity.id ? null : subActivity.id)}
                            style={subActivityActionStyle(true)}
                          >
                            team{peopleOn(subActivity.owners) ? ` (${peopleOn(subActivity.owners)})` : ''} &amp; dates
                          </button>
                          <button
                            type="button"
                            disabled={!canEdit}
                            title={canEdit ? undefined : reasonFor('module.edit')}
                            onClick={() => setRenaming({ id: subActivity.id, value: subActivity.name })}
                            style={subActivityActionStyle(canEdit)}
                          >
                            rename
                          </button>
                          <button
                            type="button"
                            disabled={!canEdit}
                            title={
                              canEdit
                                ? subModule.sub_activities.length === 1
                                  ? 'Removing the last sub-activity gives the module its own row back, keeping what it currently shows'
                                  : `Remove ${subActivity.name} and its deliverable row`
                                : reasonFor('module.edit')
                            }
                            onClick={() => {
                              // Its whole row of deliverables goes with it. The last one is the
                              // exception — the module keeps what it shows — and the question says so.
                              const question =
                                subModule.sub_activities.length === 1
                                  ? `Remove ${subActivity.name}?\n\nIt is the last one, so the ${words.subModule.lower} gets its own row back, keeping what it currently shows.`
                                  : `Remove ${subActivity.name}?\n\nIts row of deliverables, and every status recorded on it, is deleted with it.`;
                              if (!window.confirm(question)) return;
                              void apply(null, () =>
                                send<Snapshot>(
                                  `/api/v1/sub-modules/${subModule.id}/sub-activities/${subActivity.id}`,
                                  'DELETE',
                                ),
                              );
                            }}
                            style={subActivityActionStyle(canEdit)}
                          >
                            remove
                          </button>
                        </div>
                      </>
                    )}
                  </div>
                  {teamOpen === subActivity.id ? (
                    <div style={{ padding: '0 var(--space-4) var(--space-3)' }}>
                      <TeamPanel scopeType="sub_activity" scopeId={subActivity.id} groups={subActivity.owners} compact />
                    </div>
                  ) : null}
                  </div>
                );
              })}
              {subModule.sub_activities.length === 0 ? (
                <div style={{ padding: 'var(--space-3) var(--space-4)', fontSize: 13, color: 'var(--color-neutral-600)' }}>
                  None.
                </div>
              ) : null}

              <form
                onSubmit={(event) => {
                  event.preventDefault();
                  if (!newSubActivity.trim()) return;
                  void apply(null, () =>
                    send<Snapshot>(`/api/v1/sub-modules/${subModule.id}/sub-activities`, 'POST', {
                      name: newSubActivity.trim(),
                    }),
                  ).then((result) => {
                    if (result) setNewSubActivity('');
                  });
                }}
                style={{
                  display: 'flex',
                  gap: 'var(--space-2)',
                  padding: 'var(--space-3) var(--space-4)',
                  alignItems: 'center',
                }}
              >
                <input
                  className="input"
                  style={{ flex: 1 }}
                  value={newSubActivity}
                  onChange={(event) => setNewSubActivity(event.target.value)}
                  placeholder={`New ${words.subActivity.lower}, e.g. Deletion`}
                  aria-label={`New ${words.subActivity.lower} name`}
                />
                <button
                  type="submit"
                  className="btn btn-secondary"
                  disabled={!canEdit || subModule.closed}
                  title={
                    canEdit
                      ? subModule.closed
                        ? `This ${words.subModule.lower} is closed. Reopen it before changing its ${words.subActivity.lowerMany}.`
                        : undefined
                      : reasonFor('module.edit')
                  }
                >
                  Add
                </button>
              </form>
            </div>
            <div
              style={{
                marginTop: 'var(--space-2)',
                fontSize: 12,
                color: 'var(--color-neutral-600)',
                lineHeight: 1.4,
                textWrap: 'pretty',
              }}
            >
              {subModule.sub_activities.length
                ? 'Each deliverable is a roll-up: it only counts as done when every sub-activity is done. Open a row under Deliverables to change each sub-activity, and use “team & dates” to assign people and due dates per sub-activity.'
                : 'This module has no sub-activities — its deliverable row is tracked directly. Adding the first one turns that row into a roll-up and carries the deliverables it already holds onto that sub-activity.'}
            </div>

          </div>
        </div>
      ) : null}

      {tab === 'process' ? <ProcessPanel subModule={subModule} /> : null}

      {tab === 'checklist' ? (
        <>
          <StepChecklist
            lists={subModule.step_lists}
            heading="Checklist"
            emptyNote={
              can('project.config')
                ? `No checklist on this ${words.subModule.lower} yet. Build one on Configure → Checklists — write each step once, then attach a named list of them here.`
                : `No checklist on this ${words.subModule.lower} yet. A project admin sets these up.`
            }
          />

          {subModule.sub_activities.map((subActivity) => (
            <StepChecklist
              key={`steps-${subActivity.id}`}
              lists={subActivity.step_lists}
              heading={`Checklist · ${subActivity.name}`}
              // Null, not a note: a sub-activity with no checklist of its own is the normal
              // case — the list sits on the activity above and pushing one down is the
              // exception. Saying "none" under every sub-activity would be noise.
              emptyNote={null}
            />
          ))}

        </>
      ) : null}

      {tab === 'team' ? (
        <>
          <TeamPanel
            scopeType="sub_module"
            scopeId={subModule.id}
            groups={subModule.owners}
          />

        </>
      ) : null}

      {tab === 'tickets' ? (
        <>
          <TicketsPanel
            scopeType="sub_module"
            scopeId={subModule.id}
            threads={snapshot.tickets.filter((ticket) => ticket.sub_module_id === subModule.id)}
            boardHref={`/tickets?sub_module=${subModule.id}`}
          />

        </>
      ) : null}

      {tab === 'timeline' ? (
        <div
          className="split"
          style={{
            display: 'grid',
            gridTemplateColumns: '1.1fr 1fr',
            gap: 'var(--space-8)',
            alignItems: 'start',
          }}
        >
          <div>
          {logOptions.length > 0 ? (
            <>
              <SectionHeading first>Log work</SectionHeading>
              <Blueprint>
                <LogWorkForm options={logOptions} defaultSubModuleId={subModule.id} compact />
              </Blueprint>
            </>
          ) : null}

          <Timeline subModule={subModule} />

          </div>
          <div>
          <SectionHeading first>
            Last execution ·{' '}
            {subModule.last_run ? `CHILD_REQ_ID ${subModule.last_run.child_req_id}` : 'no execution recorded'}
          </SectionHeading>
          <div className="bordered">
            {subModule.last_run?.phases.map((phase) => (
              <div
                key={phase.name}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 'var(--space-3)',
                  padding: 'var(--space-2) var(--space-4)',
                  borderBottom: '1px solid var(--color-divider)',
                }}
              >
                <span
                  aria-hidden
                  style={{
                    width: 7,
                    height: 7,
                    flex: 'none',
                    background: phase.ok ? 'var(--color-accent)' : 'var(--color-neutral-300)',
                  }}
                />
                <span className="mono" style={{ flex: 1, fontSize: 12 }}>
                  {phase.name}
                </span>
                <span style={{ fontSize: 12, color: 'var(--color-neutral-700)' }}>{phase.steps}</span>
                <span className="tabular" style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                  {phase.duration}
                </span>
              </div>
            ))}
            {!subModule.last_run ? (
              <div style={{ padding: 'var(--space-3) var(--space-4)', fontSize: 12, color: 'var(--color-neutral-600)' }}>
                No run has reported against this sub-module.
              </div>
            ) : null}
          </div>

          <SectionHeading>Artifacts</SectionHeading>
          <div className="bordered">
            {subModule.last_run?.artifacts.map((artifact) => (
              <div
                key={artifact.path}
                style={{
                  display: 'flex',
                  alignItems: 'baseline',
                  gap: 'var(--space-3)',
                  padding: 'var(--space-2) var(--space-4)',
                  borderBottom: '1px solid var(--color-divider)',
                }}
              >
                <span
                  style={{
                    fontFamily: 'var(--font-heading)',
                    fontSize: 12,
                    letterSpacing: '.1em',
                    textTransform: 'uppercase',
                    color: 'var(--color-neutral-600)',
                    width: 70,
                    flex: 'none',
                  }}
                >
                  {artifact.kind}
                </span>
                <span className="mono" style={{ flex: 1, fontSize: 12, wordBreak: 'break-all' }}>
                  {artifact.path}
                </span>
                <span
                  className="tabular"
                  style={{ fontSize: 12, color: 'var(--color-neutral-700)', flex: 'none' }}
                >
                  {artifact.size}
                </span>
              </div>
            ))}
            {!subModule.last_run ? (
              <div style={{ padding: 'var(--space-3) var(--space-4)', fontSize: 12, color: 'var(--color-neutral-600)' }}>
                None.
              </div>
            ) : null}
          </div>

          </div>
        </div>
      ) : null}

      {tab === 'links' ? (
        <>
          <SectionHeading first>Links</SectionHeading>
          <Blueprint padded={false}>
            {subModule.links.map((link) => (
              <div
                key={link.id}
                style={{
                  display: 'flex',
                  alignItems: 'baseline',
                  gap: 'var(--space-3)',
                  padding: 'var(--space-3) var(--space-4)',
                  borderBottom: '1px solid var(--color-divider)',
                }}
              >
                <span className="tag tag-neutral" style={{ flex: 'none' }}>
                  {link.type}
                </span>
                <div style={{ flex: 1, minWidth: 0 }}>
                  <a href={link.url} style={{ fontSize: 13 }} target="_blank" rel="noreferrer noopener">
                    {link.label}
                  </a>
                  <div
                    className="mono"
                    style={{
                      fontSize: 11,
                      color: 'var(--color-neutral-600)',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                    }}
                  >
                    {link.url}
                  </div>
                </div>
                <button
                  type="button"
                  disabled={!canEdit}
                  title={canEdit ? undefined : reasonFor('module.edit')}
                  onClick={() =>
                    void apply(null, () => send<Snapshot>(`/api/v1/links/${link.id}`, 'DELETE'))
                  }
                  style={{
                    fontSize: 12,
                    color: 'var(--color-neutral-600)',
                    border: 0,
                    background: 'transparent',
                    cursor: canEdit ? 'pointer' : 'not-allowed',
                    flex: 'none',
                  }}
                >
                  remove
                </button>
              </div>
            ))}
            <form
              onSubmit={(event) => {
                event.preventDefault();
                if (!linkUrl.trim()) return;
                void apply(null, () =>
                  send<Snapshot>(`/api/v1/sub-modules/${subModule.id}/links`, 'POST', {
                    type: linkType,
                    label: linkLabel,
                    url: linkUrl,
                  }),
                ).then((result) => {
                  if (result) {
                    setLinkLabel('');
                    setLinkUrl('');
                  }
                });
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
                style={{ width: 130 }}
                value={linkType}
                onChange={(event) => setLinkType(event.target.value)}
                aria-label="Link type"
              >
                {linkTypes.map((type) => (
                  <option key={type} value={type}>
                    {type}
                  </option>
                ))}
              </select>
              <input
                className="input"
                style={{ width: 140 }}
                value={linkLabel}
                onChange={(event) => setLinkLabel(event.target.value)}
                placeholder="Label"
                aria-label="Link label"
              />
              <input
                className="input"
                style={{ flex: 1, minWidth: 160 }}
                value={linkUrl}
                onChange={(event) => setLinkUrl(event.target.value)}
                placeholder="https://…"
                aria-label="Link URL"
              />
              <button
                type="submit"
                className="btn btn-primary"
                disabled={!canEdit}
                title={canEdit ? undefined : reasonFor('module.edit')}
              >
                Add link
              </button>
            </form>
          </Blueprint>
        </>
      ) : null}
    </div>
  );
}
