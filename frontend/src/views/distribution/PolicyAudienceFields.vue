<script setup lang="ts">
import { computed, ref } from 'vue';
import type { GlobalOptions, PolicyAudience } from '@/types/domain';
import { departmentTree } from '@/utils/policy';

const props = defineProps<{ options: GlobalOptions; management: number | null }>();
const selection = defineModel<PolicyAudience>({ required: true });
const search = ref('');
const fields = [
  { key: 'departmentIds', source: 'departments', label: '候选部门' },
  { key: 'jobIds', source: 'jobs', label: '限定岗位' },
  { key: 'regionIds', source: 'regions', label: '限定地区' },
  { key: 'deviceIds', source: 'devices', label: '限定设备' },
] as const;
const peopleFields = [
  { key: 'memberIds', label: '指定人员' },
  { key: 'excludeIds', label: '强制排除' },
] as const;
const managed = computed(() =>
  props.management ? departmentTree([props.management], true, props.options.departments) : null,
);
const spaces = computed(() =>
  fields.map((field) => {
    const allowed = props.options[field.source].filter(
      (item) =>
        item.active &&
        (field.source !== 'departments' || !managed.value || managed.value.has(item.id)),
    );
    const ids = new Set(allowed.map((d) => d.id));
    const invalid = selection.value[field.key]
      .filter((id) => !ids.has(id))
      .map((id) => ({ id, name: '#' + id + '（请移除失效或超范围选项）' }));
    return { ...field, items: [...invalid, ...allowed] };
  }),
);
const rows = computed(() => {
  const included = new Set([...selection.value.memberIds, ...selection.value.excludeIds]);
  const term = search.value.trim().toLowerCase();
  const persons = props.options.people.filter(
    (person) =>
      person.canDistributeTo !== false &&
      (!managed.value || !person.departmentId || managed.value.has(person.departmentId)),
  );
  const result = persons.map((p) => ({
    id: p.id,
    label: p.name + ' · ' + p.employeeNo + ' · ' + p.department,
  }));
  const known = new Set(result.map((p) => p.id));
  const invalid = [...included]
    .filter((id) => !known.has(id))
    .map((id) => ({ id, label: '#' + id + '（不可用，请移除）' }));
  const chosen = result.filter((p) => included.has(p.id));
  const others = result.filter(
    (p) => !included.has(p.id) && (!term || p.label.toLowerCase().includes(term)),
  );
  return { items: [...invalid, ...chosen, ...others.slice(0, 80)], more: others.length > 80 };
});
</script>
<template>
  <section class="policy-fields">
    <p class="field-hint">
      在管理部门内选择候选部门或指定人员。仅选地区时，从管理部门中匹配。岗位、地区和设备条件同时生效，点名人员也须满足。
    </p>
    <fieldset v-for="field in spaces" :key="field.key">
      <legend class="field-label">{{ field.label }}（{{ selection[field.key].length }}）</legend>
      <div class="choices">
        <label v-for="item in field.items" :key="item.id">
          <input
            v-model="selection[field.key]"
            type="checkbox"
            :value="item.id"
            :aria-label="field.label + ' ' + item.name"
          />{{ item.name }}
        </label>
        <span v-if="!field.items.length" class="field-hint">暂无可选项</span>
      </div>
      <label v-if="field.key === 'departmentIds'"
        ><input v-model="selection.includeChildren" type="checkbox" />包含下级部门</label
      >
    </fieldset>
    <input
      v-model="search"
      class="field-input"
      type="search"
      aria-label="查找策略人员"
      placeholder="按工号、姓名或部门查找，保留已选项"
    />
    <p v-if="rows.more" class="field-hint">另有更多人员，请输入工号或姓名缩小范围。</p>
    <fieldset v-for="field in peopleFields" :key="field.key">
      <legend class="field-label">{{ field.label }}（{{ selection[field.key].length }}）</legend>
      <div class="choices people">
        <label v-for="person in rows.items" :key="person.id">
          <input
            v-model="selection[field.key]"
            type="checkbox"
            :value="person.id"
            :disabled="
              selection[field.key === 'memberIds' ? 'excludeIds' : 'memberIds'].includes(person.id)
            "
            :aria-label="field.label + ' ' + person.label"
          />{{ person.label }}
        </label>
        <span v-if="!rows.items.length" class="field-hint">未找到可选人员</span>
      </div>
    </fieldset>
  </section>
</template>
<style scoped>
.policy-fields {
  display: grid;
  gap: 12px;
}
fieldset {
  min-width: 0;
  border: 0;
  padding: 0;
  margin: 0;
}
.choices {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 14px;
  max-height: 128px;
  overflow: auto;
}
.choices.people {
  display: grid;
}
label {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  min-height: 25px;
}
</style>
