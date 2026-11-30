<script setup lang="ts">
import { ref } from 'vue';
import AppDialog from './common/AppDialog.vue';
import ImportBatchPanel from './common/ImportBatchPanel.vue';
import { importApi } from '../imports';
import { tr } from '../i18n';
defineProps<{ modelValue: boolean }>();
const emit = defineEmits<{ 'update:modelValue': [boolean]; imported: [] }>();
const api = importApi('/maintenance/standards/import-batches');
const batchId = ref('');
const busy = ref(false);
</script>
<template>
  <AppDialog
    :model-value="modelValue"
    :title="tr('maintenance.excel.importTitle')"
    width="1100px"
    :busy="busy"
    class="standard-import-dialog"
    @update:model-value="emit('update:modelValue', $event)"
  >
    <ImportBatchPanel
      v-if="modelValue"
      :api="api"
      :object-label="tr('ui.equipment.text0009')"
      :batch-id="batchId"
      :max-rows="1000"
      :hidden-keys="['references', 'spares', 'links']"
      :preview-keys="['code', 'name', 'department', 'module', 'itemName', 'typeCode', 'content', 'valueType']"
      :instructions="tr('maintenance.excel.instructions') + ' ' + tr('maintenance.excel.limitHint')"
      presentation="dialog"
      @busy-change="busy = $event"
      @batch-change="batchId = $event"
      @completed="emit('imported')"
      @back="emit('update:modelValue', false)"
    />
  </AppDialog>
</template>
<style>
.standard-import-dialog .el-dialog__body {
  overflow: hidden;
}
</style>
