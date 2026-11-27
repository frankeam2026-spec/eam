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
          (994711002,10001,'QA-RH-2',NULL,'QA-HISTORY-REPAIR','测试设备','2020-07-18 23:59:59.999','2020-07-20',501,'机械',NULL,'','','',73001,71003,'已完成',0),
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
      assertEquals(Map.of("501", 2L, "__unclassified__", 1L), first.faultTypes().stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      assertEquals(Map.of("601", 1L, "__empty__", 1L), first.faultCauses().stream()
          .collect(Collectors.toMap(bucket -> bucket.key(), bucket -> bucket.count())));
      assertEquals(first.faultTypes(), second.faultTypes());
      assertEquals(first.faultCauses(), second.faultCauses());
      assertEquals("reportedAt", first.period().timeField());
      var limited = new EquipmentArchiveScope(10001L, 73001L, 994700002L,
          "QA-HISTORY-REPAIR", new PermissionScope(false, null, Set.of(), false), first.period());
      assertEquals(2L, repairs.equipmentArchivePage(limited, 1, 20).getTotal());
      assertEquals(1, repairs.equipmentFaultDistribution(limited, false).size());
      assertTrue(equipment.historyWithoutRepairs(994700002L).repairs().isEmpty());
      assertThrows(IllegalArgumentException.class,
          () -> equipment.repairHistory(994700002L, Range.CUSTOM, day.plusDays(1), day, 1, 20));
      return null;
    });
  }
}
