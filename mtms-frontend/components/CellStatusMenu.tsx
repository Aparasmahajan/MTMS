'use client';

import { useCallback, useEffect, useRef } from 'react';
import { useDismiss } from '@/lib/client/useDismiss';
import { NOT_REQUIRED, statusEntry, TONE_STYLE } from '@/lib/shared/vocabulary';
import type { ColumnView } from '@/lib/shared/views';

/**
 * Pick a cell's status directly instead of clicking through the cycle — and the only way on the
 * matrix to mark a deliverable "Not required", which is never part of the cycle.
 *
 * Opened at the pointer (right-click on a cell). On a rolled-up cell the choice is applied to
 * every sub-activity under it, which is what "not required on this sub-module" means.
 */
export function CellStatusMenu({
  x,
  y,
  column,
  current,
  heading,
  onPick,
  onClose,
}: {
  x: number;
  y: number;
  column: ColumnView;
  current: string;
  /** "SBC · 5_SIP_FILTER · VALID.Y·PRE", or with "every sub-activity". */
  heading: string;
  onPick: (status: string) => void;
  onClose: () => void;
}) {
  const root = useRef<HTMLDivElement>(null);
  const close = useCallback(() => onClose(), [onClose]);
  useDismiss(root, true, close);

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.key === 'Escape') onClose();
    };
    window.addEventListener('keydown', onKey);
    window.addEventListener('scroll', onClose, true);
    root.current?.querySelector<HTMLButtonElement>('button')?.focus();
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('scroll', onClose, true);
    };
  }, [onClose]);

  const options = column.allowed.includes(NOT_REQUIRED) ? column.allowed : [...column.allowed, NOT_REQUIRED];
  // Kept on screen: a right-click near the bottom or right edge opens upward or leftward.
  const width = 240;
  const height = 40 + options.length * 32;
  const left = typeof window === 'undefined' ? x : Math.min(x, window.innerWidth - width - 8);
  const top = typeof window === 'undefined' ? y : Math.min(y, window.innerHeight - height - 8);

  return (
    <div
      ref={root}
      role="menu"
      aria-label={`Status for ${heading}`}
      style={{
        position: 'fixed',
        left,
        top,
        zIndex: 60,
        width,
        background: 'var(--color-surface)',
        border: '1px solid var(--color-divider)',
        boxShadow: 'var(--shadow-md)',
      }}
    >
      <div
        style={{
          padding: '6px 10px',
          fontSize: 11,
          color: 'var(--color-neutral-600)',
          borderBottom: '1px solid var(--color-divider)',
          wordBreak: 'break-word',
        }}
      >
        {heading}
      </div>
      {options.map((status) => {
        const entry = statusEntry(status);
        const tone = TONE_STYLE[entry.tone];
        return (
          <button
            key={status}
            type="button"
            role="menuitemradio"
            aria-checked={status === current}
            className="hoverable"
            onClick={() => onPick(status)}
            style={{
              display: 'flex',
              alignItems: 'center',
              gap: 8,
              width: '100%',
              height: 32,
              padding: '0 10px',
              border: 0,
              background: 'transparent',
              cursor: 'pointer',
              fontSize: 13,
              fontWeight: status === current ? 600 : 400,
              textAlign: 'left',
              color: 'inherit',
            }}
          >
            <span
              aria-hidden
              style={{
                width: 18,
                height: 18,
                flex: 'none',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'center',
                fontSize: 10,
                border: `1px solid ${tone.border}`,
                background: tone.bg,
                color: tone.fg,
              }}
            >
              {entry.mark}
            </span>
            {entry.label}
            {status === current ? (
              <span style={{ marginLeft: 'auto', fontSize: 11, color: 'var(--color-neutral-600)' }}>
                current
              </span>
            ) : null}
          </button>
        );
      })}
    </div>
  );
}
