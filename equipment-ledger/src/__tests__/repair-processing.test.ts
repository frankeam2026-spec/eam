import { flushPromises, shallowMount } from '@vue/test-utils';
import { createPinia } from 'pinia';
import { expect, it, vi } from 'vitest';
import { computed } from 'vue';
import { createMemoryHistory, createRouter, matchedRouteKey } from 'vue-router';
import * as api from '../api';
import RepairWorkflow from '../components/RepairWorkflow.vue';
import { PermissionAction } from '../permissionActions';
import { RepairOrderStatus } from '../statusCodes';

it.each([false, true])('initializes processing fields (saved result: %s)', async (saved) => {
  vi.spyOn(api, 'listBase').mockResolvedValue({ data: [] });
  vi.spyOn(api, 'repairWorkflow').mockResolvedValue({
    data: {
      order: {
        id: '42',
        orderNo: 'REP-42',
        equipmentCode: 'EQ-42',
        equipmentName: '测试设备',
        department: '测试部门',
        faultType: '机械故障',
        severity: '',
        description: '设备无法启动',
        reporter: '报修人',
        assignee: '维修人',
        repairAction: '',
        downtimeMinutes: 0,
        status: RepairOrderStatus.PROCESSING,
        reportedAt: '2026-11-27T08:00',
        faultTypeId: '10',
        attachments: [],
        processingResultId: saved ? '20' : '',
      },
      model: '',
      candidates: [],
      events: [],
      materials: [],
      installed: [],
      canClaim: false,
      canProcess: true,
      canAccept: false,
      canDispatch: false,
      canIssue: false,
      results: [{ id: '20', name: '已解决', resolved: true }],
    },
  });
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/repairs/:id', name: 'repair-detail', component: RepairWorkflow }],
  });
  await router.push({ name: 'repair-detail', params: { id: '42' }, query: { taskAction: PermissionAction.PROCESS } });
  const wrapper = shallowMount(RepairWorkflow, {
    global: {
      plugins: [createPinia(), router],
      provide: { [matchedRouteKey as symbol]: computed(() => router.currentRoute.value.matched[0]) },
      renderStubDefaultSlot: true,
      stubs: { ElTableColumn: { template: '<span />' } },
    },
  });
  try {
    await flushPromises();
    const form = wrapper.get('.processing-form');
    const faultType = form.get('tree-select-stub[placeholder="请选择故障类型"]');
    expect(faultType.attributes('modelvalue')).toBe(saved ? '10' : '');
    const processingResult = form.findAll('label').find((label) => label.text().startsWith('处理结果'));
    expect(processingResult?.get('el-select-stub').attributes('modelvalue')).toBe(saved ? '20' : '');
  } finally {
    wrapper.unmount();
  }
});

it.each(['正常', '带病运行', '故障'])('requires and submits acceptance equipment state: %s', async (state) => {
  vi.spyOn(api, 'listBase').mockResolvedValue({ data: [] });
  const detail = {
    order: { id: '42', orderNo: 'WX-42', equipmentCode: 'EQ-42', equipmentName: '设备', department: '',
      faultType: '', severity: '', description: '', reporter: '报修人', assignee: '维修人',
      repairAction: '', downtimeMinutes: 0, status: RepairOrderStatus.PENDING_ACCEPTANCE,
      rowVersion: 7, reportedAt: '2026-11-27T08:00', attachments: [] },
    model: '', candidates: [], events: [], materials: [], installed: [], results: [],
    canClaim: false, canProcess: false, canAccept: true, canDispatch: false, canIssue: false,
  };
  vi.spyOn(api, 'repairWorkflow').mockResolvedValue({ data: detail });
  const save = vi.spyOn(api, 'repairWorkflowAction').mockResolvedValue({ data: detail.order });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/repairs/:id', name: 'repair-detail', component: RepairWorkflow }] });
  await router.push({ name: 'repair-detail', params: { id: '42' }, query: { taskAction: PermissionAction.ACCEPT } });
  const wrapper = shallowMount(RepairWorkflow, {
    global: { plugins: [createPinia(), router],
      provide: { [matchedRouteKey as symbol]: computed(() => router.currentRoute.value.matched[0]) },
      renderStubDefaultSlot: true, stubs: { ElTableColumn: { template: '<span />' } } },
  });
  try {
    await flushPromises();
    const form = wrapper.get('.action-form');
    const select = form.findComponent({ name: 'ElSelect' });
    expect(select.props('modelValue')).toBe('');
    expect(select.findAllComponents({ name: 'ElOption' }).map(x => x.props('value'))).toEqual(['正常', '带病运行', '故障']);
    form.findComponent({ name: 'ElRate' }).vm.$emit('update:modelValue', 5);
    form.findComponent({ name: 'ElInput' }).vm.$emit('update:modelValue', '验收说明');
    await form.trigger('submit');
    await flushPromises();
    expect(save).not.toHaveBeenCalled();
    select.vm.$emit('update:modelValue', state);
    await form.trigger('submit');
    await flushPromises();
    expect(save).toHaveBeenCalledWith('42', 7, expect.objectContaining({ action: 'accept', equipmentStatus: state, score: 5, comment: '验收说明' }));
  } finally { wrapper.unmount(); vi.restoreAllMocks(); }
});
