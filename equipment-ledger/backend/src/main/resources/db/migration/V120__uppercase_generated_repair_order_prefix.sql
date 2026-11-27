-- 仅转换旧自动编号的前缀。原月份和流水号仍对应同一工单。
UPDATE eam_repair_order
SET order_no = CONCAT('WX-', SUBSTRING(order_no, 4))
WHERE REGEXP_LIKE(order_no, '^wx-[0-9]{6}-[0-9]{4,}$', 'c');
