'use client';

import { TabBar } from '@/components/TabBar';

export const SUB_MODULE_TABS = [
  { key: 'deliverables', label: 'Deliverables' },
  { key: 'process', label: 'Process' },
  { key: 'checklist', label: 'Checklist' },
  { key: 'team', label: 'Team' },
  { key: 'tickets', label: 'Tickets' },
  { key: 'timeline', label: 'Timeline' },
  { key: 'links', label: 'Links' },
] as const;

export type SubModuleTab = (typeof SUB_MODULE_TABS)[number]['key'];

export function subModuleTabOf(value: string | null | undefined): SubModuleTab {
  return SUB_MODULE_TABS.some((tab) => tab.key === value) ? (value as SubModuleTab) : 'deliverables';
}

/** The sub-module screen's sections. */
export function SubModuleTabs({
  tab,
  counts,
  onChange,
}: {
  tab: SubModuleTab;
  counts: Partial<Record<SubModuleTab, string>>;
  onChange: (tab: SubModuleTab) => void;
}) {
  return <TabBar tabs={SUB_MODULE_TABS} tab={tab} counts={counts} onChange={onChange} />;
}
