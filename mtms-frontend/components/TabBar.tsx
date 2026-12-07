'use client';

/**
 * A row of tabs for a screen's sections, one shown at a time. A count after a label is the thing
 * worth opening the tab for — open tickets, people, stages done — not a total of everything in it.
 */
export function TabBar<T extends string>({
  tabs,
  tab,
  counts = {},
  onChange,
  label = 'Sections',
}: {
  tabs: readonly { key: T; label: string }[];
  tab: T;
  counts?: Partial<Record<T, string>>;
  onChange: (tab: T) => void;
  label?: string;
}) {
  return (
    <div
      role="tablist"
      aria-label={label}
      style={{
        display: 'flex',
        flexWrap: 'wrap',
        borderBottom: '1px solid var(--color-divider)',
        margin: 'var(--space-4) 0 var(--space-6)',
      }}
    >
      {tabs.map((entry) => {
        const active = entry.key === tab;
        return (
          <button
            key={entry.key}
            type="button"
            role="tab"
            aria-selected={active}
            className="hoverable"
            onClick={() => onChange(entry.key)}
            style={{
              position: 'relative',
              padding: 'var(--space-2) var(--space-3)',
              border: 0,
              background: 'transparent',
              cursor: 'pointer',
              fontFamily: 'var(--font-heading)',
              fontSize: 14,
              letterSpacing: '.04em',
              textTransform: 'uppercase',
              color: active ? 'var(--color-text)' : 'var(--color-neutral-700)',
            }}
          >
            {entry.label}
            {counts[entry.key] ? (
              <span
                className="tabular"
                style={{
                  marginLeft: 6,
                  fontFamily: 'var(--font-body)',
                  fontSize: 11,
                  textTransform: 'none',
                  color: 'var(--color-neutral-600)',
                }}
              >
                {counts[entry.key]}
              </span>
            ) : null}
            {active ? (
              <span
                style={{
                  position: 'absolute',
                  left: 0,
                  right: 0,
                  bottom: -1,
                  height: 2,
                  background: 'var(--color-accent)',
                }}
              />
            ) : null}
          </button>
        );
      })}
    </div>
  );
}
