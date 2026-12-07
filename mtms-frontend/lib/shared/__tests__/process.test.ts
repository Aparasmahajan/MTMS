import { describe, expect, it } from 'vitest';
import { processDueLine } from '../process';
import type { ProcessStepView } from '../views';

function step(over: Partial<ProcessStepView>): ProcessStepView {
  return { stage_id: 's', name: 'CIQ generation done', status: 'not_started', days_late: 0, can_mark: true, ...over };
}

describe('processDueLine', () => {
  const now = '2027-01-13';

  it('says nothing when nothing is planned', () => {
    expect(processDueLine(step({}), now)).toBeNull();
  });

  it('counts down to the planned date', () => {
    expect(processDueLine(step({ planned_date: '2027-01-15' }), now)).toBe('due in 2 days (2027-01-15)');
    expect(processDueLine(step({ planned_date: '2027-01-14' }), now)).toBe('due in 1 day (2027-01-14)');
    expect(processDueLine(step({ planned_date: now }), now)).toBe('due today');
  });

  it('reports lateness from the server', () => {
    expect(processDueLine(step({ planned_date: '2027-01-10', days_late: 3, status: 'in_progress' }), now)).toBe(
      '3 days late (planned 2027-01-10)',
    );
  });

  it('describes a finished stage against its plan', () => {
    expect(
      processDueLine(step({ status: 'done', planned_date: '2027-01-10', done_date: '2027-01-11', days_late: 1 }), now),
    ).toBe('done 2027-01-11 · 1 day late');
    expect(
      processDueLine(step({ status: 'done', planned_date: '2027-01-10', done_date: '2027-01-09' }), now),
    ).toBe('done 2027-01-09 · on time');
    expect(processDueLine(step({ status: 'done', done_date: '2027-01-09' }), now)).toBe('done 2027-01-09');
    expect(processDueLine(step({ status: 'skipped', planned_date: '2027-01-01', days_late: 0 }), now)).toBe(
      'not applicable',
    );
  });
});
