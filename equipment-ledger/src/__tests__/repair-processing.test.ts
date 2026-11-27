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
