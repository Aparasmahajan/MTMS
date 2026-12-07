import { describe, expect, it } from 'vitest';
import { delayByCause, openTicketsByStage, overdueAssignments, processSummary } from '../overview';
import type { OwnerView, ProcessStepView, Snapshot, SubModuleView, ThreadView, TicketStageView } from '../views';

const step = (stage_id: string, status: ProcessStepView['status'], days_late = 0): ProcessStepView => ({
  stage_id,
  name: stage_id,
  status,
  days_late,
  can_mark: false,
});

const subModule = (over: Partial<SubModuleView>): SubModuleView =>
  ({
    id: 'sm',
    module_name: 'SBC',
    name: 'X',
    owners: [],
    sub_activities: [],
    process: [],
    ...over,
  }) as SubModuleView;

const ticket = (over: Partial<ThreadView>): ThreadView =>
  ({ type: 'question', stage_category: 'open', ...over }) as ThreadView;

describe('processSummary', () => {
  it('counts sub-modules per stage, late ones, and finished', () => {
    const config = {
      process_stages: [
        { id: 'a', name: 'A', order_index: 0, archived: false },
        { id: 'b', name: 'B', order_index: 1, archived: false },
        { id: 'old', name: 'Old', order_index: 2, archived: true },
      ],
    } as Snapshot['config'];
    const summary = processSummary({
      config,
      sub_modules: [
        subModule({ process: [step('a', 'not_started'), step('b', 'not_started')] }),
        subModule({ process: [step('a', 'done'), step('b', 'in_progress', 2)] }),
        subModule({ process: [step('a', 'done'), step('b', 'done')] }),
      ],
    });
    expect(summary).toEqual({
      stages: [
        { id: 'a', name: 'A', count: 1, late: 0 },
        { id: 'b', name: 'B', count: 1, late: 1 },
      ],
      finished: 1,
    });
    expect(processSummary({ config: {} as Snapshot['config'], sub_modules: [] })).toBeNull();
  });
});

describe('delayByCause', () => {
  it('adds up days per cause, largest first, ignoring other types', () => {
    expect(
      delayByCause([
        ticket({ type: 'delay', cause: 'Lab down', delay_days: 2 }),
        ticket({ type: 'delay', cause: 'Lab down', delay_days: 3 }),
        ticket({ type: 'delay', delay_days: 1 }),
        ticket({ type: 'issue', cause: 'Lab down', delay_days: 9 }),
      ]),
    ).toEqual([
      { cause: 'Lab down', days: 5, tickets: 2 },
      { cause: 'No cause given', days: 1, tickets: 1 },
    ]);
  });
});

describe('openTicketsByStage', () => {
  const stages: TicketStageView[] = [
    { id: 'open', label: 'Open', category: 'open', order_index: 0, archived: false, tickets: 0 },
    { id: 'doing', label: 'Doing', category: 'active', order_index: 1, archived: false, tickets: 0 },
    { id: 'done', label: 'Done', category: 'closed', order_index: 2, archived: false, tickets: 0 },
    { id: 'parked', label: 'Parked', category: 'active', order_index: 3, archived: true, tickets: 0 },
  ];
  it('counts open tickets per non-closed stage, stageless ones in the first open stage', () => {
    expect(
      openTicketsByStage(
        [
          ticket({ stage_id: undefined, due_date: '2027-01-01' }),
          ticket({ stage_id: 'doing', stage_category: 'active' }),
          ticket({ stage_id: 'done', stage_category: 'closed' }),
        ],
        stages,
        '2027-01-13',
      ),
    ).toEqual([
      { id: 'open', label: 'Open', count: 1, overdue: 1 },
      { id: 'doing', label: 'Doing', count: 1, overdue: 0 },
    ]);
  });
});

describe('overdueAssignments', () => {
  it('lists unfinished assignments past due once each, latest first', () => {
    const person = (owner_id: string, due_date: string | null, status = 'assigned'): OwnerView => ({
      owner_id,
      user_id: owner_id,
      display_name: owner_id.toUpperCase(),
      email: '',
      due_date,
      status: status as OwnerView['status'],
      cascade_down: false,
    });
    const shared = { label: 'Developer', people: [person('m', '2027-01-12')] };
    const rows = overdueAssignments(
      {
        sub_modules: [
          subModule({
            id: 's1',
            name: 'One',
            owners: [shared, { label: 'QA', people: [person('a', '2027-01-03'), person('b', '2027-01-20')] }],
            sub_activities: [
              {
                id: 'x',
                name: 'Leg',
                owners: [{ label: 'QA', people: [person('c', '2027-01-01', 'done')] }],
              },
            ] as SubModuleView['sub_activities'],
          }),
          subModule({ id: 's2', name: 'Two', owners: [shared] }),
        ],
      } as Pick<Snapshot, 'sub_modules'>,
      '2027-01-13',
    );
    expect(rows.map((row) => [row.ownerId, row.daysLate, row.label])).toEqual([
      ['a', 10, 'SBC · One'],
      ['m', 1, 'SBC · One'],
    ]);
  });
});
