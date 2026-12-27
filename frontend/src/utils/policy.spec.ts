import { describe, expect, it } from 'vitest';
import {
  audienceOf,
  permittedDepartments,
  acceptsPerson,
  withinLimits,
  initialDepartments,
} from './policy';
import type { PolicyItem, OptionItem, PersonSummary } from '@/types/domain';

const departments: OptionItem[] = [
  { id: 1, name: '公司', code: 'HQ', active: true },
  { id: 2, name: '研发', code: 'A', parentId: 1, active: true },
  { id: 3, name: '售后', code: 'B', parentId: 1, active: true },
  { id: 4, name: '工程', code: 'C', parentId: 2, active: true },
];
const template: PolicyItem = {
  id: 1,
  name: '模板',
  departmentId: 1,
  jobId: null,
  version: 1,
  active: true,
  required: true,
  partial: true,
  hours: 48,
  allowDownload: false,
  description: null,
  audience: {
    departmentIds: [2],
    includeChildren: false,
    memberIds: [9],
    excludeIds: [10],
    jobIds: [1, 2],
    deviceIds: [5],
    regionIds: [3],
  },
};
const person: PersonSummary = {
  id: 9,
  name: '负责售后',
  department: '售后',
  departmentId: 3,
  canDistributeTo: true,
  employeeNo: '009',
  roles: [],
};

describe('BT-04/05 策略条件和版本隔离', () => {
  it('未选择部门不代表全体，纯地区与点名适用不同的候选范围', () => {
    const names = { ...template, audience: { ...audienceOf(template), departmentIds: [] } };
    expect(initialDepartments(names)).toEqual([]);
    const regions = { ...names, audience: { ...audienceOf(names), memberIds: [] } };
    expect(initialDepartments(regions)).toEqual([1]);
    expect(
      initialDepartments({ ...regions, audience: { ...audienceOf(regions), regionIds: [] } }),
    ).toEqual([]);
  });
  it('按管理范围约束点名、部门和下级，时刻服从服务端权限', () => {
    const permitted = permittedDepartments(template, departments);
    expect([...permitted!]).toEqual([2]);
    expect(acceptsPerson(person, template, permitted)).toBe(true);
    expect(acceptsPerson({ ...person, id: 12 }, template, permitted)).toBe(false);
    expect(acceptsPerson({ ...person, canDistributeTo: false }, template, permitted)).toBe(false);
    expect(acceptsPerson({ ...person, id: 10, departmentId: 2 }, template, permitted)).toBe(false);
  });
  it('兼容旧策略，批次只能收紧有上限的多选项，修改副本不改变模板', () => {
    const copy = audienceOf(template);
    copy.jobIds.pop();
    expect(template.audience?.jobIds).toEqual([1, 2]);
    expect(withinLimits([], copy.jobIds)).toBe(false);
    expect(withinLimits([1], [1, 2])).toBe(true);
    expect(withinLimits([5], [1, 2])).toBe(false);
    const legacy = { ...template, audience: null, jobId: 3, departmentId: 2 };
    expect(audienceOf(legacy).jobIds).toEqual([3]);
    expect([...permittedDepartments(legacy, departments)!]).toEqual([2, 4]);
    expect(permittedDepartments({ ...legacy, departmentId: null }, departments)).toBeNull();
  });
});
