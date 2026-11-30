package com.windasoft.eam.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.repository.experience.HomeTemplateVersionRepository;
import com.windasoft.eam.repository.inspection.InspectionDefinitionStorage;
import com.windasoft.eam.repository.maintenance.MaintenanceTypeRepository;
import com.windasoft.eam.scheduler.experience.RepairPlanScheduler;
import com.windasoft.eam.scheduler.inspection.InspectionScheduler;
import com.windasoft.eam.scheduler.inventory.InventoryReservationCleanup;
import com.windasoft.eam.scheduler.knowledge.KnowledgeScheduler;
import com.windasoft.eam.scheduler.maintenance.MaintenanceScheduler;
import com.windasoft.eam.scheduler.system.NotificationScheduler;
import com.windasoft.eam.service.experience.HomeService;
import com.windasoft.eam.service.inspection.InspectionService;
import com.windasoft.eam.service.maintenance.MaintenanceService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "EAM_IDEA_QUALITY_TEST_URL", matches = ".+")
class InspectionQualityMySqlIT {
  private static final long TENANT = 992930001L;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry properties) {
    String url = System.getenv("EAM_IDEA_QUALITY_TEST_URL");
    if (url == null
        || !url.matches(
            "jdbc:mysql://127\\.0\\.0\\.1:(3308/eam_idea_quality_test_20261030|3306/eam_engineering_test)(\\?.*)?")) {
      throw new IllegalStateException("仅允许连接明确隔离的质量检查数据库");
    }
    properties.add("spring.datasource.url", () -> url);
    properties.add(
        "spring.datasource.username",
        () -> System.getenv().getOrDefault("EAM_ENGINEERING_DB_USER", "root"));
    properties.add(
        "spring.datasource.password",
        () -> System.getenv().getOrDefault("EAM_ENGINEERING_DB_PASSWORD", ""));
    properties.add(
        "eam.notification.secret-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
  }

  @MockitoBean AuthContext auth;
  @MockitoBean PermissionService permissions;
  @MockitoBean NotificationScheduler notificationScheduler;
  @MockitoBean InspectionScheduler inspectionScheduler;
  @MockitoBean MaintenanceScheduler maintenanceScheduler;
  @MockitoBean InventoryReservationCleanup reservationCleanup;
  @MockitoBean RepairPlanScheduler repairScheduler;
  @MockitoBean KnowledgeScheduler knowledgeScheduler;
  @MockitoSpyBean HomeTemplateVersionRepository homeRepository;
  @MockitoSpyBean MaintenanceTypeRepository maintenanceRepository;
  @MockitoSpyBean InspectionDefinitionStorage inspectionDefinitionStorage;
  @Autowired HomeService home;
  @Autowired MaintenanceService maintenance;
  @Autowired InspectionService inspection;
  @Autowired JdbcTemplate db;

  @BeforeEach
  void identity() {
    when(auth.tenantId()).thenReturn(TENANT);
    when(auth.userId()).thenReturn(992930002L);
    assertEquals(0L, count("eam_home_template"));
  }

  @AfterEach
  void cleanup() {
    // 测试没有外围事务，以便真实验证业务入口提交和回滚；只清理本用例专属租户。
    db.update(
        "DELETE FROM eam_inspection_type WHERE tenant_id=? AND code=?", TENANT, "IT-QA-ROLLBACK");
    for (String table :
        List.of(
            "eam_home_template_version_role",
            "eam_home_template_role",
            "eam_home_template_version",
            "eam_home_template")) {
      db.update("DELETE FROM " + table + " WHERE tenant_id=?", TENANT);
    }
  }

  private long count(String table) {
    return db.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE tenant_id=?", Long.class, TENANT);
  }

  @Test
  void templateInitializationRollsBackHeaderWhenVersionFails() {
    doThrow(new IllegalStateException("模拟版本保存失败")).when(homeRepository).insert(any());
    assertThrows(IllegalStateException.class, home::templates);
    assertEquals(0L, count("eam_home_template"));
    assertEquals(0L, count("eam_home_template_version"));
    assertEquals(0L, count("eam_home_template_role"));
  }

  @Test
  void templatesRemainIdempotentAndPermissionDenialCannotSeed() {
    var denied = new ResponseStatusException(HttpStatus.FORBIDDEN);
    doThrow(denied).when(permissions).require("homeTemplate", PermissionAction.VIEW);
    assertThrows(ResponseStatusException.class, home::templates);
    assertEquals(0L, count("eam_home_template"));
    Mockito.doNothing().when(permissions).require("homeTemplate", PermissionAction.VIEW);
    var first = home.templates();
    long templates = count("eam_home_template");
    assertTrue(templates > 0);
    assertEquals(first.size(), home.templates().size());
    assertEquals(templates, count("eam_home_template"));
  }

  @Test
  void inspectionDefinitionSaveRollsBackWhenLaterWorkFails() {
    doAnswer(
            call -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              call.callRealMethod();
              throw new IllegalStateException("模拟定义保存后的步骤失败");
            })
        .when(inspectionDefinitionStorage)
        .insert(anyLong(), eq(TENANT), eq("types"), any(), any(), any(), anyLong(), anyString());

    assertThrows(
        IllegalStateException.class,
        () ->
            inspection.save(
                "types",
                null,
                Map.of(
                    "name",
                    "事务回滚测试类型",
                    "code",
                    "IT-QA-ROLLBACK",
                    "sortOrder",
                    1,
                    "period",
                    1,
                    "unit",
                    "日",
                    "enabled",
                    true)));

    assertEquals(
        0L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_inspection_type WHERE tenant_id=? AND code=?",
            Long.class,
            TENANT,
            "IT-QA-ROLLBACK"));
  }

  @Test
  void maintenanceExportPreservesPermissionsAndUsesReadOnlyTransaction() {
    doAnswer(
            call -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
              return call.callRealMethod();
            })
        .when(maintenanceRepository)
        .list(TENANT);
    assertEquals(List.of(), maintenance.exportRows("types"));
    Mockito.verify(permissions).require("maintenanceStandard", PermissionAction.EXPORT);
    Mockito.verify(permissions).require("maintenanceStandard", PermissionAction.VIEW);
  }
}
