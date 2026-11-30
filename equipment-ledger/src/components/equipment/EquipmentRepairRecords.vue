<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue';
import { RouterLink } from 'vue-router';
import { ElButton, ElSkeleton, ElTableColumn, ElTooltip } from 'element-plus';
import type { EChartsCoreOption } from 'echarts/core';
import {
  equipmentRepairHistory,
  type EquipmentRepairBucket,
  type EquipmentRepairHistory,
} from '../../api';
import { periodError, type AnalyticsPeriod } from '../../analytics';
import type { RepairArchiveState } from '../../equipmentOverview';
import { currentLocale, tr } from '../../i18n';
import { formatDateTime } from '../../utils/dateTime';
import { analyticsColors, categoryColor } from '../common/analyticsPalette';
import AnalyticsChart from '../common/AnalyticsChart.vue';
import AnalyticsPeriodSelect from '../common/AnalyticsPeriodSelect.vue';
import AppBusinessTable from '../common/AppBusinessTable.vue';
import MaintenanceStatus from '../common/MaintenanceStatus.vue';

const props = defineProps<{ equipmentId: string }>();
const state = defineModel<RepairArchiveState>('state', { required: true });
const emit = defineEmits<{ ready: [] }>();
const result = ref<EquipmentRepairHistory>();
const loading = ref(false);
const error = ref('');
const chartLimit = 8;
const neutralCategoryColor = '#42526b';
let revision = 0;
let loadedEquipmentId = '';
onBeforeUnmount(() => revision++);

const period = computed<AnalyticsPeriod>({
  get: () => {
    if (state.value.range === 'CUSTOM') {
      return { preset: 'custom', from: state.value.start, to: state.value.end };
    }
    if (state.value.range === 'RECENT' && result.value?.period.range === 'RECENT') {
      return {
        preset: 'RECENT',
        from: result.value.period.start ?? undefined,
        to: result.value.period.end ?? undefined,
      };
    }
    return { preset: state.value.range };
  },
  set: ({ from, to }) => {
    state.value = {
      ...state.value,
      range: from || to ? 'CUSTOM' : 'ALL',
      start: from ?? '',
      end: to ?? '',
      page: 1,
    };
  },
});
const page = computed({
  get: () => state.value.page,
  set: (value) => {
    state.value = { ...state.value, page: value };
  },
});
const size = computed({
  get: () => state.value.size,
  set: (value) => {
    state.value = { ...state.value, size: value, page: 1 };
  },
});
async function load() {
  const request = ++revision;
  error.value = '';
  const scope = result.value?.period;
  if (
    props.equipmentId !== loadedEquipmentId ||
    scope?.range !== state.value.range ||
    (state.value.range === 'CUSTOM' &&
      (scope.start !== state.value.start || scope.end !== state.value.end))
  ) {
    result.value = undefined;
  }
  loading.value = !periodError(period.value);
  if (!loading.value) return;
  try {
    const response = await equipmentRepairHistory(props.equipmentId, state.value);
    if (request !== revision) return;
    const lastPage = Math.max(1, Math.ceil(response.page.total / state.value.size));
    if (state.value.page > lastPage) {
      page.value = lastPage;
      return;
    }
    result.value = response;
    loadedEquipmentId = props.equipmentId;
  } catch (e) {
    if (request === revision) {
      result.value = undefined;
      error.value = e instanceof Error ? e.message : tr('ui.equipment.text0160');
    }
  } finally {
    if (request === revision) {
      loading.value = false;
      await nextTick();
      if (request === revision) emit('ready');
    }
  }
}
watch([() => props.equipmentId, () => state.value], load, { immediate: true });

function distribution(rows: EquipmentRepairBucket[]) {
  const total = rows.reduce((sum, row) => sum + row.count, 0);
  const classified = rows.filter((bucket) => bucket.label && !bucket.key.startsWith('__'));
  const special = rows.filter((bucket) => !bucket.label || bucket.key.startsWith('__'));
  const visibleCategories = classified.slice(0, chartLimit);
  const head = [...visibleCategories, ...special].map((bucket) => ({
    key: bucket.key,
    name:
      bucket.key === '__empty__'
        ? tr('ui.equipment.text1382')
        : bucket.key === '__unclassified__' || !bucket.label
          ? tr('equipment.repair.unclassified')
          : bucket.label,
    count: bucket.count,
  }));
  if (classified.length > chartLimit) {
    head.push({
      key: '__other__',
      name: tr('ui.equipment.text1815'),
      count: classified.slice(chartLimit).reduce((sum, item) => sum + item.count, 0),
    });
  }
  const availableColors = new Set(analyticsColors);
  const colors = new Map<string, string>();
  // 按分类 ID 分配冲突色，数量排名改变时同组分类仍保持原配色。
  for (const key of visibleCategories.map((bucket) => bucket.key).sort()) {
    const preferred = categoryColor(key);
    const color = availableColors.has(preferred)
      ? preferred
      : (availableColors.values().next().value ?? preferred);
    colors.set(key, color);
    availableColors.delete(color);
  }
  return {
    total,
    rows: head.map((row) => ({
      ...row,
      share: total > 0 ? row.count / total : 0,
      color: colors.get(row.key) ?? neutralCategoryColor,
    })),
  };
}
const percentFormat = computed(
  () => new Intl.NumberFormat(currentLocale.value, { style: 'percent', maximumFractionDigits: 1 }),
);
const faultTypes = computed(() => distribution(result.value?.faultTypes || []));
const faultTypePie = computed<EChartsCoreOption>(() => ({
  animation: false,
  series: [
    {
      type: 'pie',
      radius: '88%',
      cursor: 'default',
      label: { show: false },
      emphasis: { disabled: true },
      itemStyle: { borderColor: '#fff', borderWidth: 1 },
      data: faultTypes.value.rows.map((row) => ({
        name: row.name,
        value: row.count,
        itemStyle: { color: row.color },
      })),
    },
  ],
}));
const faultCauses = computed(() => distribution(result.value?.faultCauses || []));
const faultCauseRing = computed<EChartsCoreOption>(() => ({
  animation: false,
  series: [{
    type: 'pie',
    radius: ['60%', '88%'],
    padAngle: 3,
    cursor: 'default',
    label: { show: false },
    emphasis: { disabled: true },
    itemStyle: { borderRadius: 8 },
    data: faultCauses.value.rows.map(row => ({
      name: row.name, value: row.count, itemStyle: { color: row.color },
    })),
  }],
}));
const charts = computed(() => [
  {
    key: 'types',
    title: tr('analytics.metric.fault_types.name'),
    description: tr('equipment.repair.typeScope'),
    ...faultTypes.value,
  },
  {
    key: 'causes',
    title: tr('analytics.metric.fault_causes.name'),
    description: tr('equipment.repair.causeScope'),
    ...faultCauses.value,
  },
]);
const reliabilityMetrics = computed(() => {
  const data = result.value?.reliability;
  return [
    { key: 'mttr', value: data?.mttrHours, count: data?.mttrSamples ?? 0,
      label: tr('equipment.repair.mttrLabel'), helpKey: 'equipment.repair.mttrHelp', samplesKey: 'equipment.repair.repairSamples' },
    { key: 'mtbf', value: data?.mtbfHours, count: data?.mtbfSamples ?? 0,
      label: tr('equipment.repair.mtbfLabel'), helpKey: 'equipment.repair.mtbfHelp', samplesKey: 'equipment.repair.intervalSamples' },
  ].map(metric => ({ ...metric,
    help: tr(metric.helpKey, { count: metric.count }),
    samples: metric.count ? tr(metric.samplesKey, { count: metric.count }) : tr('equipment.repair.noSamples'),
  }));
});

</script>

<template>
  <section class="equipment-repair-records" :aria-busy="loading">
    <div class="repair-history-toolbar">
      <AnalyticsPeriodSelect v-model="period" range-only clearable />
      <div class="repair-reliability" :aria-label="tr('equipment.repair.reliability')">
        <div v-for="metric in reliabilityMetrics" :key="metric.key" class="reliability-metric" :data-metric="metric.key">
          <ElTooltip :content="metric.help" placement="top" :show-after="200" :hide-after="0">
            <span class="reliability-heading" tabindex="0" :aria-label="metric.help">
              <span class="reliability-code">{{ metric.key.toUpperCase() }}</span>
              <span>{{ metric.label }}</span>
<!--              <span v-if="metric.key === 'mtbf'" class="reliability-estimate">{{ tr('equipment.repair.estimated') }}</span>-->
            </span>
          </ElTooltip>
          <div class="reliability-reading">
            <strong :class="{ 'is-unavailable': !loading && metric.value == null }">{{ loading ? '…' : (metric.value ?? '—') }}</strong>
            <span v-if="!loading && metric.value != null" class="reliability-unit">{{ tr('equipment.repair.hours') }}</span>
<!--            <span v-if="!loading" class="reliability-samples">{{ metric.samples }}</span>-->
          </div>
        </div>
      </div>
    </div>

    <ElSkeleton v-if="loading && !result" :rows="6" animated />
    <div v-else-if="error" class="repair-history-message" role="alert">
      {{ error }}
      <ElButton link type="primary" @click="load">{{ tr('ui.equipment.text0299') }}</ElButton>
    </div>
    <template v-else-if="result">
      <div class="fault-distributions">
        <section
          v-for="chart in charts"
          :key="chart.key"
          :data-distribution="chart.key"
          class="repair-history-panel"
        >
          <h2>{{ chart.title }}</h2>
          <p class="repair-history-context fault-context">
            <span>{{ chart.description }}</span>
            <strong v-if="chart.total" class="fault-total">
              {{ tr('equipment.repair.orderCount', { count: chart.total }) }}
            </strong>
          </p>
          <div v-if="chart.total" class="fault-pie-layout">
            <AnalyticsChart
              :option="chart.key === 'types' ? faultTypePie : faultCauseRing"
              :height="148"
              aria-hidden="true"
            />
            <ul class="fault-rows" :aria-label="chart.title">
              <li v-for="row in chart.rows" :key="row.key" class="fault-row">
                <div class="fault-label">
                  <span
                    class="fault-swatch"
                    :style="{ backgroundColor: row.color }"
                    aria-hidden="true"
                  />
                  <span class="fault-name">{{ row.name }}</span>
                  <strong class="fault-count">
                    {{ tr('equipment.repair.orderCount', { count: row.count }) }}
                  </strong>
                  <span class="fault-share">{{ percentFormat.format(row.share) }}</span>
                </div>

              </li>
            </ul>
          </div>
          <p v-else class="repair-history-message">{{ tr('ui.equipment.text1310') }}</p>
        </section>
      </div>
      <section class="repair-history-panel">
        <h2>{{ tr('ui.equipment.text0006') }}</h2>
        <AppBusinessTable
          :rows="result.data"
          :loading="loading"
          :total="result.page.total"
          v-model:page="page"
          v-model:page-size="size"
          :fill="false"
          :framed="false"
        >
          <ElTableColumn :label="tr('ui.equipment.text0173')" :min-width="150" fixed="left">
            <template #default="{ row }">
              <RouterLink
                class="repair-order-link"
                :to="{
                  name: 'repair-detail',
                  params: { id: row.id },
                  query: { equipmentArchive: equipmentId },
                }"
              >
                {{ row.number }}
              </RouterLink>
            </template>
          </ElTableColumn>
          <ElTableColumn :label="tr('ui.equipment.text1045')" prop="reporter" :min-width="106" show-overflow-tooltip />
          <ElTableColumn :label="tr('ui.equipment.text1047')" :min-width="170">
            <template #default="{ row }">{{ formatDateTime(row.time) }}</template>
          </ElTableColumn>
          <ElTableColumn
            :label="tr('ui.equipment.text0180')"
            prop="description"
            :min-width="220"
            show-overflow-tooltip
          />
          <ElTableColumn :label="tr('ui.equipment.text1046')" prop="person" :min-width="106" show-overflow-tooltip />
          <ElTableColumn :label="tr('equipment.repair.resolvedAt')" :min-width="170">
            <template #default="{ row }">{{ formatDateTime(row.resolvedAt, '—') }}</template>
          </ElTableColumn>
          <ElTableColumn :label="tr('ui.equipment.text0170')" :min-width="102">
            <template #default="{ row }"><MaintenanceStatus :status="row.status" /></template>
          </ElTableColumn>
          <ElTableColumn
            :label="tr('ui.equipment.text0181')"
            prop="result"
            :min-width="160"
            show-overflow-tooltip
          />
          <template #empty>{{ tr('ui.equipment.text1118') }}</template>
        </AppBusinessTable>
      </section>
    </template>
  </section>
</template>

<style scoped>
.equipment-repair-records {
  display: grid;
  min-width: 0;
  gap: 12px;
  container-type: inline-size;
}
.repair-history-toolbar,
.repair-history-panel {
  min-width: 0;
  padding: 12px 16px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 6px;
}
.repair-history-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}
.repair-reliability {
  display: flex;
  flex-wrap: wrap;
  gap: 12px 0;
  font-variant-numeric: tabular-nums;
}
.reliability-metric {
  min-width: 0;
  padding-inline: 24px;
  border-inline-start: 1px solid var(--line);
}
.reliability-heading {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--text-secondary);
  font-size: 12px;
  line-height: 20px;
  cursor: help;
  border-radius: 2px;
}
.reliability-heading:focus-visible {
  outline: 2px solid var(--brand);
  outline-offset: 3px;
}
.reliability-code {
  color: var(--text);
  font-weight: 600;
  text-decoration: underline dotted var(--line);
  text-underline-offset: 3px;
}
.reliability-estimate {
  padding: 0 5px;
  border: 1px solid var(--line);
  border-radius: 3px;
  background: var(--canvas);
  font-size: 11px;
  line-height: 16px;
}
.reliability-reading {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 6px;
  margin-top: 2px;
}
.reliability-reading strong {
  color: var(--text);
  font-size: 24px;
  font-weight: 600;
  line-height: 30px;
  letter-spacing: -0.4px;
}
.reliability-reading strong.is-unavailable {
  color: var(--text-secondary);
}
.reliability-unit,
.reliability-samples {
  color: var(--text-secondary);
  font-size: 12px;
}
.reliability-samples {
  margin-inline-start: 6px;
}
@container (max-width: 760px) {
  .repair-reliability {
    flex: 1 1 100%;
    padding-top: 12px;
    border-top: 1px solid var(--line);
  }
  .reliability-metric {
    flex: 1 1 0;
    padding-inline: 16px;
  }
  .reliability-metric:first-child {
    border-inline-start: 0;
    padding-inline-start: 0;
  }
}
.repair-history-panel h2 {
  margin: 0 0 8px;
  font-size: 14px;
  font-weight: 600;
}
.repair-history-context {
  margin: 0;
  color: var(--text-secondary);
}
.repair-history-message {
  margin: 0;
  padding: 16px;
  color: var(--text-secondary);
}
.fault-distributions {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.fault-context {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 4px 8px;
}
.fault-total {
  padding-inline-start: 8px;
  border-inline-start: 1px solid var(--line);
  color: var(--text);
  font-weight: 600;
}
.fault-rows {
  display: grid;
  gap: 10px;
  max-width: 24rem;
  margin: 12px 0 0;
  padding: 0;
  list-style: none;
}
.fault-pie-layout {
  display: grid;
  grid-template-columns: 148px minmax(0, 1fr);
  align-items: center;
  gap: 4px 16px;
  max-width: 36rem;
  margin-top: 8px;
}
.fault-pie-layout .fault-rows {
  margin: 0;
}
.fault-swatch {
  align-self: center;
  flex: none;
  width: 8px;
  height: 8px;
  border-radius: 2px;
}
.fault-row {
  display: grid;
  gap: 4px;
  min-width: 0;
}
.fault-label {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 2px 10px;
  min-width: 0;
}
.fault-name {
  overflow-wrap: anywhere;
}
.fault-count,
.fault-share,
.fault-total {
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.fault-count {
  font-weight: 600;
}
.fault-share {
  color: var(--text-secondary);
}
.fault-distributions .repair-history-message {
  padding: 14px 0;
}
.repair-order-link {
  color: var(--brand);
  font-weight: 500;
}
.repair-order-link:hover {
  text-decoration: underline;
}
@container (max-width: 960px) {
  .fault-distributions {
    grid-template-columns: minmax(0, 1fr);
  }
}
@container (max-width: 440px) {
  .fault-pie-layout {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
