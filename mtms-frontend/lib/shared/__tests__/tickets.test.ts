import { describe, expect, it } from 'vitest';
import {
  assignable,
  boardColumns,
  daysInStage,
  filterTickets,
  isOverdue,
  openTicketsOn,
  ticketLabel,
  todayIso,
} from '../tickets';
import type { Snapshot, ThreadView, TicketStageView } from '../views';

function ticket(overrides: Partial<ThreadView>): ThreadView {
  return {
    id: 't',
    topic: 'Topic',
    opened_by: 'Kiran',
    opened_at: '2027-01-10T10:00:00Z',
    mine: false,
    mentions_me: false,
    comments: [],
    number: 1,
    type: 'question',
    stage_id: 'open',
    stage_label: 'Open',
    stage_category: 'open',
    scope_type: 'sub_module',
    scope_id: 'sm1',
    scope_label: 'SBC · 5_SIP',
    module_name: 'SBC',
    sub_module_id: 'sm1',
    can_move: false,
    can_assign: false,
    can_edit: false,
    can_archive: false,
    history: [],
    ...overrides,
  };
}

const stages: TicketStageView[] = [
  { id: 'open', label: 'Open', category: 'open', order_index: 0, archived: false, tickets: 0 },
  { id: 'doing', label: 'In progress', category: 'active', order_index: 1, archived: false, tickets: 0 },
  { id: 'done', label: 'Resolved', category: 'closed', order_index: 2, archived: false, tickets: 0 },
  { id: 'old', label: 'Parked', category: 'active', order_index: 3, archived: true, tickets: 0 },
];

describe('tickets', () => {
  it('is overdue only past the due date and outside a closed stage', () => {
    expect(isOverdue(ticket({ due_date: '2027-01-12' }), '2027-01-13')).toBe(true);
    expect(isOverdue(ticket({ due_date: '2027-01-13' }), '2027-01-13')).toBe(false);
    expect(isOverdue(ticket({ due_date: '2027-01-12', stage_category: 'closed' }), '2027-01-13')).toBe(false);
    expect(isOverdue(ticket({}), '2027-01-13')).toBe(false);
  });

  it('counts whole days in the current stage', () => {
    const now = new Date('2027-01-13T11:00:00Z');
    expect(daysInStage(ticket({ in_stage_since: '2027-01-10T10:00:00Z' }), now)).toBe(3);
    expect(daysInStage(ticket({ in_stage_since: undefined }), now)).toBe(3);
  });

  it('labels an unnumbered topic without a zero', () => {
    expect(ticketLabel({ number: 12 })).toBe('#12');
    expect(ticketLabel({ number: 0 })).toBe('#—');
  });

  it('filters by module, sub-module, type, assignee, overdue, mine and text', () => {
    const all = [
      ticket({ id: 'a', type: 'delay', assignee_id: 'u1', due_date: '2027-01-01' }),
      ticket({ id: 'b', module_name: 'CFX', sub_module_id: 'sm2', mine: true }),
      ticket({ id: 'c', type: 'defect', ticket_key: 'TMS-9', assignee_id: 'u2' }),
    ];
    const ids = (filters: Parameters<typeof filterTickets>[1]) =>
      filterTickets(all, filters, '2027-01-13').map((t) => t.id);
    expect(ids({ module: 'CFX' })).toEqual(['b']);
    expect(ids({ subModule: 'sm1' })).toEqual(['a', 'c']);
    expect(ids({ type: 'delay' })).toEqual(['a']);
    expect(ids({ assignee: 'none' })).toEqual(['b']);
    expect(ids({ assignee: 'u2' })).toEqual(['c']);
    expect(ids({ overdue: true })).toEqual(['a']);
    expect(ids({ mine: true, readerId: 'u1' })).toEqual(['a', 'b']);
    expect(ids({ text: 'tms-9' })).toEqual(['c']);
  });

  it('puts stageless tickets in the first open stage and keeps archived stages only while used', () => {
    const columns = boardColumns(stages, [
      ticket({ id: 'a', stage_id: undefined }),
      ticket({ id: 'b', stage_id: 'doing' }),
    ]);
    expect(columns.map((c) => c.stage.id)).toEqual(['open', 'doing', 'done']);
    expect(columns[0]?.tickets.map((t) => t.id)).toEqual(['a']);

    const withParked = boardColumns(stages, [ticket({ id: 'c', stage_id: 'old' })]);
    expect(withParked.map((c) => c.stage.id)).toEqual(['open', 'doing', 'done', 'old']);
  });

  it('offers active members as assignees, by name', () => {
    const snapshot = {
      members: [
        { user_id: 'u2', display_name: 'Zed', email: 'zed@acme.io', status: 'active' },
        { user_id: 'u1', display_name: 'Asha', email: 'asha@acme.io', status: 'active' },
        { user_id: 'u3', display_name: 'Gone', status: 'deactivated' },
      ],
      users: [],
    } as unknown as Pick<Snapshot, 'members' | 'users'>;
    expect(assignable(snapshot)).toEqual([
      { id: 'u1', name: 'Asha', email: 'asha@acme.io' },
      { id: 'u2', name: 'Zed', email: 'zed@acme.io' },
    ]);
  });

  it('lists the open tickets on one sub-module', () => {
    const all = [
      ticket({ id: 'a' }),
      ticket({ id: 'b', stage_category: 'closed' }),
      ticket({ id: 'c', sub_module_id: 'x' }),
    ];
    expect(openTicketsOn(all, 'sm1').map((t) => t.id)).toEqual(['a']);
  });

  it('writes today as a local date', () => {
    expect(todayIso(new Date(2027, 0, 5, 23, 0))).toBe('2027-01-05');
  });
});
