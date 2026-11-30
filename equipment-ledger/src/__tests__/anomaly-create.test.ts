import { flushPromises, mount } from '@vue/test-utils';
import { createPinia } from 'pinia';
import { expect, it, vi } from 'vitest';
import { createMemoryHistory, createRouter, RouterView } from 'vue-router';
import * as api from '../api';
import ExperienceManager from '../components/ExperienceManager.vue';
import EquipmentPickerDialog from '../components/common/EquipmentPickerDialog.vue';
import { useBaseDataStore } from '../stores/baseData';

it('opens the saved anomaly without the in-flight save guard blocking navigation', async () => {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/anomalies/:id?',
        component: ExperienceManager,
        meta: { page: 'anomalies' },
      },
    ],
  });
  const anomaly = { id: '240', code: 'YC-00240', status: '待处理', events: [] };
  const request = vi.spyOn(api, 'request').mockResolvedValue({ data: anomaly });
  const pinia = createPinia();
  vi.spyOn(useBaseDataStore(pinia), 'load').mockResolvedValue(undefined);
  await router.push('/anomalies/new');
  const page = mount(RouterView, {
    global: {
      plugins: [pinia, router],
      stubs: { EquipmentPickerDialog: true, RepairOrderPicker: true, RepairUserPicker: true },
    },
  });
  try {
    page.getComponent(EquipmentPickerDialog).vm.$emit('select', {
      id: '320',
      code: 'EQ-320',
      name: 'Press',
    } as api.EquipmentRecord);
    await page.get('textarea').setValue('Unexpected sound');
    await page.get('.page-form-actions .el-button--primary').trigger('click');
    await flushPromises();

    const submission = request.mock.calls.find(
      ([path, init]) => path === '/anomalies' && init?.method === 'POST',
    );
    expect(JSON.parse(String(submission?.[1]?.body))).toMatchObject({
      equipmentId: '320',
      description: 'Unexpected sound',
      severity: '',
    });
    expect(router.currentRoute.value.path).toBe('/anomalies/240');
    expect(page.get('h1').text()).toBe('YC-00240');
  } finally {
    page.unmount();
  }
});

it('uses the standard identifier link for anomaly codes and still opens their details', async () => {
  const anomaly = { id: '240', code: 'YC-00240', status: '待处理', equipmentName: 'Press', description: '', events: [] };
  const request = vi.spyOn(api, 'request').mockImplementation(async (path) => (
    String(path).startsWith('/anomalies?')
      ? { data: [anomaly], page: { number: 1, size: 20, total: 1 } }
      : { data: anomaly }
  ) as never);
  const pinia = createPinia();
  vi.spyOn(useBaseDataStore(pinia), 'load').mockResolvedValue(undefined);
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/anomalies/:id?', component: ExperienceManager, meta: { page: 'anomalies' } }] });
  await router.push('/anomalies');
  const page = mount(RouterView, { global: { plugins: [pinia, router], stubs: { EquipmentPickerDialog: true, RepairOrderPicker: true, RepairUserPicker: true } } });
  try {
    await flushPromises();
    const code = page.findAll('button').find(button => button.text() === 'YC-00240')!;
    expect(code.classes()).toContain('is-link');
    expect(code.classes()).not.toContain('code-link');
    expect(code.classes()).not.toContain('text-action');
    await code.trigger('click');
    await flushPromises();
    expect(router.currentRoute.value.path).toBe('/anomalies/240');
    expect(page.get('h1').text()).toBe('YC-00240');
  } finally { page.unmount(); request.mockRestore(); }
});
