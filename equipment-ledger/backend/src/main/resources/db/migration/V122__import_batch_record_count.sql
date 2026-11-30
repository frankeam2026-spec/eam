-- Excel行数与业务对象数分开；设备旧批次的对象数等于行数，新标准批次按编号分组。
ALTER TABLE eam_import_batch ADD COLUMN record_count INT NULL COMMENT '待新增业务对象数，与项目行数分开';
