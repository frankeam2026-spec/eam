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
  }));
  const wrapper = shallowMount(EquipmentRepairRecords, { props: { equipmentId: '9001', state } });
  try {
    await flushPromises();
    const selector = wrapper.getComponent(AnalyticsPeriodSelect);
    expect(selector.props('rangeOnly')).toBe(true);
    expect(selector.props('modelValue')).toEqual({
      preset: 'RECENT', from: '2025-11-27', to: '2026-11-27',
    });
    expect(query).toHaveBeenCalledWith('9001', state);

    selector.vm.$emit('update:modelValue', { preset: 'custom', from: '2026-11-18', to: '' });
    await flushPromises();
    expect(query).toHaveBeenCalledOnce();

    selector.vm.$emit('update:modelValue', { preset: 'custom', from: '2026-11-18', to: '2026-11-20' });
    await flushPromises();
    expect(query).toHaveBeenLastCalledWith('9001', {
      ...state, range: 'CUSTOM', start: '2026-11-18', end: '2026-11-20', page: 1,
    });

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
