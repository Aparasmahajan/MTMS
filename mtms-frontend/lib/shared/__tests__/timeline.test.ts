import { describe, expect, it } from 'vitest';
import { collapseRepeats, timelineItems, type TimelineItem } from '../timeline';
import type { Snapshot, SubModuleView } from '../views';

const subModule = {
  id: 'sm1',
  step_lists: [],
  sub_activities: [],
} as unknown as SubModuleView;

function audit(id: string, at: string, scope: string, label: string, what: string, sub = 'sm1') {
  return { id, scope, sub_module_id: sub, sub_module_label: 'SBC · X', label, what, who: 'Paras', at };
}

const snapshot = {
  audit: [
    audit('1', '2027-01-12T09:00:00Z', 'cell', 'Lab', 'Not Loaded → Loaded in lab'),
    audit('2', '2027-01-13T10:00:00Z', 'module', 'PROCESS', 'CIQ generation done: not started → done'),
    audit('3', '2027-01-13T11:00:00Z', 'module', 'MODULE', 'renamed — A → B'),
    audit('4', '2027-01-13T11:00:00Z', 'module', 'MODULE', 'elsewhere', 'other'),
  ],
  work: {
    settings: {},
    logs: [
      {
        id: 'w1',
        user_id: 'u',
        display_name: 'Dhruv',
        sub_module_id: 'sm1',
        label: 'SBC · X',
        work_date: '2027-01-13',
        hours: 4,
        summary: 'Wrote CIQ',
        blocker: 'waiting on SME',
        created_at: '2027-01-13T12:00:00Z',
        mine: false,
      },
    ],
    leave: [],
    sees_all_logs: true,
  },
} as unknown as Snapshot;

describe('timelineItems', () => {
  it('collects this sub-module only, newest first, classified', () => {
    const items = timelineItems(snapshot, subModule);
    expect(items.map((item) => item.key)).toEqual(['ww1', 'a3', 'a2', 'a1']);
    expect(items.map((item) => item.kind)).toEqual(['work', 'change', 'process', 'deliverable']);
    expect(items[3]?.text).toBe('Lab: Not Loaded → Loaded in lab');
    expect(items[0]?.blocker).toBe('waiting on SME');
    expect(items[0]?.day).toBe('2027-01-13');
  });
});

describe('collapseRepeats', () => {
  const base: TimelineItem = { key: 'a', at: '1', day: 'd', kind: 'change', who: 'Paras', text: 'FNI reopened' };

  it('merges a run of the same thing by the same person', () => {
    const merged = collapseRepeats([
      base,
      { ...base, key: 'b' },
      { ...base, key: 'c' },
      { ...base, key: 'd', who: 'Dhruv' },
      { ...base, key: 'e' },
    ]);
    expect(merged.map((item) => [item.key, item.repeat ?? 1])).toEqual([
      ['a', 3],
      ['d', 1],
      ['e', 1],
    ]);
  });

  it('does not mutate its input', () => {
    const input = [base, { ...base, key: 'b' }];
    collapseRepeats(input);
    expect(input[0]?.repeat).toBeUndefined();
  });
});
