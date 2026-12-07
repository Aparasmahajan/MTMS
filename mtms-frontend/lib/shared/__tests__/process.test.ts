import { describe, expect, it } from 'vitest';
import { pipelinePosition, processDueLine } from '../process';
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

describe('pipelinePosition', () => {
  const steps = (...statuses: ProcessStepView['status'][]) =>
    statuses.map((status, index) => step({ stage_id: `s${index}`, status }));
  const at = (...statuses: ProcessStepView['status'][]) => {
    const position = pipelinePosition(steps(...statuses));
    return { index: position.index, passed: position.passed.map((s) => s.stage_id) };
  };

  it('starts at the first stage', () => {
    expect(at('not_started', 'not_started')).toEqual({ index: 0, passed: [] });
  });

  it('sits on the stage in progress, and moves past finished ones', () => {
    expect(at('done', 'in_progress', 'not_started')).toEqual({ index: 1, passed: [] });
    expect(at('done', 'skipped', 'not_started')).toEqual({ index: 2, passed: [] });
  });

  it('goes by the furthest stage reached, and names what it skipped over', () => {
    expect(at('not_started', 'not_started', 'done', 'not_started')).toEqual({ index: 3, passed: ['s0', 's1'] });
    expect(at('not_started', 'in_progress', 'not_started')).toEqual({ index: 1, passed: ['s0'] });
  });

  it('is finished once the last stage is done', () => {
    expect(at('done', 'done')).toEqual({ index: 2, passed: [] });
    expect(at('not_started', 'done')).toEqual({ index: 2, passed: ['s0'] });
    expect(pipelinePosition(steps('done')).step).toBeNull();
  });
});
