<script setup lang="ts">
import { computed } from 'vue';
import { ElImage, ElTableColumn } from 'element-plus';
import type { EquipmentRecord } from '../../api';
import { enumLabel, tr } from '../../i18n';
import { normalizeLocationPath } from '../../utils/locationPath';
import { formatNumber } from '../../utils/number';
import BusinessFields from '../business/BusinessFields.vue';
import AppAttachmentList from '../common/AppAttachmentList.vue';
import AppBusinessTable from '../common/AppBusinessTable.vue';
import type { BusinessColumn } from '../common/BusinessTable.types';
import DepartmentText from '../common/DepartmentText.vue';

const { equipment } = defineProps<{ equipment: EquipmentRecord }>();
const groups = [
  {
    id: 'profile',
    title: 'equipment.editor.archive',
    fields: [
      ['category', 'ui.equipment.text1082'],
      ['model', 'ui.equipment.text0091'],
      ['brand', 'ui.equipment.text0093'],
      ['serial', 'ui.equipment.text1666'],
      ['assetNo', 'ui.equipment.text0085'],
      ['tagCode', 'ui.equipment.text0089'],
      ['unit', 'ui.equipment.text0095'],
      ['level', 'ui.equipment.text0113'],
      ['source', 'ui.equipment.text0117'],
    ],
  },
  {
    id: 'placement',
    title: 'ui.equipment.text0097',
    fields: [
      ['company', 'ui.equipment.text0487'],
      ['department', 'ui.equipment.text0098'],
      ['owner', 'ui.equipment.text0102'],
      ['functionLocation', 'ui.equipment.text0108'],
    ],
  },
  {
    id: 'lifecycle',
    title: 'equipment.editor.purchase',
    fields: [
      ['state', 'ui.equipment.text0111'],
      ['useState', 'ui.equipment.text0112'],
      ['supplier', 'ui.equipment.text0118'],
      ['amount', 'ui.equipment.text0120'],
      ['purchaseDate', 'ui.equipment.text0122'],
      ['acquiredAt', 'equipment.archive.bookedAt'],
      ['inServiceDate', 'ui.equipment.text0124'],
      ['warranty', 'ui.equipment.text0125'],
      ['retirementDate', 'ui.equipment.text0126'],
      ['specialEquipment', 'output.import.label0007'],
      ['metrologyEquipment', 'output.import.label0008'],
      ['depreciationEnabled', 'output.import.label0009'],
    ],
  },
  {
    id: 'technical',
    title: 'ui.equipment.text0127',
    fields: [
      ['technicalParams', 'ui.equipment.text0128'],
      ['remark', 'ui.equipment.text0130'],
    ],
  },
] as const satisfies readonly {
  id: string;
  title: string;
  fields: readonly (readonly [keyof EquipmentRecord, string])[];
}[];
type Field = (typeof groups)[number]['fields'][number][0];

function display(field: Field) {
  const value = String(equipment[field] ?? '');
  if (!value.trim()) return '';
  if (field === 'amount') return formatNumber(value);
  if (field === 'functionLocation') return normalizeLocationPath(value);
  if (field === 'state' || field === 'useState') return enumLabel('status', value);
  if (
    field === 'specialEquipment' ||
    field === 'metrologyEquipment' ||
    field === 'depreciationEnabled'
  ) {
    return enumLabel('systemOption', value);
  }
  return value;
}
const detailGroups = computed(() =>
  groups.map((group) => ({
    ...group,
    fields: group.fields.map(([key, label]) => ({ key, label, value: display(key) })),
  })),
);

const images = computed(() => {
  const files = equipment.images?.length
    ? equipment.images
    : equipment.imageFileId
      ? [{ id: equipment.imageFileId, name: equipment.imageName || '' }]
      : [];
  return files.map((image) => ({
    ...image,
    isImage: true,
    url: `/api/v1/equipment/files/${image.id}/preview`,
  }));
});

type Child = NonNullable<EquipmentRecord['children']>[number];
type BomRow = NonNullable<EquipmentRecord['relatedSpares']>[number];
const childColumns = computed<BusinessColumn<Child>[]>(() => [
  { prop: 'code', label: tr('ui.equipment.text0078'), minWidth: 148 },
  { prop: 'name', label: tr('ui.equipment.text0081'), minWidth: 180 },
  { prop: 'model', label: tr('ui.equipment.text0091'), minWidth: 150 },
  { prop: 'brand', label: tr('ui.equipment.text0093'), minWidth: 120 },
]);
const bomColumns = computed<BusinessColumn<BomRow>[]>(() => [
  { prop: 'code', label: tr('ui.equipment.text0154'), minWidth: 148 },
  { prop: 'name', label: tr('ui.equipment.text0155'), minWidth: 180 },
  { prop: 'specification', label: tr('ui.equipment.text0091'), minWidth: 150 },
  { prop: 'unit', label: tr('ui.equipment.text0095'), minWidth: 90 },
  { prop: 'quantity', label: tr('ui.equipment.text0144'), minWidth: 100, align: 'right' },
]);
</script>

<template>
  <div class="equipment-basic-info">
    <div class="archive-surface">
      <section v-for="group in detailGroups" :key="group.id" class="archive-section">
        <h2>{{ tr(group.title) }}</h2>
        <div :class="{ 'archive-profile': group.id === 'profile' }">
          <dl class="archive-grid" :class="{ 'archive-notes': group.id === 'technical' }">
            <div
              v-for="{ key, label, value } in group.fields"
              :key="key"
              class="archive-field"
              :data-field="key"
            >
              <dt>{{ tr(label) }}</dt>
              <dd v-if="key === 'department'">
                <DepartmentText
                  :value="equipment.departmentPath || equipment.department"
                  :lookup="false"
                  empty=""
                />
              </dd>
              <dd v-else :class="{ 'archive-empty': !value }">{{ value || '' }}</dd>
            </div>
          </dl>
<!--          <figure v-if="group.id === 'profile'" class="archive-qrcode">-->
<!--            <ElImage-->
<!--              :src="`/api/v1/equipment/${equipment.id}/qrcode`"-->
<!--              :alt="tr('ui.equipment.text1383')"-->
<!--              fit="contain"-->
<!--            >-->
<!--              <template #error-->
<!--                ><span class="archive-empty">{{ tr('ui.equipment.text0160') }}</span></template-->
<!--              >-->
<!--            </ElImage>-->
<!--            <figcaption>{{ tr('ui.equipment.text1383') }}</figcaption>-->
<!--          </figure>-->
        </div>
      </section>
    </div>

    <div class="archive-surface">
      <section class="archive-section">
        <h2>{{ tr('ui.equipment.text0132') }}</h2>
        <AppAttachmentList v-if="images.length" :files="images" />
        <p v-else class="archive-empty">{{ equipment.imageName || tr('ui.equipment.text1371') }}</p>
      </section>
      <section class="archive-section" data-equipment-section="documents">
        <h2>{{ tr('ui.equipment.text0133') }}</h2>
        <AppBusinessTable
          v-if="equipment.documents?.length"
          :rows="equipment.documents"
          :pagination="false"
          :fill="false"
          :framed="false"
        >
          <ElTableColumn prop="code" :label="tr('ui.equipment.text0136')" :min-width="114" />
          <ElTableColumn
            prop="name"
            :label="tr('ui.equipment.text0138')"
            :min-width="178"
            show-overflow-tooltip
          />
          <ElTableColumn prop="type" :label="tr('ui.equipment.text0141')" :min-width="106" />
          <ElTableColumn :label="tr('ui.equipment.text0143')" :min-width="106">
            <template #default="{ row }">{{
              row.security || tr('ui.equipment.text0163')
            }}</template>
          </ElTableColumn>
          <ElTableColumn :label="tr('ui.equipment.text0144')" :width="88" align="right">
            <template #default="{ row }">{{ formatNumber(row.quantity ?? 1) }}</template>
          </ElTableColumn>
          <ElTableColumn
            :label="tr('ui.equipment.text0145')"
            fixed="right"
            :width="112"
            :resizable="false"
          >
            <template #default="{ row }">
              <a
                v-if="row.id"
                class="archive-download"
                :href="`/api/v1/equipment/files/${row.id}`"
                target="_blank"
                rel="noopener"
                >{{ tr('ui.equipment.text0139') }}</a
              >
              <span v-else class="archive-empty">{{ tr('ui.equipment.text0140') }}</span>
            </template>
          </ElTableColumn>
        </AppBusinessTable>
        <p v-else class="archive-empty">{{ tr('ui.equipment.text0147') }}</p>
      </section>
      <section class="archive-section" data-equipment-section="children">
        <h2>{{ tr('ui.equipment.text0148') }}</h2>
        <AppBusinessTable
          v-if="equipment.children?.length"
          :rows="equipment.children"
          :columns="childColumns"
          :pagination="false"
          :fill="false"
          :framed="false"
        >
          <template #name="{ row }"
            >{{ row.name
            }}<small v-if="row.legacy" class="archive-legacy">{{
              tr('ui.equipment.text0164')
            }}</small></template
          >
        </AppBusinessTable>
        <p v-else class="archive-empty">{{ tr('ui.equipment.text0152') }}</p>
      </section>
      <section class="archive-section" data-equipment-section="relatedSpares">
        <h2>{{ tr('ui.equipment.text0153') }}</h2>
        <AppBusinessTable
          v-if="equipment.relatedSpares?.length"
          :rows="equipment.relatedSpares"
          :columns="bomColumns"
          :pagination="false"
          :fill="false"
          :framed="false"
        >
          <template #name="{ row }"
            >{{ row.name
            }}<small v-if="row.legacy" class="archive-legacy">{{
              tr('ui.equipment.text0164')
            }}</small></template
          >
        </AppBusinessTable>
        <p v-else class="archive-empty">{{ tr('ui.equipment.text0156') }}</p>
      </section>
    </div>

    <BusinessFields
      :model-value="equipment"
      object="equipment"
      :category-id="equipment.categoryId"
      readonly
    />
  </div>
</template>

<style scoped>
.equipment-basic-info {
  --archive-qr-width: 114px;
  --archive-column-gap: 24px;
  container-type: inline-size;
  display: grid;
  gap: 8px;
  min-width: 0;
}
.archive-surface {
  min-width: 0;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: 6px;
}
.archive-section {
  padding: 14px 16px;
}
.archive-section + .archive-section {
  border-top: 1px solid var(--line);
}
.archive-section h2 {
  margin: 0 0 12px;
  font-size: 14px;
  font-weight: 600;
}
.archive-profile {
  display: grid;
  grid-template-columns: minmax(0, 1fr) var(--archive-qr-width);
  align-items: start;
  gap: var(--archive-column-gap);
}
.archive-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  align-content: start;
  gap: 10px var(--archive-column-gap);
  min-width: 0;
  max-width: calc(100% - var(--archive-qr-width) - var(--archive-column-gap));
  margin: 0;
  line-height: 20px;
}
.archive-profile > .archive-grid {
  max-width: none;
}
.archive-field {
  display: grid;
  grid-template-columns: minmax(80px, 96px) minmax(0, 1fr);
  gap: 8px;
  min-width: 0;
}
.archive-field[data-field='functionLocation'] {
  grid-column: 1 / -1;
}
.archive-field dt,
.archive-empty,
.archive-legacy {
  color: var(--text-secondary);
}
.archive-field dd {
  min-width: 0;
  margin: 0;
  overflow-wrap: anywhere;
  white-space: pre-wrap;
}
.archive-notes {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.archive-qrcode {
  display: grid;
  justify-items: center;
  gap: 6px;
  margin: 0;
  padding-inline-start: 16px;
  border-inline-start: 1px solid var(--line);
  color: var(--text-secondary);
  font-size: 12px;
}
.archive-qrcode :deep(.el-image) {
  display: grid;
  place-items: center;
  width: 96px;
  height: 96px;
}
.archive-section > p {
  margin: 0;
}
.archive-download {
  color: var(--brand);
}
.archive-legacy {
  margin-inline-start: 4px;
}
@container (max-width: 1020px) {
  .archive-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .archive-notes {
    grid-template-columns: minmax(0, 1fr);
  }
}
@container (max-width: 600px) {
  .archive-grid {
    grid-template-columns: minmax(0, 1fr);
    max-width: none;
  }
  .archive-profile {
    grid-template-columns: minmax(0, 1fr);
  }
  .archive-qrcode {
    justify-self: start;
    padding-inline-start: 0;
    border-inline-start: 0;
  }
}
</style>
