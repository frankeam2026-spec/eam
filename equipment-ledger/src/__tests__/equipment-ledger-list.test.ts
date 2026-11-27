import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { defineComponent, computed } from 'vue';
import { createPinia, setActivePinia } from 'pinia';
import { createRouter, createMemoryHistory, matchedRouteKey } from 'vue-router';
import { shallowMount, flushPromises } from '@vue/test-utils';
import { ElMessageBox } from 'element-plus';
import EquipmentLedgerPage from '../pages/EquipmentLedgerPage.vue';
import EquipmentEditor from '../components/EquipmentEditor.vue';
import BusinessFields from '../components/business/BusinessFields.vue';
import TreeSelect from '../components/TreeSelect.vue';
import AppPagination from '../components/common/AppPagination.vue';
import ListSearchInput from '../components/common/ListSearchInput.vue';
import { useAuthStore } from '../stores/auth';
import { businessApi } from '../businessConfig';
import * as api from '../api';

const tableStub = defineComponent({
  name: 'AppBusinessTable',
  props: ['rows', 'loading', 'error', 'filtered'],
  template: '<section><slot v-if="!rows.length" name="empty" /></section>',
});
const row = { id: '1', code: 'EQ-1', name: 'Test equipment' } as api.EquipmentRecord;
const result = { data: [row], page: { number: 1, size: 20, total: 80 } };
const wrappers: ReturnType<typeof shallowMount>[] = [];
beforeEach(() => {
  localStorage.clear();
  vi.spyOn(businessApi, 'runtime').mockResolvedValue({ configuration: { fields: [] } } as never);
});
afterEach(() => {
  wrappers.splice(0).forEach((w) => w.unmount());
  vi.restoreAllMocks();
});

async function mountList(startPath = '/equipment') {
  const pinia = createPinia();
  setActivePinia(pinia);
  const auth = useAuthStore();
  auth.user = {
    id: 'u1',
    tenantId: 't1',
    name: 'Test',
    account: 'test',
    orgId: 'd1',
    company: 'Company',
    department: 'Department',
  };
  auth.authState = 'ready';
  auth.grantedActions = { equipment: ['查看'] };
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/equipment', name: 'equipment', component: EquipmentLedgerPage },
      { path: '/equipment/new', name: 'equipment-new', component: EquipmentLedgerPage },
    ],
  });
  await router.push(startPath);
  await router.isReady();
  const wrapper = shallowMount(EquipmentLedgerPage, {
    global: {
      plugins: [pinia, router],
      provide: { [matchedRouteKey as symbol]: computed(() => router.currentRoute.value.matched[0]) },
      renderStubDefaultSlot: true,
      stubs: {
        AppBusinessTable: tableStub,
        EquipmentEditor: startPath === '/equipment',
        BusinessFields: startPath === '/equipment',
        ElTableColumn: { template: '<span />' },
        ElButton: { template: '<button><slot /></button>' },
      },
    },
  });
  wrappers.push(wrapper);
  await flushPromises();
  return wrapper;
}
describe('new equipment departure guard', () => {
  it.each([false, true])(
    'leaves the department blank and guards only actual changes (manual selection: %s)',
    async (selectDepartment) => {
      vi.spyOn(api, 'listEquipment').mockResolvedValue(result);
      const active = { code: '', manager: '', status: '启用' } as const;
      vi.spyOn(api, 'equipmentBatchOptions').mockResolvedValue({
        departments: [
          { ...active, id: 'c1', name: 'Company', type: '公司', parentId: '' },
          { ...active, id: 'd1', name: 'Department', type: '部门', parentId: 'c1' },
        ],
        users: [],
      });
      const confirm = vi.spyOn(ElMessageBox, 'confirm').mockRejectedValue('close');
      const wrapper = await mountList('/equipment/new');
      const editor = wrapper.findComponent(EquipmentEditor);
      const department = editor.findAllComponents(TreeSelect).find((select) =>
        select.props('nodes').some((node) => node.id === 'd1'),
      )!;
      const cancel = () =>
        editor.findAll('button').find((button) => button.text() === '取消')!.trigger('click');
      expect(department.props('modelValue')).toBe('');
      if (selectDepartment) {
        department.vm.$emit('update:modelValue', 'd1');
        expect(editor.props('modelValue')).toMatchObject({ departmentOrgId: 'd1', company: 'Company' });
        await cancel();
        await flushPromises();
        expect(confirm).toHaveBeenCalledOnce();
        expect(wrapper.vm.$route.name).toBe('equipment-new');
        department.vm.$emit('update:modelValue', '');
        confirm.mockClear();
      }
      await cancel();
      await flushPromises();
      expect(confirm).not.toHaveBeenCalled();
      expect(wrapper.vm.$route.name).toBe('equipment');
    },
  );
});
describe('equipment ledger query feedback', () => {
  it('renders a linked device only as its own list row', async () => {
    const child = { ...row, id: '2', code: 'EQ-2', name: 'Test child' };
    const parent = {
      ...row,
      children: [{ equipmentId: child.id, code: child.code, name: child.name, brand: '', model: '' }],
    };
    vi.spyOn(api, 'listEquipment').mockResolvedValue({ ...result, data: [parent, child] });
    const wrapper = await mountList();
    const tableRows = wrapper.findComponent({ name: 'AppBusinessTable' }).props('rows');
    expect(tableRows).toEqual([{ ...parent, children: undefined }, child]);
    expect(parent.children[0]?.equipmentId).toBe(child.id);
  });

  it('uses server pagination with 20 rows and distinguishes applied-query emptiness', async () => {
    const read = vi
      .spyOn(api, 'listEquipment')
      .mockResolvedValue({ data: [], page: { number: 1, size: 20, total: 0 } });
    const wrapper = await mountList();
    expect(wrapper.findComponent(AppPagination).props('pageSizes')).toEqual([20, 50, 100]);
    expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ page: 1, size: 20 }));
    expect(wrapper.findComponent({ name: 'AppBusinessTable' }).props('filtered')).toBe(false);
    expect(wrapper.text()).not.toContain('没有找到匹配的设备');
    expect(wrapper.text()).toContain('当前授权范围内暂无设备');
    expect(wrapper.text()).not.toContain('点击“新增”建立第一条设备档案');
    wrapper.findComponent(ListSearchInput).vm.$emit('update:modelValue', 'missing-equipment');
    await wrapper.find('form.filters').trigger('submit');
    await flushPromises();
    expect(read).toHaveBeenLastCalledWith(
      expect.objectContaining({ keyword: 'missing-equipment', size: 20 }),
    );
    expect(wrapper.text()).toContain('没有找到匹配的设备');
    expect(wrapper.text()).toContain('清除查询条件');
  });
  it('keeps the failed page for explicit retry and does not show a stale result count', async () => {
    const read = vi.spyOn(api, 'listEquipment').mockResolvedValue(result);
    const wrapper = await mountList();
    read.mockRejectedValueOnce(new Error('Test connection failed'));
    wrapper.findComponent(AppPagination).vm.$emit('update:page', 2);
    await flushPromises();
    expect(wrapper.findComponent({ name: 'AppBusinessTable' }).props('error')).toBe('Test connection failed');
    expect(wrapper.find('.result-count').text()).toBe('设备列表加载失败');
    expect(read).toHaveBeenCalledTimes(2);
    await wrapper
      .findAll('button')
      .find((b) => b.text() === '重试')!
      .trigger('click');
    await flushPromises();
    expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2, size: 20 }));
    expect(wrapper.findComponent({ name: 'AppBusinessTable' }).props('error')).toBe('');
    expect(wrapper.find('.result-count').text()).toContain('80');
  });
  it('ignores late failures from an older query without removing the current result', async () => {
    let rejectOld!: (reason: Error) => void;
    const old = new Promise<typeof result>((_resolve, reject) => {
      rejectOld = reject;
    });
    const read = vi
      .spyOn(api, 'listEquipment')
      .mockImplementationOnce(() => old)
      .mockResolvedValue(result);
    const wrapper = await mountList();
    expect(wrapper.findComponent({ name: 'AppBusinessTable' }).props('loading')).toBe(true);
    wrapper.findComponent(ListSearchInput).vm.$emit('update:modelValue', 'latest');
    await wrapper.find('form.filters').trigger('submit');
    await flushPromises();
    rejectOld(new Error('Stale failure'));
    await flushPromises();
    const table = wrapper.findComponent({ name: 'AppBusinessTable' });
    expect(table.props('rows')).toEqual([row]);
    expect(table.props('loading')).toBe(false);
    expect(table.props('error')).toBe('');
    expect(read).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: 'latest' }));
  });
});
