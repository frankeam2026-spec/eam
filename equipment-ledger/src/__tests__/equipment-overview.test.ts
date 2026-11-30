import { flushPromises, shallowMount } from '@vue/test-utils';
import { createPinia } from 'pinia';
import { expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter } from 'vue-router';
import type { EquipmentRecord } from '../api';
import * as api from '../api';
import AnalyticsPeriodSelect from '../components/common/AnalyticsPeriodSelect.vue';
import EquipmentOverview from '../components/common/EquipmentOverview.vue';
import EquipmentRepairRecords from '../components/equipment/EquipmentRepairRecords.vue';
import { archiveState, equipmentOverviewApi, type AttentionItem } from '../equipmentOverview';

it('reuses the default overview preview and discards a pending page when collapsed', async () => {
  const task: AttentionItem = {
    id: '42',
    kind: 'inspection',
    code: 'XJ-42',
    summary: '',
    status: '待执行',
    owner: '',
    createdAt: '',
    deadline: '',
    overdue: false,
    source: '日常点检',
    url: '/inspection/task/42',
  };
  const overview = vi.spyOn(equipmentOverviewApi, 'overview').mockResolvedValue({
    tasks: [task],
    anomalies: [],
    installed: [],
    installedTotal: 0,
    counts: { repair: 0, maintenance: 0, inspection: 8, anomaly: 0 },
    access: { repair: false, maintenance: false, inspection: true, anomaly: false },
  });
  type Page = Awaited<ReturnType<typeof equipmentOverviewApi.attention>>;
  let resolvePage!: (value: Page) => void;
  const attention = vi.spyOn(equipmentOverviewApi, 'attention').mockReturnValue(
    new Promise((resolve) => {
      resolvePage = resolve;
    }),
  );
  const route = { path: '/', component: { template: '<div />' } };
  const router = createRouter({ history: createMemoryHistory(), routes: [route] });
  await router.push('/');
  const state = archiveState().attention;
  const wrapper = shallowMount(EquipmentOverview, {
    props: { equipment: { id: '9001', name: 'Test device' } as EquipmentRecord, state },
    global: { plugins: [createPinia(), router] },
  });
  try {
    await flushPromises();
    expect(overview).toHaveBeenCalledOnce();
    expect(attention).not.toHaveBeenCalled();
    expect(wrapper.getComponent({ name: 'AppBusinessTable' }).props('rows')).toEqual([task]);
    expect(wrapper.get('.current-attention .panel-count').text()).toBe('8');

    await wrapper.setProps({ state: { ...state, expanded: true, page: 2 } });
    expect(attention).toHaveBeenCalledWith('9001', { ...state, expanded: true, page: 2 });
    await wrapper.setProps({ state });
    resolvePage({ data: [], total: 3, accessible: false });
    await flushPromises();
    expect(wrapper.getComponent({ name: 'AppBusinessTable' }).props('rows')).toEqual([task]);
    expect(wrapper.get('.current-attention .panel-count').text()).toBe('8');
    expect(overview).toHaveBeenCalledOnce();
  } finally {
    wrapper.unmount();
  }
});

it('uses the shared picker to display, narrow and clear the repair date range', async () => {
  const state = { ...archiveState().repair, page: 2 };
  const query = vi.spyOn(api, 'equipmentRepairHistory').mockImplementation(async (_, input) => ({
    period: {
      range: input.range,
      start: input.range === 'RECENT' ? '2025-11-27' : input.start || null,
      end: input.range === 'RECENT' ? '2026-11-27' : input.end || null,
      timeField: 'reportedAt',
    },
    data: [],
    page: { number: input.page, size: input.size, total: 40 },
    faultTypes: [],
    faultCauses: [],
    reliability: input.range === 'CUSTOM'
      ? { mttrHours: '1.20', mttrSamples: 5, mtbfHours: '2.50', mtbfSamples: 3 }
      : { mttrHours: null, mttrSamples: 0, mtbfHours: null, mtbfSamples: 0 },
  }));
  const wrapper = shallowMount(EquipmentRepairRecords, {
    props: { equipmentId: '9001', state },
    global: { stubs: { ElTooltip: { template: '<span><slot /></span>' } } },
  });
  try {
    await flushPromises();
    const selector = wrapper.getComponent(AnalyticsPeriodSelect);
    expect(selector.props('rangeOnly')).toBe(true);
    expect(selector.props('modelValue')).toEqual({
      preset: 'RECENT', from: '2025-11-27', to: '2026-11-27',
    });
    expect(query).toHaveBeenCalledWith('9001', state);
    expect(wrapper.get('[data-metric=mttr] strong').text()).toBe('—');
    expect(wrapper.get('[data-metric=mtbf] strong').text()).toBe('—');
    expect(wrapper.get('.reliability-estimate').text()).toBe('估算');

    selector.vm.$emit('update:modelValue', { preset: 'custom', from: '2026-11-18', to: '' });
    await flushPromises();
    expect(query).toHaveBeenCalledOnce();

    selector.vm.$emit('update:modelValue', { preset: 'custom', from: '2026-11-18', to: '2026-11-20' });
    await flushPromises();
    expect(query).toHaveBeenLastCalledWith('9001', {
      ...state, range: 'CUSTOM', start: '2026-11-18', end: '2026-11-20', page: 1,
    });

    expect(wrapper.get('.repair-reliability').text()).toContain('1.20');
    expect(wrapper.get('.repair-reliability').text()).toContain('2.50');
    expect(wrapper.get('[data-metric=mttr] .reliability-samples').text()).toContain('5');

    selector.vm.$emit('update:modelValue', { preset: 'custom', from: '', to: '' });
    await flushPromises();
    expect(query).toHaveBeenLastCalledWith('9001', {
      ...state, range: 'ALL', start: '', end: '', page: 1,
    });
  } finally {
    wrapper.unmount();
    query.mockRestore();
  }
});

it('shows completed and awaiting acceptance scope for both fault distributions', async () => {
  const state = archiveState().repair;
  const query = vi.spyOn(api, 'equipmentRepairHistory').mockResolvedValue({
    period: { range: 'RECENT', start: '2025-11-27', end: '2026-11-27', timeField: 'reportedAt' },
    data: [], page: { number: 1, size: 20, total: 0 }, faultTypes: [], faultCauses: [],
  });
  const wrapper = shallowMount(EquipmentRepairRecords, { props: { equipmentId: '9001', state } });
  try {
    await flushPromises();
    for (const key of ['types', 'causes']) {
      expect(wrapper.get(`[data-distribution="${key}"] .fault-context`).text())
        .toBe('仅统计已完成、待验收工单');
    }
  } finally { wrapper.unmount(); query.mockRestore(); }
});

it('renders fault causes as a rounded ring with matching legend counts', async () => {
  const query = vi.spyOn(api, 'equipmentRepairHistory').mockResolvedValue({
    period: { range: 'RECENT', start: '2025-11-27', end: '2026-11-27', timeField: 'reportedAt' },
    data: [], page: { number: 1, size: 20, total: 3 }, faultTypes: [],
    faultCauses: [{ key: '601', label: '磨损', count: 2 }, { key: '__empty__', label: '', count: 1 }],
  });
  const wrapper = shallowMount(EquipmentRepairRecords, { props: { equipmentId: '9001', state: archiveState().repair } });
  try {
    await flushPromises();
    const panel = wrapper.get('[data-distribution="causes"]');
    const option = panel.getComponent({ name: 'AnalyticsChart' }).props('option');
    expect(option.series[0]).toMatchObject({
      type: 'pie', radius: ['60%', '88%'], padAngle: 3, itemStyle: { borderRadius: 8 },
    });
    expect(option.series[0].data.map((row: { value: number }) => row.value)).toEqual([2, 1]);
    expect(panel.findAll('.fault-swatch')).toHaveLength(2);
    expect(panel.text()).toContain('66.7%');
    expect(panel.text()).toContain('33.3%');
    expect(panel.text()).toContain('未填写');
  } finally { wrapper.unmount(); query.mockRestore(); }
});
