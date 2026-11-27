<script setup lang="ts">import { tr, enumLabel } from '../i18n';

import 'element-plus/es/components/tabs/style/css';
import { ElTabs, ElTabPane, ElTableColumn, ElTag } from 'element-plus';
import MaintenanceStatus from './common/MaintenanceStatus.vue';
import EquipmentOverview from './common/EquipmentOverview.vue';
import EquipmentEvents from './common/EquipmentEvents.vue';
import EquipmentBasicInfo from './equipment/EquipmentBasicInfo.vue';
import EquipmentRepairRecords from './equipment/EquipmentRepairRecords.vue';
import { archiveState, statusType, type ArchiveState, type ArchiveTab } from '../equipmentOverview';
import { useAuthStore } from '../stores/auth';
import AppBusinessTable from './common/AppBusinessTable.vue';
import AppIcon from './common/AppIcon.vue';
import { formatNumber } from '../utils/number';
import AppBackButton from './common/AppBackButton.vue';
import { computed, nextTick, ref, watch, onBeforeUnmount } from 'vue';
import { equipmentHistory, type EquipmentHistory } from '../api';
const props = defineProps<{ id: string }>();
const emit = defineEmits<{ close: [] }>();
const record = ref<EquipmentHistory | null>(null),
  error = ref('');
const body = ref<HTMLElement>();
const auth = useAuthStore();
const view = ref<ArchiveState>(archiveState());
const tab = computed({
  get: () => view.value.tab,
  set: (value: ArchiveTab) => {
    view.value.tab = value;
  },
});
const tabs: ArchiveTab[] = ['概览', '基本信息', '维修', '保养', '巡检', '备件', '动态'];
const storageKey = computed(
  () => `eam-equipment-archive:${auth.user?.tenantId}:${auth.user?.id}:${props.id}`,
);
let revision = 0;
let pendingScrollRestore = true;
onBeforeUnmount(() => revision++);
watch(
  view,
  (value) => {
    try {
      sessionStorage.setItem(storageKey.value, JSON.stringify(value));
    } catch {
      /* Unavailable storage only disables restoration. */
    }
  },
  { deep: true },
);
async function restoreScroll() {
  if (!record.value || !pendingScrollRestore) return;
  await nextTick();
  if (!pendingScrollRestore || !body.value) return;
  body.value.scrollTop = view.value.scroll[tab.value] || 0;
  pendingScrollRestore = false;
}
watch(tab, () => {
  pendingScrollRestore = true;
  if (tab.value !== '概览' && tab.value !== '动态' && tab.value !== '维修') void restoreScroll();
});
function rememberScroll(event: Event) {
  if (record.value && !pendingScrollRestore)
    view.value.scroll[tab.value] = (event.target as HTMLElement).scrollTop;
}
async function navigate(value: ArchiveTab, section?: string) {
  tab.value = value;
  await nextTick();
  const target = section && body.value?.querySelector(`[data-equipment-section="${section}"]`);
  if (target && body.value) {
    // Explicit navigation takes precedence over restoring this tab's last scroll position.
    pendingScrollRestore = false;
    body.value.scrollTo({
      top:
        body.value.scrollTop +
        target.getBoundingClientRect().top -
        body.value.getBoundingClientRect().top -
        16,
      behavior: 'smooth',
    });
  }
}

watch(
  () => props.id,
  async (id) => {
    const seq = ++revision;
    pendingScrollRestore = true;
    record.value = null;
    error.value = '';
    try {
      view.value = archiveState(JSON.parse(sessionStorage.getItem(storageKey.value) || '{}'));
    } catch {
      view.value = archiveState();
    }
    try {
      const result = await equipmentHistory(id);
      if (seq !== revision) return;
      record.value = result;
      await nextTick();
      if (tab.value !== '概览' && tab.value !== '动态' && tab.value !== '维修') await restoreScroll();
    } catch (e) {
      if (seq === revision) error.value = e instanceof Error ? e.message : tr('ui.equipment.text0160');
    }
  },
  { immediate: true },
);
function records() {
  if (!record.value) return [];
  return tab.value === '保养' ? record.value.maintenance : record.value.inspections;
}
function time(value: string) {
  return value ? value.replace('T', ' ').slice(0, 19) : '';
}
</script>
<template>
  <section class="content equipment-history">
    <header class="equipment-history-heading">
      <AppBackButton :label="tr('ui.equipment.text0075')" @click="emit('close')" />
      <template v-if="record"
        ><h1 :title="record.data.name">{{ record.data.name }}</h1>
        <span class="equipment-history-code">{{ record.data.code }}</span>
        <div class="equipment-history-statuses">
          <ElTag
            v-if="record.data.state"
            :type="statusType(record.data.state)"
            :title="`设备状态：${record.data.state}`"
            :class="['equipment-state', statusType(record.data.state)]"
            >{{ enumLabel('status',record.data.state) }}</ElTag
          ><ElTag
            v-if="record.data.useState"
            :type="statusType(record.data.useState)"
            :title="`使用状态：${record.data.useState}`"
            effect="light"
            >{{ record.data.useState }}</ElTag
          >
        </div></template
      >
      <strong v-else>{{ tr('ui.equipment.text0161') }}</strong>
    </header>
    <ElTabs class="history-tabs" v-model="tab"
      ><ElTabPane v-for="item in tabs" :key="item" :label="enumLabel('tab', item)" :name="item"
    /></ElTabs>
    <div ref="body" class="history-body" @scroll="rememberScroll">
      <p v-if="error" class="history-error">{{ error }}</p>
      <p v-else-if="!record">{{ tr('ui.equipment.text0162') }}</p>
      <template v-else>
        <EquipmentOverview
          v-if="tab === '概览'"
          :equipment="record.data"
          v-model:state="view.attention"
          @navigate="navigate"
          @ready="restoreScroll"
        />
        <EquipmentEvents
          v-else-if="tab === '动态'"
          :equipment-id="id"
          v-model:state="view.events"
          @ready="restoreScroll"
          full
        />
        <EquipmentBasicInfo v-else-if="tab === '基本信息'" :equipment="record.data" />
        <EquipmentRepairRecords
          v-else-if="tab === '维修'"
          :equipment-id="id"
          v-model:state="view.repair"
          @ready="restoreScroll"
        />
        <div v-else-if="tab === '备件'" class="history-table">
          <h3>{{ tr('ui.equipment.text0166') }}</h3>
          <AppBusinessTable
            :rows="record.installedSpares"
            :pagination="false"
            :fill="false"
            :framed="false"
            class="business-table"
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0167') }}</div></template
              ><template #default="{ row: item, $index: tableRowIndex }">{{
                item.code
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="210"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0168') }}</div></template
              ><template #default="{ row: item, $index: tableRowIndex }">{{
                item.name
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0091') }}</div></template
              ><template #default="{ row: item, $index: tableRowIndex }">{{
                item.model
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0144') }}</div></template
              ><template #default="{ row: item, $index: tableRowIndex }">{{
                formatNumber(item.quantity)
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0169') }}</div></template
              ><template #default="{ row: item, $index: tableRowIndex }">{{
                item.installedAt
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0170') }}</div></template
              ><template #default="{ row: item, $index: tableRowIndex }">{{
                enumLabel('status',item.status)
              }}</template></ElTableColumn
            ><template #empty
              ><div v-if="!record?.installedSpares?.length">{{ tr('ui.equipment.text0171') }}</div></template
            ></AppBusinessTable
          >
          <h3 class="spare-history-heading">{{ tr('ui.equipment.text0172') }}</h3>
          <AppBusinessTable
            :rows="record.spareChanges"
            :pagination="false"
            :fill="false"
            :framed="false"
            class="business-table"
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0173') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.number || ''
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0174') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                time(item.time)
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="210"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0175') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.description || ''
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0176') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.person || ''
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0170') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.status || ''
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0177') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.result || ''
              }}</template></ElTableColumn
            ><template #empty
              ><div v-if="!record.spareChanges.length">{{ tr('ui.equipment.text0178') }}</div></template
            ></AppBusinessTable
          >
        </div>
        <div v-else-if="!['概览', '动态'].includes(tab)" class="history-table">
          <AppBusinessTable
            :rows="records()"
            :pagination="false"
            :fill="false"
            :framed="false"
            class="business-table"
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0179') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.number || ''
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0174') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                time(item.time)
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="210"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0180') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.description || ''
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0176') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.person || ''
              }}</template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0170') }}</div></template
              ><template #default="{ row: item }"
                ><MaintenanceStatus :status="item.status || ''" /></template></ElTableColumn
            ><ElTableColumn :min-width="150"
              ><template #header><div class="table-header-label">{{ tr('ui.equipment.text0181') }}</div></template
              ><template #default="{ row: item, $index: index }">{{
                item.result || ''
              }}</template></ElTableColumn
            ><template #empty
              ><div v-if="!records().length">{{ tr('ui.equipment.text0182') }}{{ tab }}{{ tr('ui.equipment.text0183') }}</div></template
            ></AppBusinessTable
          >
        </div>
      </template>
    </div>
  </section>
</template>
<style scoped>
.history-tabs {
  background: var(--surface);
  flex: none;
  padding: 0 24px;
}
.history-tabs :deep(.el-tabs__header) {
  margin: 0;
}
.history-tabs :deep(.el-tabs__item) {
  height: 40px;
  font-size: 13px;
}

.equipment-history {
  position: absolute;
  inset: var(--page-inset);
  z-index: 30;
  background: var(--canvas);
  display: flex;
  flex-direction: column;
  font-size: 13px;
  color: var(--text);
}
.equipment-history > .equipment-history-heading {
  min-height: 50px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 12px;
  //padding: 0 16px;
  border-bottom: 1px solid #e5e9ef;
}
.equipment-history-heading {
  background: var(--surface);
}
.equipment-history-heading h1 {
  font-size: 18px;
  font-weight: 650;
  margin: 0;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.equipment-history-code {
  font-size: 13px;
  white-space: nowrap;
  color: var(--text);
}
.equipment-history-statuses {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
  flex: none;
}
.equipment-state.success {
  color: var(--equipment-state-success-color);
  background: var(--equipment-state-success-background);
  border-color: var(--equipment-state-success-border);
}
.equipment-state.warning {
  color: var(--equipment-state-warning-color);
  background: var(--equipment-state-warning-background);
  border-color: var(--equipment-state-warning-border);
}
.equipment-state.danger {
  color: var(--equipment-state-danger-color);
  background: var(--equipment-state-danger-background);
  border-color: var(--equipment-state-danger-border);
}
.history-body {
  overflow: auto;
  padding: 8px 0px;
  flex: 1;
  min-height: 0;
  min-width: 0;
}
.history-table table {
  width: 100%;
  border-collapse: collapse;
}
.history-error {
  color: #dc3545;
}
.history-table h3 {
  font-size: 13px;
  margin: 0 0 12px;
}
.history-table .spare-history-heading {
  margin-top: 28px;
}
</style>
