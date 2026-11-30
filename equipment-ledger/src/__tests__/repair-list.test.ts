import { describe, it, expect, beforeEach, vi } from 'vitest';
import { flushPromises, mount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { computed, effectScope, nextTick } from 'vue';
import { createMemoryHistory, createRouter, matchedRouteKey } from 'vue-router';
import * as api from '../api';
import { businessApi } from '../businessConfig';
import RepairWorkOrders from '../components/RepairWorkOrders.vue';
import { repairListParameters, useRepairColumns } from '../composables/repair/useRepairList';
import { enumLabel } from '../i18n';
import { PermissionAction } from '../permissionActions';
import { RepairOrderStatus } from '../statusCodes';
import { useWorkInboxStore } from '../stores/workInbox';
beforeEach(() => localStorage.clear());
describe('repair list compatibility', () => {
  it('lets only eligible rows claim with their current version and refreshes the list', async () => {
    const mine = {
      id: '42', orderNo: 'WX-42', equipmentId: '9007199254740995', equipmentCode: 'EQ-42', rowVersion: 7, status: RepairOrderStatus.PENDING_CLAIM, canClaim: true,
    } as api.RepairRecord;
    const other = { ...mine, id: '43', orderNo: 'WX-43', canClaim: false };
    const claimed = { ...mine, status: RepairOrderStatus.PROCESSING, canClaim: false };
    const page = { number: 1, size: 20, total: 2 };
    const counts = { pending: 1, owned: 0, mine: 0, accept: 0, created: 0, dispatch: 0, all: 2 };
    const list = vi.spyOn(api, 'listRepairs')
      .mockResolvedValueOnce({ data: [mine, other], page, counts })
      .mockResolvedValue({ data: [claimed, other], page, counts: { ...counts, pending: 0 } });
    const claim = vi.spyOn(api, 'repairWorkflowAction').mockResolvedValue({ data: claimed });
    vi.spyOn(api, 'listBase').mockResolvedValue({ data: [] });
    vi.spyOn(businessApi, 'runtime').mockResolvedValue({ configuration: { fields: [] }, version: 0 } as never);
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [{ path: '/repairs', name: 'repairs', component: RepairWorkOrders }, { path: '/equipment/:id/history', name: 'equipment-history', component: { template: '<div />' } }],
    });
    await router.push('/repairs');
    const wrapper = mount(RepairWorkOrders, {
      props: { currentUser: '维修员', grantedActions: [PermissionAction.VIEW, PermissionAction.DISPATCH] },
      global: {
        plugins: [createPinia(), router],
        provide: { [matchedRouteKey as symbol]: computed(() => router.currentRoute.value.matched[0]) },
      },
    });
    try {
      await flushPromises();
      const buttons = wrapper.findAll('button');
      const accept = buttons.filter((button) => button.text() === '接单');
      expect(accept).toHaveLength(1);
      expect(buttons.some((button) => button.text() === '查看')).toBe(true);
      await accept[0]!.trigger('click');
      await flushPromises();
      expect(claim).toHaveBeenCalledExactlyOnceWith('42', 7, { action: 'claim' });
      expect(list).toHaveBeenCalledTimes(2);
      expect(wrapper.findAll('button').some((button) => button.text() === '接单')).toBe(false);
      await wrapper.findAll('button').find((button) => button.text() === 'EQ-42')!.trigger('click');
      await flushPromises();
      expect(router.currentRoute.value.name).toBe('equipment-history');
      expect(router.currentRoute.value.params.id).toBe('9007199254740995');
    } finally {
      wrapper.unmount();
    }
  });

  it('displays the new dispatch wording while routing and filtering by existing codes', () => {
    setActivePinia(createPinia());
    const inbox = useWorkInboxStore();
    const row = {
      module: 'repair', id: '1', orderId: '42', orderNo: 'WX-42', equipmentName: '泵',
      status: '待派工', kind: '待派工', title: '', todo: 1, done: 0, isRead: 0, time: '',
    };
    expect(RepairOrderStatus.PENDING_DISPATCH).toBe(row.status);
    expect(PermissionAction.DISPATCH).toBe('派工');
    expect(enumLabel('status', row.status)).toBe('待派单');
    expect(inbox.actionLabel(row)).toBe('派单');
    expect(inbox.destination(row, { actionable: true }).query).toMatchObject({ taskAction: '派工' });
  });

  it('keeps relation separate from field conditions and preserves the search contract', () => {
    const result = repairListParameters(
      { keyword: '泵' },
      [
        { field: 'relation', operator: 'in', values: ['owned', 'created'] },
        { field: 'severity', operator: 'in', values: ['紧急'] },
      ],
      'reportedAt',
      'desc',
    );
    expect(result.relation).toBe('owned,created');
    expect(result.keyword).toBe('泵');
    expect(JSON.parse(result.advanced)).toEqual([
      { field: 'severity', operator: 'in', values: ['紧急'] },
    ]);
  });
  it('preserves the old preference keys and legacy date/status migration', async () => {
    localStorage.setItem('eam-repair-columns', '["orderNo","faultAt"]');
    localStorage.setItem('eam-repair-widths', '{"orderNo":188}');
    const scope = effectScope();
    const prefs = scope.run(() => useRepairColumns(['orderNo', 'status']))!;
    expect(prefs.visibleColumns.value).toEqual(['orderNo', 'reportedAt', 'status']);
    expect(prefs.widths.value.orderNo).toBe(188);
    prefs.widths.value.orderNo = 190;
    await nextTick();
    expect(JSON.parse(localStorage.getItem('eam-repair-widths')!)).toEqual({ orderNo: 190 });
    expect(localStorage.getItem('eam-repair-columns-')).toBeNull();
    scope.stop();
  });
});
