'use client';

import Link from 'next/link';
import { useMemo, useState, type ReactNode } from 'react';
import { useTracker } from '@/components/TrackerProvider';
import { PageTitle } from '@/components/primitives';
import { PROCESS_STATUS_LABEL, pipelinePosition, type PipelinePosition } from '@/lib/shared/process';
import { matchesQuery } from '@/lib/shared/search';
import { columnDisplayLabel, missingLine, type ColumnView, type SubModuleView } from '@/lib/shared/views';

type GroupBy = 'process' | 'readiness';

interface Column {
  id: string;
  label: string;
  /** Under the label: what moves a sub-module out of this column. */
  hint?: string;
  items: { subModule: SubModuleView; position?: PipelinePosition }[];
}

/**
 * Pipeline — every sub-module, placed in the process stage it has reached.
 *
 * Nothing here is moved by hand. A stage that follows deliverable columns (Configure → Process
 * stages) is in progress as soon as one of its cells moves and done when all of them are, so a
 * sub-module walks across this board as its matrix is filled in. Stages that are a person's
 * judgement (requirement clear, say) are marked on the sub-module and move it the same way.
 *
 * A project with no process stages falls back to readiness buckets: the configured stage names,
 * split evenly over 0–100%.
 */
export default function PipelinePage() {
  const { snapshot, subModuleHref, words } = useTracker();
  const processStages = useMemo(
    () => (snapshot.config.process_stages ?? []).filter((stage) => !stage.archived),
    [snapshot.config.process_stages],
  );
  const readinessStages = snapshot.config.stages;
  const columnsByKey = useMemo(
    () => new Map(snapshot.config.columns.map((column) => [column.key, column])),
    [snapshot.config.columns],
  );

  const [groupBy, setGroupBy] = useState<GroupBy>('process');
  const [moduleFilter, setModuleFilter] = useState('');
  const [search, setSearch] = useState('');
  const mode: GroupBy = processStages.length && groupBy === 'process' ? 'process' : 'readiness';

  const shown = useMemo(
    () =>
      snapshot.sub_modules.filter(
        (subModule) =>
          (!moduleFilter || subModule.module_name === moduleFilter) &&
          matchesQuery({ value: subModule.id, label: subModule.name, hint: subModule.module_name }, search),
      ),
    [snapshot.sub_modules, moduleFilter, search],
  );

  const columns: Column[] = useMemo(() => {
    if (mode === 'readiness') {
      return readinessStages.map((stage, index) => ({
        id: stage.id,
        label: stage.label,
        items: shown.filter((subModule) => subModule.stage_index === index).map((subModule) => ({ subModule })),
      }));
    }
    const placed = shown.map((subModule) => ({ subModule, position: pipelinePosition(subModule.process ?? []) }));
    const list: Column[] = processStages.map((stage, index) => {
      const followed = (stage.column_keys ?? [])
        .map((key) => columnsByKey.get(key))
        .filter((column): column is ColumnView => Boolean(column?.active))
        .map(
          (column) =>
            columnDisplayLabel(column) +
            ((stage.optional_column_keys ?? []).includes(column.key) ? ' (not required)' : ''),
        );
      return {
        id: stage.id,
        label: stage.name,
        hint: followed.length ? `auto · ${followed.join(', ')}` : 'marked by hand',
        items: placed.filter((item) => item.position.index === index),
      };
    });
    list.push({
      id: 'finished',
      label: 'Finished',
      hint: 'every stage done or skipped',
      items: placed.filter((item) => item.position.index >= processStages.length),
    });
    return list;
  }, [mode, readinessStages, processStages, shown, columnsByKey]);

  if (processStages.length === 0 && readinessStages.length === 0) {
    return (
      <div className="page-full">
        <PageTitle title="Pipeline" lede="No process stages are configured for this project yet." />
        <Link href="/configure?tab=workflow" className="btn btn-secondary">
          Configure process stages
        </Link>
      </div>
    );
  }

  return (
    <div className="page-full">
      <PageTitle
        title="Pipeline"
        lede={
          mode === 'process'
            ? `Every ${words.subModule.lower}, in the process stage it has reached. Stages marked “auto” follow deliverable columns and move on their own as the matrix is updated; the rest move when they are marked on the ${words.subModule.lower}.`
            : `The same ${words.subModule.lowerMany}, placed by how far their deliverables have got.`
        }
      />

      <div
        style={{
          display: 'flex',
          gap: 'var(--space-3)',
          alignItems: 'center',
          flexWrap: 'wrap',
          marginBottom: 'var(--space-3)',
        }}
      >
        {processStages.length ? (
          <div role="group" aria-label="Group by" style={{ display: 'flex', gap: 0 }}>
            {(['process', 'readiness'] as GroupBy[]).map((option) => (
              <button
                key={option}
                type="button"
                className={mode === option ? 'btn btn-primary' : 'btn btn-secondary'}
                aria-pressed={mode === option}
                onClick={() => setGroupBy(option)}
                disabled={option === 'readiness' && readinessStages.length === 0}
              >
                {option === 'process' ? 'By process stage' : 'By readiness'}
              </button>
            ))}
          </div>
        ) : null}
        <select
          className="input"
          style={{ width: 180 }}
          value={moduleFilter}
          aria-label={`Filter by ${words.module.lower}`}
          onChange={(event) => setModuleFilter(event.target.value)}
        >
          <option value="">Every {words.module.lower}</option>
          {snapshot.config.module_names.map((name) => (
            <option key={name} value={name}>
              {name}
            </option>
          ))}
        </select>
        <input
          className="input"
          type="search"
          style={{ width: 240 }}
          value={search}
          placeholder={`Find a ${words.subModule.lower}`}
          aria-label={`Find a ${words.subModule.lower}`}
          onChange={(event) => setSearch(event.target.value)}
        />
        <span style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
          {shown.length} of {snapshot.sub_modules.length}
        </span>
      </div>

      <div
        style={{
          display: 'grid',
          gridTemplateColumns: `repeat(${columns.length}, minmax(180px, 1fr))`,
          gap: 1,
          background: 'var(--color-divider)',
          border: '1px solid var(--color-divider)',
          overflowX: 'auto',
        }}
      >
        {columns.map((column) => (
          <div key={column.id} style={{ background: 'var(--color-bg)', paddingBottom: 'var(--space-4)' }}>
            <div
              style={{
                padding: 'var(--space-3)',
                borderBottom: '1px solid var(--color-divider)',
              }}
            >
              <div
                style={{
                  display: 'flex',
                  alignItems: 'baseline',
                  justifyContent: 'space-between',
                  gap: 'var(--space-2)',
                }}
              >
                <span
                  style={{
                    fontFamily: 'var(--font-heading)',
                    fontWeight: 600,
                    fontSize: 14,
                    letterSpacing: '.08em',
                    textTransform: 'uppercase',
                    lineHeight: 1.15,
                  }}
                >
                  {column.label}
                </span>
                <span className="mono" style={{ fontSize: 12, color: 'var(--color-neutral-600)' }}>
                  {column.items.length}
                </span>
              </div>
              {column.hint ? (
                <div style={{ marginTop: 4, fontSize: 11, color: 'var(--color-neutral-600)', lineHeight: 1.3 }}>
                  {column.hint}
                </div>
              ) : null}
            </div>

            <div
              style={{
                padding: 'var(--space-3) var(--space-3) 0',
                display: 'flex',
                flexDirection: 'column',
                gap: 'var(--space-3)',
              }}
            >
              {column.items.map(({ subModule, position }) => (
                <Card key={subModule.id} subModule={subModule} href={subModuleHref(subModule.id)}>
                  {position ? <PositionLine position={position} /> : null}
                </Card>
              ))}
            </div>
          </div>
        ))}
      </div>
    </div>
  );
}

function Card({ subModule, href, children }: { subModule: SubModuleView; href: string; children?: ReactNode }) {
  return (
    <Link
      href={href}
      style={{
        border: '1px solid var(--color-neutral-400)',
        background: 'var(--color-surface)',
        boxShadow: 'var(--shadow-sm)',
        padding: 'var(--space-3)',
        color: 'inherit',
        display: 'block',
      }}
    >
      <div style={{ display: 'flex', alignItems: 'baseline', justifyContent: 'space-between', gap: 'var(--space-2)' }}>
        <span className="tag tag-accent">{subModule.module_name}</span>
        <span className="tabular" style={{ fontFamily: 'var(--font-heading)', fontSize: 13 }}>
          {subModule.readiness}%
        </span>
      </div>
      <div style={{ marginTop: 'var(--space-2)', fontSize: 12, lineHeight: 1.3, wordBreak: 'break-word' }}>
        {subModule.name}
        {subModule.closed ? (
          <span className="tag tag-neutral" style={{ marginLeft: 6, fontSize: 10 }}>
            signed off
          </span>
        ) : null}
      </div>
      {children}
      {subModule.missing.length ? (
        <div
          style={{
            marginTop: 'var(--space-2)',
            paddingTop: 'var(--space-2)',
            borderTop: '1px dotted var(--color-neutral-400)',
            fontSize: 11,
            lineHeight: 1.3,
            color: 'var(--color-neutral-700)',
          }}
        >
          {missingLine(subModule.missing)}
        </div>
      ) : null}
    </Link>
  );
}

/** "In progress · 2 days late" and, if it jumped any, "not marked: Requirement done by SME". */
function PositionLine({ position }: { position: PipelinePosition }) {
  const { step, passed } = position;
  return (
    <div style={{ marginTop: 'var(--space-2)', fontSize: 11, lineHeight: 1.3 }}>
      {step ? (
        <div style={{ color: step.days_late > 0 ? 'var(--color-danger)' : 'var(--color-neutral-700)' }}>
          {PROCESS_STATUS_LABEL[step.status]}
          {step.days_late > 0 ? ` · ${step.days_late} day${step.days_late === 1 ? '' : 's'} late` : ''}
          {step.days_late === 0 && step.planned_date ? ` · due ${step.planned_date}` : ''}
        </div>
      ) : null}
      {passed.length ? (
        <div
          style={{ color: 'var(--color-warning)' }}
          title={`Moved past without being marked: ${passed.map((item) => item.name).join(', ')}`}
        >
          {passed.length === 1
            ? `not marked: ${passed[0]?.name}`
            : `${passed.length} earlier stages not marked`}
        </div>
      ) : null}
    </div>
  );
}
