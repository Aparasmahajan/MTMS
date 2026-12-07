import type { Snapshot, SubModuleView } from '@/lib/shared/views';

/** One sub-module someone may log work on, with what can be picked inside it. */
export interface LoggableSubModule {
  id: string;
  label: string;
  moduleName: string;
  name: string;
  subActivities: { id: string; name: string }[];
  steps: { id: string; name: string }[];
}

export function optionOf(subModule: SubModuleView): LoggableSubModule {
  const steps = [
    ...subModule.step_lists.flatMap((list) => list.entries),
    ...subModule.sub_activities.flatMap((sub) => sub.step_lists.flatMap((list) => list.entries)),
  ];
  const seen = new Set<string>();
  return {
    id: subModule.id,
    label: `${subModule.module_name} · ${subModule.name}`,
    moduleName: subModule.module_name,
    name: subModule.name,
    subActivities: subModule.sub_activities.map((sub) => ({ id: sub.id, name: sub.name })),
    steps: steps
      .filter((entry) => (seen.has(entry.id) ? false : (seen.add(entry.id), true)))
      .map((entry) => ({ id: entry.id, name: entry.name })),
  };
}

/**
 * The sub-modules the reader may log work on — the same rule the server applies.
 *
 * Assigned on the sub-module, on one of its sub-activities, or on its module; or able to assign
 * people, in which case every sub-module.
 */
export function loggableSubModules(snapshot: Snapshot, canManage: boolean): LoggableSubModule[] {
  if (canManage) return snapshot.sub_modules.map(optionOf);

  const ids = new Set<string>();
  const modules = new Set<string>();
  for (const item of snapshot.my_work ?? []) {
    if (item.scope_type === 'module') modules.add(item.module_name);
    else if (item.sub_module_id) ids.add(item.sub_module_id);
    else ids.add(item.scope_id);
  }
  return snapshot.sub_modules
    .filter((subModule) => ids.has(subModule.id) || modules.has(subModule.module_name))
    .map(optionOf);
}
