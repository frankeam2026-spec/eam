import { flushPromises, shallowMount } from '@vue/test-utils';
import { createPinia, setActivePinia } from 'pinia';
import { computed } from 'vue';
import { createMemoryHistory, createRouter, matchedRouteKey } from 'vue-router';
import { expect, it, vi } from 'vitest';
import MaintenanceModule from '../components/MaintenanceModule.vue';
import { maintenanceApi, emptyDefinition } from '../maintenance';
import { resolvePlanning } from '../selectors';
import { useAuthStore } from '../stores/auth';
import { maintenanceMenu, permissionMenus, normalizeMenuGrants } from '../rolePermissions';
import { PermissionAction } from '../permissionActions';
vi.mock('../selectors', async importOriginal => ({
  ...await importOriginal<typeof import('../selectors')>(),
  resolvePlanning: vi.fn(async () => ({ equipment: [], users: [], standards: [] })),
}));

it('uses only the standard grant for both definition kinds without promoting legacy type grants', () => {
  expect(permissionMenus.find(menu => menu.key === 'maintenanceStandard')!.actions).not.toContain(PermissionAction.IMPORT);
  expect(maintenanceMenu('types')).toBe('maintenanceStandard');
  expect(maintenanceMenu('standards')).toBe('maintenanceStandard');
  expect(maintenanceMenu('plans')).toBe('maintenancePlan');
  expect(permissionMenus.some(menu => menu.key === 'maintenanceType')).toBe(false);
  expect(normalizeMenuGrants({ maintenanceType: { actions: [PermissionAction.VIEW], dataScopes: ['all'], orgIds: [] } }).maintenanceStandard).toBeUndefined();
});

it.each(['types', 'standards'])('keeps old %s links and switches the two authorized definition tabs', async kind => {
  const pinia = createPinia();
  setActivePinia(pinia);
  const auth = useAuthStore();
  auth.grantedActions = { maintenanceStandard: [PermissionAction.VIEW] };
  vi.spyOn(maintenanceApi, 'listContext').mockResolvedValue({ organizations: [] });
  const query = vi.spyOn(maintenanceApi, 'query').mockResolvedValue({ data: [], page: { number: 1, size: 20, total: 0 } });
  const types = vi.spyOn(maintenanceApi, 'list').mockResolvedValue({ data: [] });
  vi.spyOn(maintenanceApi, 'choices').mockResolvedValue({ equipment: [], users: [], organizations: [], categories: [], types: [] } as never);
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/maintenance/:kind', name: 'maintenance', component: MaintenanceModule }] });
  await router.push('/maintenance/' + kind);
  const wrapper = shallowMount(MaintenanceModule, { global: {
    plugins: [pinia, router], provide: { [matchedRouteKey as symbol]: computed(() => router.currentRoute.value.matched[0]) },
    renderStubDefaultSlot: true, stubs: { ElTableColumn: { template: '<span />' } },
  } });
  try {
    await flushPromises();
    const tabs = wrapper.getComponent({ name: 'ElTabs' });
    expect(tabs.props('modelValue')).toBe(kind);
    expect(tabs.findAllComponents({ name: 'ElTabPane' }).map(tab => tab.props('label'))).toEqual(['保养标准', '保养类型']);
    const other = kind === 'types' ? 'standards' : 'types';
    tabs.vm.$emit('tab-change', other);
    await flushPromises();
    expect(router.currentRoute.value.params.kind).toBe(other);
    expect(tabs.props('modelValue')).toBe(other);
    expect(query).toHaveBeenCalledWith('standards', expect.any(Object));
    expect(types).toHaveBeenCalledWith('types');
    expect(wrapper.findAllComponents({ name: 'ElButton' }).some(button => button.text().includes('新增'))).toBe(false);
    expect(wrapper.findAllComponents({ name: 'ElButton' }).some(button => button.text() === '导入')).toBe(false);
    auth.grantedActions = { maintenanceStandard: [PermissionAction.VIEW, PermissionAction.CREATE] };
    await flushPromises();
    const importButton = wrapper.findAllComponents({ name: 'ElButton' }).find(button => button.text() === '导入');
    expect(Boolean(importButton)).toBe(other === 'standards');
    if (importButton) {
      await importButton.trigger('click');
      expect(wrapper.getComponent({ name: 'MaintenanceStandardImportDialog' }).props('modelValue')).toBe(true);
    }

  } finally { wrapper.unmount(); vi.restoreAllMocks(); }
});

it('clears the previous definition list while the other tab is loading', async () => {
  const pinia = createPinia(); setActivePinia(pinia);
  useAuthStore().grantedActions = { maintenanceStandard: [PermissionAction.VIEW] };
  vi.spyOn(maintenanceApi, 'listContext').mockResolvedValue({ organizations: [] });
  vi.spyOn(maintenanceApi, 'query').mockResolvedValue({ data: [{ id: 'STD', code: 'MS-1', name: '旧标准' }] as never, page: { number: 1, size: 20, total: 1 } });
  let finish!: (value: Awaited<ReturnType<typeof maintenanceApi.list>>) => void;
  vi.spyOn(maintenanceApi, 'list').mockReturnValue(new Promise(resolve => { finish = resolve; }));
  vi.spyOn(maintenanceApi, 'choices').mockResolvedValue({ equipment: [], users: [], organizations: [], categories: [], types: [] } as never);
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/maintenance/:kind', name: 'maintenance', component: MaintenanceModule }] });
  await router.push('/maintenance/standards');
  const wrapper = shallowMount(MaintenanceModule, { global: { plugins: [pinia, router],
    provide: { [matchedRouteKey as symbol]: computed(() => router.currentRoute.value.matched[0]) },
    renderStubDefaultSlot: true, stubs: { ElTableColumn: { template: '<span />' } } } });
  try {
    await flushPromises();
    const table = () => wrapper.findAllComponents({ name: 'AppBusinessTable' }).find(component => component.props('total') !== undefined)!;
    expect(table().props('rows').map((row: { id: string }) => row.id)).toEqual(['STD']);
    wrapper.getComponent({ name: 'ElTabs' }).vm.$emit('tab-change', 'types');
    await flushPromises();
    expect(table().props('rows')).toEqual([]);
    finish({ data: [{ id: 'TYPE', code: 'MT-D', name: '日', period: 1, unit: '日' }] as never });
    await flushPromises();
    expect(table().props('rows').map((row: { id: string }) => row.id)).toEqual(['TYPE']);
  } finally { wrapper.unmount(); vi.restoreAllMocks(); }
});

it('keeps all selected standard equipment tags in a full-width field', async () => {
  const pinia = createPinia(); setActivePinia(pinia);
  useAuthStore().grantedActions = { maintenanceStandard: [PermissionAction.VIEW, PermissionAction.EDIT] };
  const equipment = Array.from({ length: 20 }, (_, index) => ({ id: String(index + 1), name: '长名称测试设备' + index }));
  vi.spyOn(maintenanceApi, 'get').mockResolvedValue({ data: { ...emptyDefinition(), id: 'STD', equipmentIds: equipment.map(row => row.id) } });
  vi.spyOn(maintenanceApi, 'list').mockResolvedValue({ data: [] });
  vi.spyOn(maintenanceApi, 'choices').mockResolvedValue({ equipment: [], users: [], organizations: [], categories: [], types: [] } as never);
  vi.mocked(resolvePlanning).mockResolvedValueOnce({ equipment, users: [], standards: [] });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/maintenance/:kind/:id/edit', name: 'maintenance-edit', component: MaintenanceModule }] });
  await router.push('/maintenance/standards/STD/edit');
  const wrapper = shallowMount(MaintenanceModule, { global: { plugins: [pinia, router],
    provide: { [matchedRouteKey as symbol]: computed(() => router.currentRoute.value.matched[0]) },
    renderStubDefaultSlot: true, stubs: { ElTableColumn: { template: '<span />' } } } });
  try {
    await flushPromises();
    const field = wrapper.findAll('.maintenance-form-grid > label').find(label => label.find('span').text() === '设备')!;
    expect(field.classes()).toContain('full-row');
    expect(field.findAllComponents({ name: 'ElTag' })).toHaveLength(20);
    expect(field.text()).toContain('长名称测试设备19');
    const remark = wrapper.findAll('.maintenance-form-grid > label').find(label => label.find('span').text() === '说明')!;
    expect(remark.classes()).toContain('full-row');
    expect(wrapper.findAllComponents({ name: 'AppBusinessTable' }).find(table => table.classes().includes('item-edit-table'))!.props('fill')).toBe(true);
    expect(wrapper.findAll('.maintenance-form-grid > label').some(label => label.find('span').text() === '设备类别')).toBe(false);
  } finally { wrapper.unmount(); vi.restoreAllMocks(); }
});
