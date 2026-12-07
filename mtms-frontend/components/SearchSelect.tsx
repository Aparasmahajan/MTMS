'use client';

import { useEffect, useId, useMemo, useRef, useState, type CSSProperties } from 'react';
import { matchesQuery, type SearchOption } from '@/lib/shared/search';

export type { SearchOption };

/**
 * A select you can type into. A plain `<select>` with a few hundred sub-modules in it is a
 * scroll, not a choice; this narrows the list as you type and picks with the keyboard.
 *
 * Shows the chosen option's label until focused; then the box is a search field. Escape or
 * leaving the field without choosing keeps the old value.
 */
export function SearchSelect({
  options,
  value,
  onChange,
  placeholder = 'Search…',
  ariaLabel,
  style,
  disabled = false,
  limit = 60,
}: {
  options: SearchOption[];
  value: string;
  onChange: (value: string) => void;
  placeholder?: string;
  ariaLabel: string;
  style?: CSSProperties;
  disabled?: boolean;
  /** How many matches to draw at once; the rest are a few more keystrokes away. */
  limit?: number;
}) {
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const root = useRef<HTMLDivElement>(null);
  const list = useRef<HTMLUListElement>(null);
  const listId = useId();

  const selected = options.find((option) => option.value === value);
  const matches = useMemo(() => options.filter((option) => matchesQuery(option, query)), [options, query]);
  const shown = matches.slice(0, limit);

  useEffect(() => {
    if (!open) return;
    const close = (event: MouseEvent) => {
      if (root.current && !root.current.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, [open]);

  useEffect(() => {
    list.current
      ?.querySelector<HTMLElement>(`[data-index="${active}"]`)
      ?.scrollIntoView({ block: 'nearest' });
  }, [active]);

  function choose(option: SearchOption | undefined) {
    if (!option) return;
    onChange(option.value);
    setOpen(false);
    setQuery('');
  }

  return (
    <div ref={root} style={{ position: 'relative', ...style }}>
      <input
        className="input"
        role="combobox"
        aria-label={ariaLabel}
        aria-expanded={open}
        aria-controls={listId}
        aria-autocomplete="list"
        disabled={disabled}
        style={{ width: '100%' }}
        placeholder={selected ? selected.label : placeholder}
        value={open ? query : (selected?.label ?? '')}
        onFocus={(event) => {
          setOpen(true);
          setQuery('');
          setActive(
            Math.max(
              0,
              options.findIndex((option) => option.value === value),
            ),
          );
          event.target.select();
        }}
        onChange={(event) => {
          setQuery(event.target.value);
          setActive(0);
          setOpen(true);
        }}
        onKeyDown={(event) => {
          if (event.key === 'ArrowDown') {
            event.preventDefault();
            setOpen(true);
            setActive((index) => Math.min(index + 1, shown.length - 1));
          } else if (event.key === 'ArrowUp') {
            event.preventDefault();
            setActive((index) => Math.max(index - 1, 0));
          } else if (event.key === 'Enter') {
            if (open) {
              event.preventDefault();
              choose(shown[active]);
            }
          } else if (event.key === 'Escape') {
            setOpen(false);
            setQuery('');
          } else if (event.key === 'Tab') {
            setOpen(false);
          }
        }}
      />
      {open ? (
        <ul
          ref={list}
          id={listId}
          role="listbox"
          className="scroll-subtle"
          style={{
            position: 'absolute',
            zIndex: 30,
            top: '100%',
            left: 0,
            right: 0,
            minWidth: 240,
            maxHeight: 320,
            overflowY: 'auto',
            margin: 0,
            padding: 0,
            listStyle: 'none',
            background: 'var(--color-surface)',
            border: '1px solid var(--color-divider)',
            boxShadow: 'var(--shadow-md)',
          }}
        >
          {shown.map((option, index) => (
            <li
              key={option.value}
              role="option"
              data-index={index}
              aria-selected={option.value === value}
              onMouseDown={(event) => {
                event.preventDefault();
                choose(option);
              }}
              onMouseEnter={() => setActive(index)}
              style={{
                padding: '6px 10px',
                fontSize: 13,
                cursor: 'pointer',
                background: index === active ? 'var(--color-accent-100)' : 'transparent',
                fontWeight: option.value === value ? 600 : 400,
                display: 'flex',
                gap: 8,
                alignItems: 'baseline',
              }}
            >
              <span style={{ wordBreak: 'break-word' }}>{option.label}</span>
              {option.hint ? (
                <span
                  style={{
                    marginLeft: 'auto',
                    fontSize: 11,
                    color: 'var(--color-neutral-600)',
                    flex: 'none',
                  }}
                >
                  {option.hint}
                </span>
              ) : null}
            </li>
          ))}
          {matches.length === 0 ? (
            <li style={{ padding: '6px 10px', fontSize: 13, color: 'var(--color-neutral-600)' }}>
              No match.
            </li>
          ) : null}
          {matches.length > shown.length ? (
            <li style={{ padding: '6px 10px', fontSize: 11, color: 'var(--color-neutral-600)' }}>
              {matches.length - shown.length} more — keep typing to narrow it down.
            </li>
          ) : null}
        </ul>
      ) : null}
    </div>
  );
}
