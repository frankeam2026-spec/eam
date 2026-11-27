/** 业务状态沿用接口编码，界面通过语言包显示。相同文案的不同领域各自定义。 */
export const ActivationStatus = {
  ENABLED: '启用',
  DISABLED: '停用',
} as const;
export type ActivationStatus = (typeof ActivationStatus)[keyof typeof ActivationStatus];

export const RepairOrderStatus = {
  PENDING_APPROVAL: '审批中',
  PENDING_SUBMISSION: '待提交',
  PENDING_DISPATCH: '待派工',
  PENDING_CLAIM: '待接单',
  PROCESSING: '处理中',
  SUSPENDED: '挂起',
  PENDING_ACCEPTANCE: '待验收',
  COMPLETED: '已完成',
  CANCELLED: '已撤销',
} as const;
export type RepairOrderStatus = (typeof RepairOrderStatus)[keyof typeof RepairOrderStatus];

export const RepairApprovalGate = {
  REQUIRED: 'REQUIRED',
} as const;

export const LegacyRepairMaterialStatus = {
  PENDING_ISSUE: '待出库',
} as const;

export const InspectionTaskStatus = {
  NOT_STARTED: '未开始',
  PENDING: '待执行',
  EXPIRED: '已过期',
  IN_PROGRESS: '执行中',
  SUSPENDED: '挂起',
  PENDING_REVIEW: '待审核',
  REVIEW_REJECTED: '审核不通过',
  REVIEWED: '已审核',
  COMPLETED: '已完成',
  CANCELLED: '已作废',
  EXPIRED_CANCELLED: '过期作废',
  EXEMPT: '已免检',
} as const;

export const MaintenanceTaskStatus = {
  PENDING: '待执行',
  IN_PROGRESS: '执行中',
  PENDING_ACCEPTANCE: '待验收',
  SUSPENDED: '挂起',
  COMPLETED: '已完成',
  CANCELLED: '已作废',
  EXPIRED_CANCELLED: '过期作废',
} as const;

export const InventoryReceiptStatus = {
  DRAFT: '草稿',
  RECEIVED: '已入库',
} as const;

export const InventoryOperationStatus = {
  DRAFT: '草稿',
  IN_TRANSIT: '在途',
  COMPLETED: '已完成',
} as const;

export const InventoryOutboundStatus = {
  DRAFT: '草稿',
  PARTIALLY_ISSUED: '部分出库',
  ISSUED: '已出库',
  REVERSED: '已冲销',
  COMPLETED: '已完成',
} as const;

export const InventoryRequisitionStatus = {
  DRAFT: '草稿',
  PENDING_RESERVATION: '待预留',
  PARTIALLY_RESERVED: '部分预留',
  RESERVED: '已预留',
  PARTIALLY_ISSUED: '部分发料',
  COMPLETED: '已完成',
  CANCELLED: '已取消',
} as const;

export const AnomalyStatus = {
  PENDING: '待处理',
  SCHEDULED: '已安排',
  PROCESSING: '处理中',
  RESOLVED: '已消除',
  VOIDED: '已作废',
  LEGACY_CANCELLED: '已取消',
} as const;

export const RepairPlanStatus = {
  DRAFT: '草稿',
  PENDING_GENERATION: '待生成',
} as const;

export const WorkflowTemplateStatus = {
  PUBLISHED: 'PUBLISHED',
} as const;

export const WorkflowInstanceStatus = {
  RUNNING: 'RUNNING',
  APPROVED: 'APPROVED',
} as const;

export const WorkflowApprovalStatus = {
  PENDING: 'PENDING',
  APPROVED: 'APPROVED',
  REJECTED: 'REJECTED',
} as const;

export const KnowledgeDocumentStatus = {
  PUBLISHED: 'PUBLISHED',
} as const;

export const AssistantTurnStatus = {
  SUCCEEDED: 'SUCCEEDED',
} as const;

export const ImportBatchStatus = {
  VALIDATING: 'VALIDATING',
  READY: 'READY',
  INVALID: 'INVALID',
  IMPORTING: 'IMPORTING',
  SUCCEEDED: 'SUCCEEDED',
  FAILED: 'FAILED',
  EXPIRED: 'EXPIRED',
} as const;
export type ImportBatchStatus = (typeof ImportBatchStatus)[keyof typeof ImportBatchStatus];
