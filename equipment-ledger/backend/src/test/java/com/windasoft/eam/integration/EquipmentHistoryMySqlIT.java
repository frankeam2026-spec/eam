package com.windasoft.eam.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Range;
import com.windasoft.eam.dto.system.PermissionScope;
import com.windasoft.eam.entity.system.SystemUser;
import com.windasoft.eam.repository.equipment.EquipmentHistoryRepository;
import com.windasoft.eam.repository.repair.RepairQueryRepository;
import com.windasoft.eam.repository.repair.RepairQueryRepository.EquipmentArchiveScope;
import com.windasoft.eam.service.equipment.EquipmentQueryService;
import com.windasoft.eam.service.system.SystemExecution;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

/** 验证设备历史事件的 MyBatis-Plus 映射、租户隔离与稳定排序。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfEnvironmentVariable(named = "EAM_ENGINEERING_DB_URL", matches = ".+")
@Transactional
class EquipmentHistoryMySqlIT {
  @Autowired org.mybatis.spring.SqlSessionTemplate sqlSession;
  @DynamicPropertySource
  static void database(DynamicPropertyRegistry properties) {
    String url = System.getenv("EAM_ENGINEERING_DB_URL");
    if (url == null || !url.matches(
        "jdbc:mysql://(127\\.0\\.0\\.1|localhost)(:[0-9]+)?/eam_engineering_test(\\?.*)?")) {
      throw new IllegalStateException("只允许连接隔离的 eam_engineering_test 数据库");
    }
    properties.add("spring.datasource.url", () -> url);
    properties.add("spring.datasource.username",
        () -> System.getenv().getOrDefault("EAM_ENGINEERING_DB_USER", "eam"));
    properties.add("spring.datasource.password",
        () -> System.getenv().getOrDefault("EAM_ENGINEERING_DB_PASSWORD", ""));
  }

  @Autowired JdbcTemplate db;
  @Autowired EquipmentHistoryRepository history;
  @Autowired EquipmentQueryService equipment;
  @Autowired RepairQueryRepository repairs;

  @Test
  void mapsExistingHistoryColumnsAndKeepsTenantScopeAndTieBreak() {
    long equipmentId = 994700001L;
    db.update("INSERT INTO eam_equipment(id,tenant_id,equipment_code,name,category,company,department,"
        + "company_org_id,department_org_id,purchase_date,acquired_at,created_at,acquired_amount)"
        + " VALUES(?,10001,'QA-HISTORY-001','测试历史设备','测试类别','测试公司','测试部门',"
        + "71002,71003,'2026-10-04','2025-01-01','2026-10-01 00:00:00',0)", equipmentId);
    var moment = Timestamp.valueOf("2026-10-31 10:30:00");
    db.update("INSERT INTO eam_equipment_history(id,tenant_id,equipment_id,record_type,record_no,"
        + "occurred_at,description,operator_name,status,result)"
        + " VALUES(?,10001,?,'MAINTENANCE','QA-1',?,'维护记录','张三','完成','已处理')",
        994710001L, equipmentId, moment);
    db.update("INSERT INTO eam_equipment_history(id,tenant_id,equipment_id,record_type,record_no,"
        + "occurred_at,description,operator_name,status,result)"
        + " VALUES(?,10001,?,'INSPECTION','QA-2',?,'巡检记录','李四','完成','正常')",
        994710002L, equipmentId, moment);
    db.update("INSERT INTO eam_equipment_history(id,tenant_id,equipment_id,record_type,record_no,"
        + "occurred_at) VALUES(?,10002,?,'MAINTENANCE','QA-OTHER',?)",
        994710003L, equipmentId, moment);

    var rows = history.list(10001L, equipmentId);
    assertEquals(2, rows.size());
    assertEquals("QA-2", rows.getFirst().getRecordNo());
    assertEquals("李四", rows.getFirst().getOperatorName());
    assertEquals("QA-1", rows.get(1).getRecordNo());
    assertEquals("已处理", rows.get(1).getResult());
    assertEquals(moment, rows.getFirst().getOccurredAt());
    assertTrue(history.list(10003L, equipmentId).isEmpty());
  }

  @Test
  void repairDistributionsAndPagesShareAuthorizedEquipmentAndReportDates() {
    db.update("""
        INSERT INTO eam_equipment (id,tenant_id,equipment_code,name,category,company,department,company_org_id,department_org_id)
        VALUES (994700002,10001,'QA-HISTORY-REPAIR','测试设备','测试类别','测试公司','测试部门',71002,71003)
        """);
    db.update("""
        INSERT INTO eam_repair_order (id,tenant_id,order_no,equipment_id,equipment_code,equipment_name,
          reported_at,accepted_at,fault_type_id,fault_type,fault_cause_id,fault_cause,
          description,reporter,assignee_user_id,department_org_id,status,deleted)
        VALUES
          (994711001,10001,'QA-RH-1',994700002,'OLD-CODE','测试设备','2020-07-18','2020-07-20',501,'机械',601,'磨损','','',73001,71003,'已完成',0),
          (994711002,10001,'QA-RH-2',NULL,'QA-HISTORY-REPAIR','测试设备','2020-07-18 23:59:59.999',NULL,501,'机械',NULL,'','','',73001,71003,'已完成',0),
          (994711003,10001,'QA-RH-3',994700002,'QA-HISTORY-REPAIR','测试设备','2020-07-18',NULL,NULL,'旧类型',NULL,'草稿原因','','',73002,71007,'处理中',0),
          (994711004,10001,'QA-RH-4',994700002,'QA-HISTORY-REPAIR','测试设备','2020-07-18',NULL,502,'电气',NULL,'','','',73002,71007,'已撤销',0),
          (994711005,10001,'QA-RH-5',994700002,'QA-HISTORY-REPAIR','测试设备','2020-07-19',NULL,502,'电气',NULL,'','','',73001,71003,'处理中',0),
          (994711006,10002,'QA-RH-6',994700002,'QA-HISTORY-REPAIR','测试设备','2020-07-18',NULL,502,'电气',NULL,'','','',73001,71003,'处理中',0),
          (994711007,10001,'QA-RH-7',994700003,'QA-HISTORY-REPAIR','测试设备','2020-07-18',NULL,502,'电气',NULL,'','','',73001,71003,'处理中',0),
          (994711008,10001,'QA-RH-8',994700002,'QA-HISTORY-REPAIR','测试设备','2020-07-18',NULL,502,'电气',NULL,'','','',73001,71003,'处理中',1)
        """);
    var user = new SystemUser();
    user.setId(73001L);
    user.setTenantId(10001L);
    user.setOrgId(71003L);
    user.setStatus(1);
    user.setDeleted(0);
    var day = LocalDate.of(2020, 7, 18);
    SystemExecution.run(user, () -> {
      var first = equipment.repairHistory(994700002L, Range.CUSTOM, day, day, 1, 2);
      var second = equipment.repairHistory(994700002L, Range.CUSTOM, day, day, 2, 2);
      assertEquals(4L, first.page().total());
      assertEquals(List.of("994711002", "994711004"), first.data().stream().map(row -> row.id()).toList());
      assertEquals(List.of("994711003", "994711001"), second.data().stream().map(row -> row.id()).toList());
      assertEquals(Map.of("501", 2L), first.faultTypes().stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      assertEquals(Map.of("601", 1L, "__empty__", 1L), first.faultCauses().stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      assertEquals(first.faultTypes(), second.faultTypes());
      assertEquals(first.faultCauses(), second.faultCauses());
      assertEquals(first.reliability(), second.reliability());
      assertEquals(null, first.reliability().mttrHours());
      assertEquals(null, first.reliability().mtbfHours());
      assertEquals("reportedAt", first.period().timeField());
      var limited = new EquipmentArchiveScope(10001L, 73001L, 994700002L,
          "QA-HISTORY-REPAIR", new PermissionScope(false, null, Set.of(), false), first.period());
      assertEquals(2L, repairs.equipmentArchivePage(limited, 1, 20).getTotal());
      assertEquals(1, repairs.equipmentFaultDistribution(limited, false).size());
      assertTrue(equipment.historyWithoutRepairs(994700002L).repairs().isEmpty());
      // 待验收无accepted_at也应同时进入两个分布；处理中曾保存的分类原先不计入。
      db.update("UPDATE eam_repair_order SET status='待验收' WHERE id=994711003");
      // 测试夹具绕过Mapper修改状态后，清空当前事务MyBatis一级缓存再核对同条件查询。
      sqlSession.clearCache();
      var all = new EquipmentArchiveScope(10001L, 73001L, 994700002L,
          "QA-HISTORY-REPAIR", new PermissionScope(true, null, Set.of(), false), first.period());
      assertEquals(Map.of("501", 2L, "__unclassified__", 1L), repairs.equipmentFaultDistribution(all, false).stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      assertEquals(Map.of("601", 1L, "__empty__", 1L, "__unclassified__", 1L), repairs.equipmentFaultDistribution(all, true).stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      // 不可见部门的待验收单仍不能借统计接口泄漏分类。
      assertEquals(Map.of("501", 2L), repairs.equipmentFaultDistribution(limited, false).stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      assertEquals(Map.of("601", 1L, "__empty__", 1L), repairs.equipmentFaultDistribution(limited, true).stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      assertThrows(IllegalArgumentException.class,
          () -> equipment.repairHistory(994700002L, Range.CUSTOM, day.plusDays(1), day, 1, 20));
      return null;
    });
  }
  @Test
  void reliabilityUsesSolvedTimesAdjacentReportsAndFullAuthorizedRange() {
    db.update("""
        INSERT INTO eam_equipment (id,tenant_id,equipment_code,name,category,company,department,company_org_id,department_org_id)
        VALUES (994700012,10001,'QA-METRICS','指标设备','测试类别','测试公司','测试部门',71002,71003)
        """);
    String insert = """
        INSERT INTO eam_repair_order(id,tenant_id,equipment_id,order_no,equipment_code,equipment_name,
          reported_at,completed_at,status,description,reporter,assignee_user_id,department_org_id,deleted,fault_type)
        VALUES(?, ?, ?, ?, 'QA-METRICS','指标设备',?, ?, ?, '', '历史报修人', ?,71003,?,'')
        """;
    String[][] times = {
        {"00:00:00", "02:00:00", "已完成"},
        {"05:00:00", "06:00:00", "待验收"},
        {"08:00:00", "09:00:00", "处理中"}, // 打回后遗留结束时间不计MTTR，也不能作为恢复时点。
        {"10:00:00", "11:00:00", "已完成"},
        {"10:30:00", "11:30:00", "待验收"}, // 重叠区间不产生负MTBF。
        {"14:00:00", "15:00:00", "待验收"},
        {"12:00:00", "13:00:00", "已撤销"}
    };
    for (int i = 0; i < times.length; i++) {
      db.update(insert, 994712001L + i, 10001, 994700012L, "QA-METRIC-" + i,
          "2020-07-01 " + times[i][0], "2020-07-01 " + times[i][1], times[i][2], 73001, 0);
    }
    // 越权、跨租户、软删除和其他设备记录不能改变聚合或相邻关系。
    db.update(insert, 994712020L, 10001, 994700012L, "QA-METRIC-HIDDEN", "2020-07-01 03:00:00", "2020-07-01 04:00:00", "已完成", 73002, 0);
    db.update(insert, 994712021L, 10002, 994700012L, "QA-METRIC-TENANT", "2020-07-01 03:00:00", "2020-07-01 04:00:00", "已完成", 73001, 0);
    db.update(insert, 994712022L, 10001, 994700012L, "QA-METRIC-DELETED", "2020-07-01 03:00:00", "2020-07-01 04:00:00", "已完成", 73001, 1);
    db.update(insert, 994712023L, 10001, 994700013L, "QA-METRIC-OTHER", "2020-07-01 03:00:00", "2020-07-01 04:00:00", "已完成", 73001, 0);
    var day = LocalDate.of(2020, 7, 1);
    var scope = new EquipmentArchiveScope(10001, 73001, 994700012L, "QA-METRICS",
        new PermissionScope(false, null, Set.of(), false),
        new com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Period(Range.CUSTOM, day, day, "reportedAt"));
    var totals = repairs.equipmentReliability(scope);
    assertEquals(5, totals.repairSamples());
    assertEquals(0, new java.math.BigDecimal("21600").compareTo(totals.repairSeconds()));
    assertEquals(3, totals.intervalSamples());
    assertEquals(0, new java.math.BigDecimal("27000").compareTo(totals.intervalSeconds()));
    assertEquals(7, repairs.equipmentArchivePage(scope, 1, 1).getTotal());
    var empty = repairs.equipmentReliability(new EquipmentArchiveScope(10001, 73001, 994700012L,
        "QA-METRICS", scope.repair(), new com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Period(
            Range.CUSTOM, day.plusDays(1), day.plusDays(1), "reportedAt")));
    assertEquals(0, empty.repairSamples());
    assertEquals(0, empty.intervalSamples());
    var user = new SystemUser();
    user.setId(73001L);
    user.setTenantId(10001L);
    user.setOrgId(71003L);
    user.setStatus(1);
    user.setDeleted(0);
    SystemExecution.run(user, () -> {
      // 部门授权可见额外一单；服务小时换算须使用其完整授权样本，而非当前一条分页。
      var first = equipment.repairHistory(994700012L, Range.CUSTOM, day, day, 1, 1);
      var second = equipment.repairHistory(994700012L, Range.CUSTOM, day, day, 2, 1);
      assertEquals("1.17", first.reliability().mttrHours());
      assertEquals("1.63", first.reliability().mtbfHours());
      assertEquals(6, first.reliability().mttrSamples());
      assertEquals(4, first.reliability().mtbfSamples());
      assertEquals(first.reliability(), second.reliability());
      var details = equipment.repairHistory(994700012L, Range.CUSTOM, day, day, 1, 20).data();
      var completed = details.stream().filter(row -> row.id().equals("994712001")).findFirst().orElseThrow();
      assertEquals("历史报修人", completed.reporter());
      assertEquals("2020-07-01T00:00", completed.time());
      assertEquals("2020-07-01T02:00", completed.resolvedAt());
      var pending = details.stream().filter(row -> row.id().equals("994712002")).findFirst().orElseThrow();
      assertEquals("2020-07-01T06:00", pending.resolvedAt());
      var reopened = details.stream().filter(row -> row.id().equals("994712003")).findFirst().orElseThrow();
      assertEquals(null, reopened.resolvedAt());
      var cancelled = details.stream().filter(row -> row.id().equals("994712007")).findFirst().orElseThrow();
      assertEquals(null, cancelled.resolvedAt());
      var none = equipment.repairHistory(994700012L, Range.CUSTOM, day.plusDays(1), day.plusDays(1), 1, 20);
      assertEquals(null, none.reliability().mttrHours());
      assertEquals(null, none.reliability().mtbfHours());
      return null;
    });
  }

}
