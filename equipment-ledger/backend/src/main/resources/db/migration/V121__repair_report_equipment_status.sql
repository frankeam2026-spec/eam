-- 报修时选择的健康状态快照；历史工单无法推断当时状态，保留 NULL，不以当前台账回填。
ALTER TABLE eam_repair_order ADD COLUMN equipment_status VARCHAR(24) NULL;
