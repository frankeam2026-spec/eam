<script setup lang="ts">
import DepartmentText from './DepartmentText.vue';
import { tr } from '../../i18n';

import { ElButton } from 'element-plus';
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import AppDialog from './AppDialog.vue';
import AppBusinessTable from './AppBusinessTable.vue';
import ListSearchInput from './ListSearchInput.vue';
import type { EquipmentRecord } from '../../api';
import { flatEquipmentRows, listEquipmentChoices } from '../../selectors';
import type { BusinessColumn } from './BusinessTable.types';
const props = withDefaults(
  defineProps<{
    modelValue: boolean;
    multiple?: boolean;
    showCategory?: boolean;
    excludedIds?: string[];
    loadRows?: (
      q: string,
      page: number,
      size: number,
    ) => Promise<{ data: EquipmentRecord[]; page: { total: number } }>;
  }>(),
  { multiple: false, excludedIds: () => [] },
);
const selected = ref<EquipmentRecord[]>([]);
const emit = defineEmits<{
  'update:modelValue': [boolean];
  select: [EquipmentRecord];
  selectMultiple: [EquipmentRecord[]];
}>();
const rows = ref<EquipmentRecord[]>([]),
  page = ref(1),
  size = ref(20),
  total = ref(0),
  q = ref(''),
  applied = ref(''),
  error = ref(''),
  loading = ref(false);
let revision = 0;
onBeforeUnmount(() => ++revision);
async function load() {
  if (!props.modelValue) return;
  const seq = ++revision;
  loading.value = true;
  try {
    const r = await (props.loadRows ?? listEquipmentChoices)(applied.value, page.value, size.value);
    if (seq === revision) {
      rows.value = props.loadRows ? flatEquipmentRows(r.data) : r.data;
      total.value = r.page.total;
      error.value = '';
    }
  } catch (e) {
    if (seq === revision) {
      rows.value = [];
      total.value = 0;
      error.value = e instanceof Error ? e.message : tr('ui.equipment.text1050');
    }
  } finally {
    if (seq === revision) loading.value = false;
  }
}
watch(
  () => props.modelValue,
  (open) => {
    ++revision;
    selected.value = [];
    error.value = '';
    loading.value = false;
    if (open) {
      q.value = applied.value = '';
      rows.value = [];
      total.value = 0;
      if (page.value === 1) void load();
      else page.value = 1;
    }
  },
  { immediate: true },
);
watch([page, size], load);
function search() {
  applied.value = q.value.trim();
  if (page.value === 1) void load();
  else page.value = 1;
}
function canSelect(row: EquipmentRecord) {
  return !props.excludedIds.includes(row.id);
}
function selectOne(row: EquipmentRecord) {
  if (props.multiple || !canSelect(row)) return;
  emit('select', row);
  emit('update:modelValue', false);
}
const columns = computed<BusinessColumn<EquipmentRecord>[]>(() => {
  const result: BusinessColumn<EquipmentRecord>[] = [
    { prop: 'code', label: tr('ui.equipment.text0078'), minWidth: 160, overflowTooltip: true },
    { prop: 'name', label: tr('ui.equipment.text0081'), minWidth: 160, overflowTooltip: true },
  ];
  if (props.showCategory) {
    result.push({ prop: 'category', label: tr('ui.equipment.text1082'), minWidth: 150 });
  }
  result.push(
    { prop: 'model', label: tr('ui.equipment.text0091'), minWidth: 160, overflowTooltip: true },
    { prop: 'department', label: tr('ui.equipment.text0098'), minWidth: 150 },
  );
  if (props.multiple) {
    result.push({ prop: 'brand', label: tr('ui.equipment.text0093'), minWidth: 120, overflowTooltip: true });
  }
  return result;
});
</script>
<template>
  <AppDialog
    :model-value="modelValue"
    :title="tr('ui.equipment.text0220')"
    :width="showCategory ? '1040px' : '920px'"
    @update:model-value="emit('update:modelValue', $event)"
    ><form @submit.prevent="search">
      <ListSearchInput v-model="q" :placeholder="tr('ui.equipment.text0389')" />
    </form>
    <p v-if="multiple">{{ tr('ui.equipment.text0295') }} {{ selected.length }} {{ tr('ui.equipment.text0394') }}</p>
    <div class="equipment-picker-body">
      <AppBusinessTable
        v-model:page="page"
        v-model:page-size="size"
        v-model:selection="selected"
        :rows="rows"
        :selectable="multiple"
        :can-select-row="canSelect"
        :columns="columns"
        :total="total"
        :loading="loading"
        :error="error"
        @retry="load"
        @row-double-click="selectOne"
        ><template #department="{ row }"><DepartmentText :value="row.departmentPath || row.department" :department-id="row.departmentOrgId" /></template><template v-if="!multiple" #actions="{ row }"
          ><ElButton
            link
            type="primary"
            :disabled="!canSelect(row as EquipmentRecord)"
            @click="selectOne(row as EquipmentRecord)"
          >
            {{ tr('ui.equipment.text0848') }}
          </ElButton></template
        ></AppBusinessTable
      >
    </div>
    <template #footer
      ><ElButton @click="emit('update:modelValue', false)">{{ tr('ui.equipment.text0157') }}</ElButton
      ><ElButton
        type="primary"
        v-if="multiple"
        :disabled="!selected.length"
        @click="
          emit('selectMultiple', selected);
          emit('update:modelValue', false);
        "
      >
        {{ tr('ui.equipment.text0402') }}
      </ElButton></template
    ></AppDialog
  >
</template>
<style scoped>
.equipment-picker-body {
  height: min(440px, calc(100dvh - 260px));
  margin-top: 12px;
}
</style>
