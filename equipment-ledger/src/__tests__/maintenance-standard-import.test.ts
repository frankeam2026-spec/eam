import { shallowMount, flushPromises } from '@vue/test-utils';
import { expect, it, vi } from 'vitest';
import ImportDialog from '../components/MaintenanceStandardImportDialog.vue';
import ImportBatchPanel from '../components/common/ImportBatchPanel.vue';
import type { ImportBatch } from '../imports';
import { ImportBatchStatus } from '../statusCodes';

it('uses the same batch panel as equipment and preserves the batch when reopened', async () => {
  const wrapper = shallowMount(ImportDialog, {
    props: { modelValue: true },
    global: { renderStubDefaultSlot: true },
  });
  try {
    const panel = wrapper.getComponent(ImportBatchPanel);
    expect(panel.props('objectLabel')).toBe('保养标准');
    expect(panel.props('maxRows')).toBe(1000);
    expect(panel.props('previewKeys')).toContain('itemName');
    expect(panel.props('hiddenKeys')).toEqual(['references', 'spares', 'links']);
    expect(panel.props('presentation')).toBe('dialog');
    panel.vm.$emit('batch-change', 'batch-1');
    await flushPromises();
    expect(panel.props('batchId')).toBe('batch-1');
    panel.vm.$emit('completed', {});
    expect(wrapper.emitted('imported')).toHaveLength(1);
    panel.vm.$emit('busy-change', true);
    await flushPromises();
    expect(wrapper.getComponent({ name: 'AppDialog' }).props('busy')).toBe(true);
    await wrapper.setProps({ modelValue: false });
    await wrapper.setProps({ modelValue: true });
    expect(wrapper.getComponent(ImportBatchPanel).props('batchId')).toBe('batch-1');
  } finally {
    wrapper.unmount();
  }
});

it('loads synchronous READY previews and counts grouped records rather than project rows', async () => {
  const ready: ImportBatch = {
    id: 'batch',
    state: ImportBatchStatus.READY,
    rowVersion: 0,
    schemaVersion: 1,
    totalRows: 4,
    validRows: 4,
    errorRows: 0,
    errorCount: 0,
    autoNumberRows: 0,
    successRows: 0,
    recordCount: 2,
    message: '',
    fileName: 'standards.xlsx',
    createdAt: '',
    expiresAt: '',
    reportAvailable: true,
  };
  const api = {
    upload: vi.fn(async () => ready),
    state: vi.fn(async () => ready),
    preview: vi.fn(async () => ({
      data: [],
      columns: [],
      page: { number: 1, size: 20, total: 4 },
    })),
    confirm: vi.fn(async () => ({
      ...ready,
      state: ImportBatchStatus.INVALID,
      rowVersion: 1,
      errorRows: 1,
      errorCount: 1,
    })),
    results: vi.fn(),
    template: vi.fn(),
    report: vi.fn(),
  };
  const wrapper = shallowMount(ImportBatchPanel, {
    props: { api, objectLabel: '保养标准', presentation: 'dialog' },
    global: {
      renderStubDefaultSlot: true,
      stubs: {
        ElTableColumn: { template: '<span />' },
        ElUpload: {
          name: 'ElUpload',
          props: ['onChange'],
          methods: { clearFiles() {} },
          template: '<div><slot /></div>',
        },
      },
    },
  });
  try {
    wrapper.getComponent({ name: 'ElUpload' }).props('onChange')({
      raw: new File(['xlsx'], 'standards.xlsx'),
    });
    await flushPromises();
    expect(api.preview).toHaveBeenCalled();
    expect(api.confirm).not.toHaveBeenCalled();
    const notice = wrapper
      .findAllComponents({ name: 'ElAlert' })
      .map((alert) => alert.props('title'))
      .join('');
    expect(notice).toContain('2条保养标准');
    expect(notice).toContain('4行');
    // 只有明确点击确认后才进入提交；结果直接INVALID时也必须刷新错误行。
    const confirm = wrapper
      .findAllComponents({ name: 'ElButton' })
      .find((button) => button.text().includes('确认导入'));
    expect(confirm).toBeTruthy();
    await confirm!.trigger('click');
    await flushPromises();
    expect(api.confirm).toHaveBeenCalledTimes(1);
    expect(api.preview).toHaveBeenLastCalledWith('batch', 1, 20, true);
  } finally {
    wrapper.unmount();
  }
});
