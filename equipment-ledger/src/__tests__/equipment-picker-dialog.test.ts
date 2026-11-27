import { flushPromises, shallowMount } from '@vue/test-utils';
import { afterEach, expect, it, vi } from 'vitest';
import * as api from '../api';
import EquipmentPickerDialog from '../components/common/EquipmentPickerDialog.vue';

afterEach(() => vi.restoreAllMocks());

const child = { id: '2', code: 'EQ-02', name: '子设备' } as api.EquipmentRecord;
const parent = {
  id: '1',
  code: 'EQ-01',
  name: '父设备',
  children: [{ equipmentId: child.id, code: child.code, name: child.name, brand: '', model: '' }],
} as api.EquipmentRecord;
const result = { data: [parent, child], page: { number: 1, size: 20, total: 21 } };

it('shows the equipment page without expanding relationships and selects the actual child row', async () => {
  const list = vi.spyOn(api, 'listEquipment').mockResolvedValue(result);
  const wrapper = shallowMount(EquipmentPickerDialog, {
    props: { modelValue: true, showCategory: true, excludedIds: [parent.id] },
    global: { renderStubDefaultSlot: true },
  });
  try {
    await flushPromises();
    const table = wrapper.getComponent({ name: 'AppBusinessTable' });
    expect(list).toHaveBeenCalledOnce();
    expect(table.props('rows')).toEqual([{ ...parent, children: undefined }, child]);
    expect(table.props('total')).toBe(21);
    expect(parent.children?.[0]?.equipmentId).toBe(child.id);

    table.vm.$emit('row-double-click', parent);
    expect(wrapper.emitted('select')).toBeUndefined();
    table.vm.$emit('row-double-click', child);
    expect(wrapper.emitted('select')).toEqual([[child]]);
    expect(wrapper.emitted('update:modelValue')).toEqual([[false]]);
  } finally {
    wrapper.unmount();
  }
});

it('keeps the specialized candidate loader and displays only the rows on that page', async () => {
  const loadRows = vi.fn().mockResolvedValue({ ...result, data: [parent] });
  const wrapper = shallowMount(EquipmentPickerDialog, {
    props: { modelValue: true, multiple: true, loadRows },
    global: { renderStubDefaultSlot: true },
  });
  try {
    await flushPromises();
    expect(loadRows).toHaveBeenCalledExactlyOnceWith('', 1, 20);
    expect(wrapper.getComponent({ name: 'AppBusinessTable' }).props('rows')).toEqual([
      { ...parent, children: undefined },
    ]);
  } finally {
    wrapper.unmount();
  }
});
