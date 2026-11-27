import { AnomalyStatus, InspectionTaskStatus, RepairOrderStatus } from '../statusCodes';

/** Task lifecycle colors are semantic and remain unchanged by the user's theme. */
export const TASK_STATUS_PALETTE = {
  waiting: { color: '#a67c00', background: '#fff8d6' },
  active: { color: '#c66a00', background: '#fff1d6' },
  review: { color: '#205cf5', background: '#eaf1ff' },
  complete: { color: '#11934a', background: '#e8faf0' },
  danger: { color: '#e33535', background: '#ffe8e8' },
  neutral: { color: '#606b7b', background: '#f1f3f5' },
} as const;
export type TaskStatusTone = keyof typeof TASK_STATUS_PALETTE;

const statusGroups: Record<TaskStatusTone, readonly string[]> = {
  waiting: [RepairOrderStatus.PENDING_DISPATCH, RepairOrderStatus.PENDING_CLAIM, InspectionTaskStatus.PENDING, AnomalyStatus.PENDING, '已安排'],
  active: [RepairOrderStatus.PROCESSING, InspectionTaskStatus.IN_PROGRESS],
  review: [RepairOrderStatus.PENDING_APPROVAL, RepairOrderStatus.PENDING_ACCEPTANCE, InspectionTaskStatus.PENDING_REVIEW],
  complete: [RepairOrderStatus.COMPLETED, InspectionTaskStatus.REVIEWED, AnomalyStatus.RESOLVED],
  danger: ['故障', InspectionTaskStatus.REVIEW_REJECTED, InspectionTaskStatus.EXPIRED, '已超期'],
  neutral: [
    InspectionTaskStatus.NOT_STARTED, InspectionTaskStatus.SUSPENDED, '已挂起',
    AnomalyStatus.LEGACY_CANCELLED, RepairOrderStatus.CANCELLED, InspectionTaskStatus.CANCELLED,
    InspectionTaskStatus.EXPIRED_CANCELLED, InspectionTaskStatus.EXEMPT,
  ],
};
const statusTones = new Map<string, TaskStatusTone>(
  Object.entries(statusGroups).flatMap(([tone, statuses]) =>
    statuses.map((status) => [status, tone as TaskStatusTone] as const),
  ),
);
export function taskStatusStyle(status: string) {
  return TASK_STATUS_PALETTE[statusTones.get(status) || 'neutral'];
}
