import type { OptionItem, PersonSummary, PolicyAudience, PolicyItem } from '@/types/domain';

type Boundary = Pick<PolicyItem, 'audience' | 'departmentId' | 'jobId'>;

export function audienceOf(policy?: Boundary | null): PolicyAudience {
  const a = policy?.audience;
  return {
    departmentIds: a ? [...a.departmentIds] : policy?.departmentId ? [policy.departmentId] : [],
    includeChildren: a?.includeChildren ?? true,
    memberIds: [...(a?.memberIds ?? [])],
    excludeIds: [...(a?.excludeIds ?? [])],
    regionIds: [...(a?.regionIds ?? [])],
    jobIds: a ? [...a.jobIds] : policy?.jobId ? [policy.jobId] : [],
    deviceIds: [...(a?.deviceIds ?? [])],
  };
}

export function initialDepartments(p: Boundary): number[] {
  const a = audienceOf(p);
  if (!a.departmentIds.length && !a.memberIds.length && a.regionIds.length && p.departmentId)
    return [p.departmentId];
  return a.departmentIds;
}

export function departmentTree(
  roots: number[],
  includeChildren: boolean,
  departments: OptionItem[],
): Set<number> {
  const result = new Set(roots);
  if (!includeChildren || !roots.length) return result;
  const children = new Map<number, number[]>();
  for (const d of departments) {
    if (!d.parentId || !d.active) continue;
    const list = children.get(d.parentId) ?? [];
    list.push(d.id);
    children.set(d.parentId, list);
  }
  for (const id of result) for (const child of children.get(id) ?? []) result.add(child);
  return result;
}

export function permittedDepartments(
  p: Boundary | null,
  departments: OptionItem[],
): Set<number> | null {
  if (!p?.departmentId) return p?.audience ? new Set() : null;
  const boundary = departmentTree([p.departmentId], true, departments);
  const permitted = departmentTree(
    initialDepartments(p),
    p.audience?.includeChildren ?? true,
    departments,
  );
  return new Set([...permitted].filter((id) => boundary.has(id)));
}

export function acceptsPerson(
  person: PersonSummary,
  p: Boundary | null,
  departments: Set<number> | null,
) {
  if (person.canDistributeTo === false || p?.audience?.excludeIds.includes(person.id)) return false;
  if (departments === null || p?.audience?.memberIds.includes(person.id)) return true;
  return person.departmentId === undefined ? !p?.audience : departments.has(person.departmentId);
}

export function withinLimits(chosen: number[], allowed: number[]) {
  if (!allowed.length) return true;
  const permitted = new Set(allowed);
  return chosen.length > 0 && chosen.every((id) => permitted.has(id));
}
