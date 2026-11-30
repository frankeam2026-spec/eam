package com.windasoft.eam.service.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.windasoft.eam.common.ApiExceptionHandler;
import com.windasoft.eam.common.MessageContext;
import com.windasoft.eam.common.NotificationMessages;
import com.windasoft.eam.controller.maintenance.MaintenanceController;
import com.windasoft.eam.controller.maintenance.MaintenancePlanController;
import com.windasoft.eam.controller.maintenance.MaintenanceStandardController;
import com.windasoft.eam.controller.maintenance.MaintenanceTaskController;
import com.windasoft.eam.controller.maintenance.MaintenanceTypeController;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.common.ListQuery;
import com.windasoft.eam.dto.knowledge.AiBusinessPlan;
import com.windasoft.eam.dto.maintenance.MaintenanceAssistantRequest;
import com.windasoft.eam.dto.maintenance.MaintenanceAssistantResult;
import com.windasoft.eam.dto.maintenance.MaintenanceBatchAcceptance;
import com.windasoft.eam.dto.maintenance.MaintenanceExecutionResult;
import com.windasoft.eam.dto.maintenance.MaintenanceLegacyStockOption;
import com.windasoft.eam.dto.maintenance.MaintenanceListContext;
import com.windasoft.eam.dto.maintenance.MaintenanceProjectSelection;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardRequest;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardRow;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardView;
import com.windasoft.eam.dto.maintenance.MaintenanceTaskCommand;
import com.windasoft.eam.dto.maintenance.MaintenanceTaskTarget;
import com.windasoft.eam.dto.maintenance.MaintenanceTypeRequest;
import com.windasoft.eam.dto.maintenance.MaintenanceTypeView;
import com.windasoft.eam.dto.system.PermissionScope;
import com.windasoft.eam.dto.system.UserNameOption;
import com.windasoft.eam.entity.basedata.BaseItem;
import com.windasoft.eam.entity.equipment.Equipment;
import com.windasoft.eam.entity.maintenance.MaintenanceTask;
import com.windasoft.eam.entity.system.SystemUser;
import com.windasoft.eam.repository.common.SqlPredicate;
import com.windasoft.eam.repository.equipment.EquipmentQueryRepository;
import com.windasoft.eam.repository.maintenance.MaintenanceItemSpareRepository;
import com.windasoft.eam.repository.maintenance.MaintenanceListRepository;
import com.windasoft.eam.repository.maintenance.MaintenancePlanDeviceRepository;
import com.windasoft.eam.repository.maintenance.MaintenanceRepository;
import com.windasoft.eam.repository.maintenance.MaintenanceTaskPersonRepository;
import com.windasoft.eam.repository.maintenance.MaintenanceTaskRepository;
import com.windasoft.eam.repository.maintenance.MaintenanceTypeRepository;
import com.windasoft.eam.repository.system.NotificationRepository;
import com.windasoft.eam.scheduler.experience.RepairPlanScheduler;
import com.windasoft.eam.scheduler.inspection.InspectionScheduler;
import com.windasoft.eam.scheduler.inventory.InventoryReservationCleanup;
import com.windasoft.eam.scheduler.knowledge.KnowledgeScheduler;
import com.windasoft.eam.scheduler.maintenance.MaintenanceScheduler;
import com.windasoft.eam.scheduler.system.NotificationScheduler;
import com.windasoft.eam.service.basedata.BaseDataReferenceService;
import com.windasoft.eam.service.business.BusinessValueService;
import com.windasoft.eam.service.knowledge.AiBusinessQueryService;
import com.windasoft.eam.service.planning.PlanningSelectorService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.NotificationPolicyService;
import com.windasoft.eam.service.system.PermissionService;
import com.windasoft.eam.support.ContractTypes;
import com.windasoft.eam.support.MaintenanceDefinitionFixture;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** 真实读写保养与履历数据，固定身份和权限；不启动渠道发送，不使用外围测试事务掩盖回滚。 */
@Import(MaintenanceDefinitionFixture.class)
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "EAM_IDEA_QUALITY_TEST_URL", matches = ".+")
class MaintenanceReferenceMySqlIT {
  private static final long TENANT = 9911126201L;
  private static final long ORG = 9911126211L;
  private static final long USER = 9911126221L;
  private static final long INACTIVE = USER + 1;
  private static final long DELETED = USER + 2;
  private static final long FOREIGN = USER + 3;
  private static final long TASK = 9911126231L;
  private static final long EQUIPMENT = TASK + 1;
  private static final long PLAN = TASK + 2;
  private static final long TYPE = TASK + 3;
  private static final long SCHEDULE = TASK + 4;
  private static final String PDF = "99111262-0000-0000-0000-000000000001";
  private static final String IMAGE = "99111262-0000-0000-0000-000000000002";
  private static final String FOREIGN_FILE = "99111262-0000-0000-0000-000000000003";
  private static final List<String> TABLES =
      List.of(
          "eam_import_batch",
          "eam_notify_message",
          "eam_maintenance_inbox",
          "eam_maintenance_event",
          "eam_equipment_history",
          "eam_maintenance_task",
          "eam_maintenance_plan_device",
          "eam_maintenance_plan",
          "eam_maintenance_standard",
          "eam_maintenance_type",
          "eam_spare_stock",
          "eam_maintenance_file",
          "eam_equipment",
          "eam_base_item",
          "eam_business_schema",
          "eam_sys_user",
          "eam_org_unit",
          "inv_tenant_lock");

  @DynamicPropertySource
  static void database(DynamicPropertyRegistry properties) {
    String url = System.getenv("EAM_IDEA_QUALITY_TEST_URL");
    if (url == null
        || !url.matches(
            "jdbc:mysql://127\\.0\\.0\\.1:(3308/eam_idea_quality_test_20261030|3306/eam_engineering_test)(\\?.*)?")) {
      throw new IllegalStateException("保养引用测试仅允许连接明确隔离的质量检查库");
    }
    properties.add("spring.datasource.url", () -> url);
    properties.add(
        "spring.datasource.username",
        () -> System.getenv().getOrDefault("EAM_ENGINEERING_DB_USER", "root"));
    properties.add(
        "spring.datasource.password",
        () -> System.getenv().getOrDefault("EAM_ENGINEERING_DB_PASSWORD", ""));
  }

  @MockitoBean AuthContext auth;
  @MockitoBean PermissionService permissions;
  @MockitoBean BusinessValueService extensions;
  @MockitoBean MaintenanceScheduler maintenanceScheduler;
  @MockitoBean InspectionScheduler inspectionScheduler;
  @MockitoBean NotificationScheduler notificationScheduler;
  @MockitoBean InventoryReservationCleanup reservationCleanup;
  @MockitoBean RepairPlanScheduler repairScheduler;
  @MockitoBean KnowledgeScheduler knowledgeScheduler;
  @MockitoSpyBean MaintenanceRepository repository;
  @MockitoSpyBean MaintenanceTaskRepository taskWrites;
  @MockitoSpyBean MaintenanceTypeRepository typeFacts;
  @MockitoSpyBean MaintenanceListRepository standardViews;
  @MockitoSpyBean MaintenancePlanDeviceRepository scheduleWrites;
  @MockitoSpyBean MaintenanceItemSpareRepository standardSpares;
  @MockitoSpyBean EquipmentQueryRepository equipmentFacts;
  @MockitoSpyBean NotificationRepository notifications;
  @Autowired PlanningSelectorService selectors;
  @Autowired MaintenanceListService lists;
  @Autowired MaintenanceTypeService typeService;
  @Autowired MaintenanceController maintenanceController;
  @Autowired MaintenanceStandardService standardService;
  @Autowired MaintenanceStandardExcelService standardExcel;
  @Autowired MaintenanceStandardImportService standardImports;
  @Autowired com.windasoft.eam.repository.imports.ImportBatchRepository importBatches;
  @Autowired com.windasoft.eam.service.imports.EquipmentImportService equipmentImports;
  @Autowired MaintenancePlanService planService;
  @Autowired NotificationPolicyService reminderPolicies;
  @Autowired MaintenanceViewAssembler viewAssembler;
  @Autowired AiBusinessQueryService aiQueries;
  @Autowired MaintenanceFileService fileService;
  @Autowired MaintenanceProjectService projects;
  @Autowired MaintenanceGenerationService generation;
  @Autowired MaintenanceTaskJournal journal;
  @Autowired ObjectMapper json;
  @Autowired MaintenanceValidationService validation;
  @Autowired MaintenanceService definitions;
  @Autowired MaintenanceTaskService tasks;
  @Autowired MaintenanceDefinitionFixture definitionStorage;
  @Autowired MaintenanceExecutionService executions;
  @Autowired MaintenanceTaskPersonRepository taskPeople;
  @Autowired JdbcTemplate db;
  @Autowired PlatformTransactionManager transactionManager;
  private boolean ownsFixture;

  @BeforeEach
  void setup() {
    for (String table : TABLES) {
      assertEquals(0L, count(table), table);
    }
    assertEquals(
        0L,
        db.queryForObject(
            "SELECT COUNT(*) FROM sys_number_counter WHERE rule_code IN (?,?)",
            Long.class,
            "maintenance-" + TENANT,
            "maintenance-" + (TENANT + 1)));
    ownsFixture = true;
    when(auth.tenantId()).thenReturn(TENANT);
    when(auth.userId()).thenReturn(USER);
    var current = new SystemUser();
    current.setId(USER);
    current.setDisplayName("验收人");
    when(auth.user()).thenReturn(current);
    when(extensions.read(eq("maintenance_task"), anyLong()))
        .thenReturn(new BusinessValueService.Values(Map.of(), Map.of(), 0));
    var all = new PermissionScope(true, null, Set.of(), false);
    when(permissions.maintenance(any(PermissionAction.class))).thenReturn(all);
    when(permissions.maintenance(anyString(), any(PermissionAction.class))).thenReturn(all);
    for (int i = 0; i < 4; i++) {
      db.update(
          "INSERT INTO eam_org_unit(id,tenant_id,name,code,org_type,status,deleted,parent_id)"
              + " VALUES(?,?,?,?,?,?,?,?)",
          ORG + i,
          i == 3 ? TENANT + 1 : TENANT,
          "归属组织",
          "MAINT-ORG-" + i,
          "公司",
          i == 0 ? 0 : 1,
          i == 2 ? 1 : 0,
          i == 0 || i == 3 ? null : ORG);
    }
    for (int i = 0; i < 4; i++) {
      db.update(
          "INSERT INTO eam_sys_user(id,tenant_id,account,display_name,org_id,status,deleted)"
              + " VALUES(?,?,?,?,?,?,?)",
          USER + i,
          i == 3 ? TENANT + 1 : TENANT,
          "maint-" + i,
          i == 2 ? "历史执行人" : "保养人员",
          ORG + (i == 3 ? 3 : 0),
          i == 1 ? 0 : 1,
          i == 2 ? 1 : 0);
    }
    for (String id : List.of(PDF, IMAGE, FOREIGN_FILE)) {
      db.update(
          "INSERT INTO eam_maintenance_file(id,tenant_id,user_id,name,extension,content_type,size)"
              + " VALUES(?,?,?,?,?,?,1)",
          id,
          id.equals(FOREIGN_FILE) ? TENANT + 1 : TENANT,
          USER,
          "附件",
          id.equals(IMAGE) ? ".JPG" : ".pdf",
          "application/octet-stream");
    }
  }

  @AfterEach
  void cleanup() {
    if (!ownsFixture) {
      return;
    }
    // 仅删除本用例证明为空后创建的两个专属租户；渠道子记录必须先于消息删除。
    db.update(
        "DELETE d FROM eam_notify_delivery d JOIN eam_notify_message m ON m.id=d.message_id WHERE"
            + " m.tenant_id IN (?,?)",
        TENANT,
        TENANT + 1);
    // 生成会写入专属租户的编号规则；与业务夹具一同清理，不能留下测试运行的递增状态。
    db.update(
        "DELETE FROM sys_number_counter WHERE rule_code IN (?,?)",
        "maintenance-" + TENANT,
        "maintenance-" + (TENANT + 1));
    for (String table : TABLES) {
      if (table.equals("eam_org_unit")) {
        db.update(
            "DELETE FROM eam_org_unit WHERE tenant_id=? AND id IN (?,?)", TENANT, ORG + 1, ORG + 2);
      }
      db.update("DELETE FROM " + table + " WHERE tenant_id IN (?,?)", TENANT, TENANT + 1);
    }
  }

  @Test
  void participantValidationPreservesActiveUserAndTenantRules() {
    selects(1, () -> validation.validUsers(List.of(Long.toString(USER)), true));
    validation.validUsers(List.of(), false);
    assertThrows(IllegalArgumentException.class, () -> validation.validUsers(List.of(), true));
    for (long id : List.of(INACTIVE, DELETED, FOREIGN, 1L)) {
      assertThrows(
          IllegalArgumentException.class,
          () -> validation.validUsers(List.of(Long.toString(id)), true));
    }
  }

  @Test
  void attachmentValidationPreservesExistenceImageAndDatabaseCollationRules() {
    selects(1, () -> validation.validAttachments(attachment(PDF), false));
    selects(2, () -> validation.validAttachments(attachment(IMAGE), true));
    assertThrows(
        IllegalArgumentException.class, () -> validation.validAttachments(attachment(PDF), true));
    assertThrows(
        IllegalArgumentException.class,
        () -> validation.validAttachments(attachment(FOREIGN_FILE), false));
    assertThrows(
        IllegalArgumentException.class,
        () -> validation.validAttachments(List.of(Map.of("url", "https://external/file")), false));
  }

  @Test
  void departmentExistenceDoesNotAddStatusOrOrganizationTypeRestrictions() {
    var body = Map.<String, Object>of("name", "标准", "departmentId", Long.toString(ORG));
    var itemsError =
        assertThrows(
            IllegalArgumentException.class, () -> definitions.save("standards", null, body));
    assertEquals(MessageContext.text("server.maintenance.message0023"), itemsError.getMessage());
    for (long org : List.of(ORG + 2, ORG + 3, 1L)) {
      var missing =
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  definitions.save(
                      "standards", null, Map.of("name", "标准", "departmentId", Long.toString(org))));
      assertEquals(MessageContext.text("server.maintenance.message0021"), missing.getMessage());
    }
  }

  @Test
  void historicalNamesIncludeInactiveAndDeletedUsersButNeverOtherTenants() {
    selects(1, () -> assertEquals("历史执行人", tasks.userName(TENANT, DELETED)));
    assertEquals("保养人员", tasks.userName(TENANT, INACTIVE));
    assertEquals("", tasks.userName(TENANT, FOREIGN));
    assertEquals("", tasks.userName(TENANT, null));
  }

  @Test
  void acceptanceWritesOneHistoryAndCapturesNotificationWithinTheSameTransaction() {
    pendingAcceptance();
    Timestamp before = db.queryForObject("SELECT NOW()", Timestamp.class);
    var result = taskAction(TASK, "accept", accept());
    Timestamp after = db.queryForObject("SELECT NOW()", Timestamp.class);
    assertEquals("已完成", result.get("status"));
    var history = db.queryForMap("SELECT * FROM eam_equipment_history WHERE tenant_id=?", TENANT);
    assertEquals(EQUIPMENT, ((Number) history.get("equipment_id")).longValue());
    assertEquals("MAINTENANCE", history.get("record_type"));
    assertEquals("MAINT-REFERENCE", history.get("record_no"));
    assertEquals("保养处理记录", history.get("description"));
    assertEquals("历史执行人", history.get("operator_name"));
    assertEquals("已完成", history.get("status"));
    assertEquals("验收说明", history.get("result"));
    var at =
        db.queryForObject(
            "SELECT occurred_at FROM eam_equipment_history WHERE tenant_id=?",
            Timestamp.class,
            TENANT);
    assertNotNull(at);
    assertTrue(!at.before(before) && !at.after(after));
    assertEquals(1, result.get("rowVersion"));
    assertEquals(1L, count("eam_notify_message"));
    assertEquals(
        3L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_notify_delivery d JOIN eam_notify_message m ON"
                + " m.id=d.message_id WHERE m.tenant_id=?",
            Long.class,
            TENANT));
    assertEquals(1L, count("eam_maintenance_event"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            taskAction(TASK, "accept", Map.of("rowVersion", 1, "decision", "accept", "score", 3)));
    assertEquals(1L, count("eam_equipment_history"));
  }

  @Test
  void laterTaskWriteFailureRollsBackHistoryStateAndNotification() {
    pendingAcceptance();
    doAnswer(
            call -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              call.callRealMethod();
              throw new IllegalStateException("任务保存后失败");
            })
        .when(taskWrites)
        .updateTask(anyString(), any(), anyString(), eq(TENANT), eq(TASK));
    assertThrows(IllegalStateException.class, () -> taskAction(TASK, "accept", accept()));
    assertEquals(
        "待验收",
        db.queryForObject(
            "SELECT status FROM eam_maintenance_task WHERE tenant_id=? AND id=?",
            String.class,
            TENANT,
            TASK));
    assertEquals(0L, count("eam_equipment_history"));
    assertEquals(
        0,
        db.queryForObject(
            "SELECT row_version FROM eam_maintenance_task WHERE tenant_id=? AND id=?",
            Integer.class,
            TENANT,
            TASK));
    assertEquals(0L, count("eam_notify_message"));
    assertEquals(0L, count("eam_maintenance_inbox"));
    assertEquals(0L, count("eam_maintenance_event"));
  }

  @Test
  void journalPreservesMetadataSystemActorAndEventResponse() {
    pendingAcceptance();
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              long before = updates();
              journal.notify(TENANT, TASK, List.of(USER), "保养待执行", "保养设备", true);
              System.out.println("maintenance_notify_updates=" + (updates() - before));
              journal.event(TENANT, TASK, "生成任务", null, "系统", Map.of("计划", "保养计划"));
            });
    var inbox = db.queryForMap("SELECT * FROM eam_maintenance_inbox WHERE tenant_id=?", TENANT);
    assertEquals(NotificationMessages.key("保养待执行"), inbox.get("message_key"));
    assertEquals(
        "保养设备",
        db.queryForObject(
            "SELECT JSON_UNQUOTE(JSON_EXTRACT(message_args,'$.title')) FROM eam_maintenance_inbox"
                + " WHERE tenant_id=?",
            String.class,
            TENANT));
    assertNotNull(inbox.get("created_at"));
    assertEquals(1L, count("eam_notify_message"));
    assertEquals(
        null,
        db.queryForObject(
            "SELECT actor_id FROM eam_maintenance_event WHERE tenant_id=?", Long.class, TENANT));
    var event = json.valueToTree(tasks.task(TASK)).path("events").get(0);
    assertEquals(4, event.size());
    assertEquals("生成任务", event.path("action").asText());
    assertEquals("系统", event.path("actor").asText());
    assertTrue(event.path("time").asText().matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"));
    assertEquals(
        db.queryForObject(
            "SELECT DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') FROM eam_maintenance_event WHERE"
                + " tenant_id=?",
            String.class, TENANT),
        event.path("time").asText());
    assertEquals("保养计划", event.path("details").path("计划").asText());
  }

  @Test
  void inboxCompletionReadAndNoticeLookupKeepTheirDistinctScopes() {
    pendingAcceptance();
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              journal.notify(TENANT, TASK, List.of(USER), "保养待执行", "设备", true);
              journal.notify(TENANT, TASK, List.of(DELETED), "保养已完成", "设备", false);
            });
    long own =
        db.queryForObject(
            "SELECT id FROM eam_maintenance_inbox WHERE tenant_id=? AND user_id=?",
            Long.class,
            TENANT,
            USER);
    long otherUser =
        db.queryForObject(
            "SELECT id FROM eam_maintenance_inbox WHERE tenant_id=? AND user_id=?",
            Long.class,
            TENANT,
            DELETED);
    long foreign = TASK + 500, otherTask = TASK + 501;
    db.update(
        "INSERT INTO eam_maintenance_inbox(id,tenant_id,task_id,user_id,kind,title,is_todo)"
            + " VALUES(?,?,?,?,'保养待执行','隔离',1),(?,?,?,?,'保养待执行','其他任务',1)",
        foreign,
        TENANT + 1,
        TASK,
        USER,
        otherTask,
        TENANT,
        TASK + 1,
        USER);
    definitions.read(otherUser);
    definitions.read(foreign);
    definitions.read(own);
    assertEquals(
        1L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_inbox WHERE id IN (?,?,?) AND read_at IS NOT"
                + " NULL",
            Long.class,
            own,
            otherUser,
            foreign));
    journal.closeTodos(TENANT, TASK);
    assertEquals(
        1,
        db.queryForObject("SELECT done FROM eam_maintenance_inbox WHERE id=?", Integer.class, own));
    assertEquals(
        0L,
        db.queryForObject(
            "SELECT SUM(done) FROM eam_maintenance_inbox WHERE id IN (?,?,?)",
            Long.class,
            otherUser,
            foreign,
            otherTask));
    assertTrue(journal.hasExecutionNotice(TENANT, TASK));
    assertEquals(false, journal.hasExecutionNotice(TENANT, TASK + 2));
  }

  @Test
  void taskDeletionCompletesAllMessagesAndPreservesExistingReadTime() {
    pendingAcceptance();
    db.update(
        "DELETE FROM eam_maintenance_execution WHERE tenant_id=? AND task_id=?", TENANT, TASK);
    db.update(
        "UPDATE eam_maintenance_task SET status='待执行',owner_id=NULL WHERE tenant_id=? AND id=?",
        TENANT,
        TASK);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              journal.notify(TENANT, TASK, List.of(USER), "保养待执行", "设备", true);
              journal.notify(TENANT, TASK, List.of(DELETED), "保养已完成", "设备", false);
            });
    db.update(
        "UPDATE eam_maintenance_inbox SET read_at='2001-01-01 00:00:00' WHERE tenant_id=? AND"
            + " user_id=?",
        TENANT,
        USER);
    var originalReadTime =
        db.queryForObject(
            "SELECT read_at FROM eam_maintenance_inbox WHERE tenant_id=? AND user_id=?",
            Timestamp.class,
            TENANT,
            USER);
    tasks.batchDelete(List.of(new MaintenanceTaskTarget(TASK, 0)));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT deleted FROM eam_maintenance_task WHERE tenant_id=? AND id=?",
            Integer.class,
            TENANT,
            TASK));
    assertEquals(
        2L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_inbox WHERE tenant_id=? AND task_id=? AND done=1"
                + " AND read_at IS NOT NULL",
            Long.class,
            TENANT,
            TASK));
    assertEquals(
        originalReadTime,
        db.queryForObject(
            "SELECT read_at FROM eam_maintenance_inbox WHERE tenant_id=? AND user_id=?",
            Timestamp.class,
            TENANT,
            USER));
  }

  @Test
  void captureFailureRollsBackLegacyMessagePublicMessageAndTask() {
    pendingAcceptance();
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new IllegalStateException("公共通知捕获失败");
            })
        .when(notifications)
        .captureSource(eq("eam_maintenance_inbox"), eq(TENANT), anyLong());
    assertThrows(IllegalStateException.class, () -> taskAction(TASK, "accept", accept()));
    assertEquals(0L, count("eam_maintenance_inbox"));
    assertEquals(0L, count("eam_notify_message"));
    assertEquals(
        "待验收",
        db.queryForObject(
            "SELECT status FROM eam_maintenance_task WHERE tenant_id=? AND id=?",
            String.class,
            TENANT,
            TASK));
  }

  @Test
  void stockChoicesKeepCompanyUnionHttpNumbersAndPagedOmission() throws Exception {
    ContractTypes.assertExplicit(MaintenanceLegacyStockOption.class);
    stocks();
    when(permissions.anyMaintenance(PermissionAction.VIEW)).thenReturn(true);
    stockView("standards", new PermissionScope(false, ORG, Set.of(ORG), false));
    stockView("plans", new PermissionScope(false, ORG + 1, Set.of(), false));
    var mvc =
        MockMvcBuilders.standaloneSetup(maintenanceController)
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    var response =
        mvc.perform(get("/api/v1/maintenance/choices").param("paged", "false"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    var root = json.readTree(response.getContentAsByteArray());
    assertEquals(6, root.size());
    var options = root.path("stocks");
    assertEquals(2, options.size());
    var first = options.get(0);
    assertEquals(5, first.size());
    assertEquals("9007199254741661", first.path("id").asText());
    assertTrue(first.path("id").isTextual());
    assertEquals(" 轴承 ", first.path("name").asText());
    assertEquals(" M-1 ", first.path("model").asText());
    assertEquals("", options.get(1).path("model").asText());
    assertTrue(first.path("quantity").isNumber());
    assertEquals(0, new BigDecimal("0.125").compareTo(first.path("quantity").decimalValue()));
    selects(6, () -> definitions.choices(false));
    selects(
        3,
        () -> assertEquals(0, json.valueToTree(definitions.choices(true)).path("stocks").size()));
    stockView("plans", new PermissionScope(true, null, Set.of(), false));
    assertEquals(3, json.valueToTree(definitions.choices(false)).path("stocks").size());
    stockView("standards", new PermissionScope(false, null, Set.of(), true));
    stockView("plans", new PermissionScope(false, null, Set.of(ORG), false));
    assertEquals(0, json.valueToTree(definitions.choices(false)).path("stocks").size());
  }

  @Test
  void spareRequirementUsesWriteScopeAndPreservesSummaryAndQuantity() {
    stocks();
    definitionStorage.insert(TYPE, TENANT, "types", "STOCK-TYPE", "保养类型", ORG, USER, "{}");
    stockView("standards", new PermissionScope(false, ORG, Set.of(ORG), false));
    when(permissions.maintenance("standards", PermissionAction.CREATE))
        .thenReturn(new PermissionScope(false, ORG + 1, Set.of(ORG), false));
    var denied =
        assertThrows(
            ResponseStatusException.class,
            () -> definitions.save("standards", null, spareStandard(9007199254741661L)));
    assertEquals(403, denied.getStatusCode().value());
    assertEquals(0L, count("eam_maintenance_standard"));
    when(permissions.maintenance("standards", PermissionAction.CREATE))
        .thenReturn(new PermissionScope(false, ORG, Set.of(ORG), false));
    assertThrows(
        IllegalArgumentException.class,
        () -> definitions.save("standards", null, spareStandard(9007199254741663L)));
    var saved = definitions.save("standards", null, spareStandard(9007199254741661L));
    assertEquals(
        "轴承 · M-1 × 1.5", json.valueToTree(saved).path("items").get(0).path("spares").asText());
    assertEquals(
        0,
        new BigDecimal("1.50")
            .compareTo(
                db.queryForObject(
                    "SELECT quantity FROM eam_maintenance_item_spare WHERE tenant_id=?",
                    BigDecimal.class,
                    TENANT)));
    assertEquals(
        0,
        new BigDecimal("0.125")
            .compareTo(
                db.queryForObject(
                    "SELECT quantity FROM eam_spare_stock WHERE id=?",
                    BigDecimal.class,
                    9007199254741661L)));
  }

  @Test
  void ordinaryTextCannotGrantFileDownloadOrReferenceRights() {
    pendingAcceptance();
    db.update("UPDATE eam_maintenance_file SET user_id=? WHERE tenant_id=?", DELETED, TENANT);
    definitionStorage.insert(
        TYPE + 10,
        TENANT,
        "standards",
        "FILE-STANDARD",
        "标准",
        ORG,
        USER,
        jsonText(Map.of("remark", PDF)));
    saveExecution(TENANT, TASK, jsonText(Map.of("description", PDF)));
    assertFalse(lists.hasFile(PDF), "备注和处理说明中的UUID不是附件关联");
    assertEquals(
        403,
        assertThrows(ResponseStatusException.class, () -> fileService.download(PDF))
            .getStatusCode()
            .value());
    assertEquals(
        403,
        assertThrows(
                ResponseStatusException.class,
                () -> validation.validAttachments(attachment(PDF), false))
            .getStatusCode()
            .value());
  }

  @Test
  void referenceValidationRejectsUnownedFileAndMismatchedId() {
    db.update("UPDATE eam_maintenance_file SET user_id=? WHERE id=?", DELETED, PDF);
    assertEquals(
        403,
        assertThrows(
                ResponseStatusException.class,
                () -> validation.validAttachments(attachment(PDF), false))
            .getStatusCode()
            .value());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            validation.validAttachments(
                List.of(Map.of("id", PDF, "url", "/api/v1/maintenance/files/" + IMAGE)), false));
  }

  @Test
  void exactFileRelationsRespectVisibilityAndKeepHistoricalSnapshots() {
    pendingAcceptance();
    db.update("UPDATE eam_maintenance_file SET user_id=? WHERE tenant_id=?", DELETED, TENANT);
    var item =
        Map.of("id", "file-item", "typeId", Long.toString(TYPE), "references", fileReference(PDF));
    definitionStorage.insert(
        TYPE + 10,
        TENANT,
        "standards",
        "FILE-STANDARD",
        "标准",
        ORG,
        USER,
        jsonText(Map.of("items", List.of(item))));
    assertTrue(lists.hasFile(PDF));
    validation.validAttachments(fileReference(PDF), false);
    when(permissions.maintenance("standards", PermissionAction.VIEW))
        .thenReturn(new PermissionScope(false, null, Set.of(), false));
    assertFalse(lists.hasFile(PDF));
    db.update(
        "UPDATE eam_maintenance_task SET snapshot=? WHERE tenant_id=? AND id=?",
        jsonText(Map.of("items", List.of(item))),
        TENANT,
        TASK);
    assertTrue(lists.hasFile(PDF), "任务历史资料不依赖当前标准可见性");
    db.update("DELETE FROM eam_maintenance_standard WHERE tenant_id=?", TENANT);
    assertTrue(lists.hasFile(PDF), "删除标准不能破坏任务历史附件");
    db.update(
        "UPDATE eam_maintenance_task SET snapshot='{}' WHERE tenant_id=? AND id=?", TENANT, TASK);
    for (var result :
        List.of(
            Map.of("attachments", fileReference(PDF)),
            Map.of("acceptance", Map.of("attachments", fileReference(PDF))),
            Map.of("items", List.of(Map.of("id", "image", "images", fileReference(PDF)))))) {
      saveExecution(TENANT, TASK, jsonText(result));
      assertTrue(lists.hasFile(PDF));
    }
    saveExecution(TENANT, TASK, jsonText(Map.of("attachments", fileReference(FOREIGN_FILE))));
    assertThrows(IllegalArgumentException.class, () -> fileService.download(FOREIGN_FILE));
    saveExecution(TENANT, TASK, jsonText(Map.of("attachments", fileReference(PDF))));
    db.update("DELETE FROM eam_maintenance_task_person WHERE tenant_id=?", TENANT);
    when(permissions.maintenance("tasks", PermissionAction.VIEW))
        .thenReturn(new PermissionScope(false, null, Set.of(), false));
    assertFalse(lists.hasFile(PDF), "不能借另一授权范围下载任务文件");
  }

  @Test
  void referenceUsesUrlAuthorityRatherThanForgedIdOrName() {
    pendingAcceptance();
    var forged = Map.of("id", PDF, "url", "/api/v1/maintenance/files/" + IMAGE, "name", PDF);
    saveExecution(TENANT, TASK, jsonText(Map.of("attachments", List.of(forged))));
    assertFalse(lists.hasFile(PDF));
    assertTrue(lists.hasFile(IMAGE));
    db.update(
        "UPDATE eam_maintenance_task SET snapshot=? WHERE tenant_id=? AND id=?",
        jsonText(Map.of("items", List.of(Map.of("references", List.of(forged))))),
        TENANT,
        TASK);
    assertFalse(lists.hasFile(PDF));
    assertTrue(lists.hasFile(IMAGE));
    saveExecution(TENANT, TASK, "{}");
    db.update(
        "UPDATE eam_maintenance_task SET snapshot=? WHERE tenant_id=? AND id=?",
        jsonText(Map.of("items", List.of(Map.of("references", List.of(Map.of("id", PDF)))))),
        TENANT,
        TASK);
    assertTrue(lists.hasFile(PDF), "历史快照仅有ID时仍按明确附件字段匹配");
  }

  @Test
  void projectResolutionReadsOneStandardOnceAndPreservesOrderAndLegacyKeys() {
    ContractTypes.assertExplicit(MaintenanceProjectSelection.class);
    definitionStorage.insert(TYPE, TENANT, "types", "PROJECT-TYPE", "类型", ORG, USER, "{}");
    var items = new ArrayList<Map<String, Object>>();
    var refs = new ArrayList<Map<String, Object>>();
    long standard = TYPE + 10;
    for (int i = 0; i < 100; i++) {
      items.add(Map.of("id", "item-" + i, "typeId", Long.toString(TYPE), "name", "项目" + i));
      refs.add(Map.of("standardId", Long.toString(standard), "itemId", "item-" + (99 - i)));
    }
    definitionStorage.insert(
        standard,
        TENANT,
        "standards",
        "PROJECT-STANDARD",
        "标准",
        ORG,
        USER,
        jsonText(Map.of("items", items)));
    var cycle = Map.<String, Object>of("typeId", Long.toString(TYPE), "projectRefs", refs);
    selects(
        1,
        () -> {
          var resolved = projects.planProjects(cycle, TENANT, new Equipment(), true);
          assertEquals(100, resolved.size());
          assertEquals(standard + ":item-99", resolved.getFirst().get("id"));
          assertEquals(standard + ":item-0", resolved.getLast().get("id"));
        });
    selects(
        2,
        () -> {
          var legacy =
              projects.planProjects(
                  Map.of("standardId", Long.toString(standard), "typeId", Long.toString(TYPE)),
                  TENANT,
                  new Equipment(),
                  true);
          assertEquals("item-0", legacy.getFirst().get("id"));
          assertEquals(100, legacy.size());
        });
    assertThrows(
        ResponseStatusException.class,
        () -> projects.planProjects(cycle, TENANT + 1, new Equipment(), false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            projects.planProjects(
                Map.of("typeId", "999", "projectRefs", refs), TENANT, new Equipment(), false));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            projects.planProjects(
                Map.of(
                    "typeId",
                    Long.toString(TYPE),
                    "projectRefs",
                    List.of(Map.of("standardId", Long.toString(standard), "itemId", "missing"))),
                TENANT,
                new Equipment(),
                false));
    refs.add(refs.getFirst());
    assertEquals(100, projects.planProjects(cycle, TENANT, new Equipment(), true).size());
    when(permissions.maintenance("standards", PermissionAction.VIEW))
        .thenReturn(new PermissionScope(false, null, Set.of(), false));
    assertThrows(
        ResponseStatusException.class,
        () -> projects.planProjects(cycle, TENANT, new Equipment(), true));
  }

  @Test
  void catchUpReusesFactsButKeepsDatesSnapshotsAndIdempotency() throws Exception {
    pendingAcceptance();
    db.update(
        "UPDATE eam_maintenance_task SET due_date=? WHERE tenant_id=? AND id=?",
        LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(10),
        TENANT,
        TASK);
    long standard = TYPE + 10;
    definitionStorage.insert(
        standard,
        TENANT,
        "standards",
        "CATCH-UP",
        "生成标准",
        ORG,
        USER,
        jsonText(
            Map.of(
                "items",
                List.of(
                    Map.of("id", "first", "typeId", Long.toString(TYPE), "name", "项目一"),
                    Map.of("id", "second", "typeId", Long.toString(TYPE), "name", "项目二")))));
    var start = LocalDate.now(ZoneId.of("Asia/Shanghai")).minusDays(2);
    definitionStorage.device(
        false,
        TENANT,
        SCHEDULE,
        PLAN,
        EQUIPMENT,
        TYPE,
        start,
        start,
        0,
        jsonText(
            Map.of(
                "typeId",
                Long.toString(TYPE),
                "period",
                1,
                "unit",
                "日",
                "projectRefs",
                List.of(
                    Map.of("standardId", Long.toString(standard), "itemId", "second"),
                    Map.of("standardId", Long.toString(standard), "itemId", "first")))));
    clearInvocations(repository, equipmentFacts, typeFacts, standardViews);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              long before = selectCount();
              assertEquals(3, generation.generate(TENANT, PLAN));
              long queries = selectCount() - before;
              System.out.println("保养补生成3次、每次2项目：实际Com_select=" + queries);
              // 原23次加每任务2次MP写入探测，过期锁由2次读取减至1次；独立探测约束增量，业务事实仍各查一次。
              assertEquals(28, queries);
            });
    verify(standardViews, times(1)).standard(TENANT, standard);
    verify(equipmentFacts, times(1)).findFacts(TENANT, EQUIPMENT);
    verify(typeFacts, times(1)).find(TENANT, TYPE, false);
    var generated =
        db.queryForList(
            "SELECT due_date,snapshot FROM eam_maintenance_task WHERE tenant_id=? AND id<>? ORDER"
                + " BY due_date",
            TENANT,
            TASK);
    assertEquals(3, generated.size());
    for (int i = 0; i < generated.size(); i++) {
      assertEquals(start.plusDays(i), ((Date) generated.get(i).get("due_date")).toLocalDate());
      var snapshot = json.readTree(generated.get(i).get("snapshot").toString());
      assertEquals(
          standard + ":second",
          json.valueToTree(snapshot).path("items").get(0).path("id").asText());
      assertEquals("保养设备", snapshot.path("equipmentName").asText());
    }
    assertEquals(0, generation.generate(TENANT, PLAN));
    assertEquals(4L, count("eam_maintenance_task"));
  }

  @Test
  void equipmentFactsKeepTenantDeletionNullsAndSingleRead() {
    pendingAcceptance();
    selects(
        1,
        () -> {
          var device = projects.equipment(TENANT, EQUIPMENT);
          assertEquals(EQUIPMENT, device.getId());
          assertEquals("MAINT-EQ", device.getEquipmentCode());
          assertEquals(null, device.getCompanyOrgId());
        });
    assertEquals(0, equipmentFacts.scopedFacts(TENANT, USER, List.of()).size());
    db.update(
        "UPDATE eam_equipment SET company_org_id=?,department_org_id=?,owner_user_id=? WHERE"
            + " tenant_id=? AND id=?",
        ORG,
        ORG + 1,
        USER,
        TENANT,
        EQUIPMENT);
    assertEquals(
        1,
        equipmentFacts
            .scopedFacts(TENANT, USER, List.of(new PermissionScope(false, ORG, Set.of(), false)))
            .size());
    assertEquals(
        1,
        equipmentFacts
            .scopedFacts(
                TENANT, USER, List.of(new PermissionScope(false, null, Set.of(ORG + 1), false)))
            .size());
    assertEquals(
        1,
        equipmentFacts
            .scopedFacts(TENANT, USER, List.of(new PermissionScope(false, null, Set.of(), true)))
            .size());
    assertEquals(
        0,
        equipmentFacts
            .scopedFacts(
                TENANT, DELETED, List.of(new PermissionScope(false, ORG + 99, Set.of(), true)))
            .size());
    assertEquals(
        0,
        equipmentFacts
            .scopedFacts(
                TENANT + 1, USER, List.of(new PermissionScope(true, null, Set.of(), false)))
            .size());
    assertThrows(IllegalArgumentException.class, () -> projects.equipment(TENANT + 1, EQUIPMENT));
    db.update("UPDATE eam_equipment SET deleted=1 WHERE tenant_id=? AND id=?", TENANT, EQUIPMENT);
    assertThrows(IllegalArgumentException.class, () -> projects.equipment(TENANT, EQUIPMENT));
  }

  @Test
  void sharedStandardSelectorKeepsCategoryAncestryAfterRepositoryChange() {
    pendingAcceptance();
    when(permissions.anyMaintenance(PermissionAction.VIEW)).thenReturn(true);
    when(permissions.maintenance(anyString(), eq(PermissionAction.VIEW)))
        .thenReturn(new PermissionScope(true, null, Set.of(), false));
    // 无类别限制的标准仍适用于可选设备；实际Service授权和类别父链SQL均执行。
    definitionStorage.insert(
        TYPE + 10, TENANT, "standards", "SELECT-STANDARD", "选择标准", ORG, USER, "{}");
    var selected = selectors.standards("maintenance", ListQuery.from(Map.of()), EQUIPMENT, null);
    assertEquals(1L, selected.page().total());
    assertEquals(Long.toString(TYPE + 10), selected.data().getFirst().id());
  }

  @Test
  void organizationContextAndChoiceUsersKeepExistingFieldsAndActiveRules() {
    when(permissions.anyMaintenance(PermissionAction.VIEW)).thenReturn(true);
    var choices = json.valueToTree(definitions.choices(false));
    var orgs = choices.path("organizations");
    assertEquals(1, orgs.size());
    assertEquals(Long.toString(ORG + 1), orgs.get(0).path("id").asText());
    assertEquals(Long.toString(ORG), orgs.get(0).path("parentId").asText());
    assertEquals(4, orgs.get(0).size());
    assertEquals("公司", orgs.get(0).path("type").asText());
    var people = choices.path("users");
    assertEquals(1, people.size());
    assertEquals(Long.toString(USER), people.get(0).path("id").asText());
    assertEquals("归属组织", people.get(0).path("department").asText());
    assertEquals(4, people.get(0).size());
    var context = lists.context("standards");
    assertEquals(1, context.organizations().size());
    assertEquals(Long.toString(ORG + 1), context.organizations().getFirst().id());
    ContractTypes.assertExplicit(MaintenanceListContext.class);
    ContractTypes.assertExplicit(UserNameOption.class);
  }

  @Test
  void assistantUsesTheSameVisibilityAndKeepsLegacyResponse() {
    pendingAcceptance();
    for (String domain :
        List.of(MaintenanceAssistantRequest.TASK_DOMAIN, MaintenanceAssistantRequest.PLAN_DOMAIN)) {
      var input = json.valueToTree(Map.of("domain", domain, "operation", "COUNT", "period", "all"));
      var request =
          new MaintenanceAssistantRequest(
              AiBusinessPlan.parse(input), null, 1, 20, LocalDateTime.now(), null, null);
      var answer = (MaintenanceAssistantResult.Count) lists.queryAssistant(request);
      assertEquals(0, BigDecimal.ONE.compareTo(answer.value()));
      assertEquals(1L, answer.total());
      var response = aiQueries.query(input, null, 1, 20);
      assertEquals(0, BigDecimal.ONE.compareTo((BigDecimal) response.get("value")));
      assertEquals(domain, ((AiBusinessPlan) response.get("plan")).domain());
      assertTrue(response.containsKey("conditions"));
      when(auth.tenantId()).thenReturn(TENANT + 1);
      assertEquals(0L, ((MaintenanceAssistantResult.Count) lists.queryAssistant(request)).total());
      when(auth.tenantId()).thenReturn(TENANT);
    }
    var input =
        json.valueToTree(Map.of("domain", "maintenanceTask", "operation", "LIST", "period", "all"));
    var request =
        new MaintenanceAssistantRequest(
            AiBusinessPlan.parse(input), null, 1, 20, LocalDateTime.now(), null, null);
    var table = (MaintenanceAssistantResult.Table) lists.queryAssistant(request);
    assertEquals(1L, table.total());
    assertEquals(Long.toString(TASK), table.data().getFirst().get("id"));
    assertTrue(table.columns().contains("equipmentName"));
    var none = new PermissionScope(false, null, Set.of(), false);
    when(permissions.maintenance("tasks", PermissionAction.VIEW)).thenReturn(none);
    // 原列表允许参与人查看，即使菜单范围为空；不能把AI查询简单收紧为只看公司权限。
    assertEquals(1L, ((MaintenanceAssistantResult.Table) lists.queryAssistant(request)).total());
    db.update("DELETE FROM eam_maintenance_task_person WHERE tenant_id=?", TENANT);
    assertEquals(0L, ((MaintenanceAssistantResult.Table) lists.queryAssistant(request)).total());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new MaintenanceAssistantRequest(
                AiBusinessPlan.parse(
                    json.valueToTree(
                        Map.of("domain", "repair", "operation", "COUNT", "period", "all"))),
                null,
                1,
                20,
                LocalDateTime.now(),
                null,
                null));
  }

  @Test
  void typedMaintenanceTypesKeepLifecycleAndRejectStaleVersions() throws Exception {
    ContractTypes.assertExplicit(MaintenanceTypeRequest.class);
    ContractTypes.assertExplicit(MaintenanceTypeView.class);
    var created =
        typeService.save(
            null,
            new MaintenanceTypeRequest("TYPE-CODE", "类型", "", 2L, "月", "A", true, "说明", null));
    assertEquals(0, created.rowVersion());
    assertEquals(2, created.period());
    assertEquals("", created.departmentId());
    assertFalse(created.system());
    assertEquals(21, json.valueToTree(created).size());
    assertEquals(
        json.valueToTree(
            viewAssembler.definition(
                repository
                    .loadDefinition(TENANT, "types", Long.parseLong(created.id()))
                    .getFirst())),
        json.valueToTree(created));
    var updated =
        typeService.save(
            Long.parseLong(created.id()),
            new MaintenanceTypeRequest("TYPE-CODE", "类型改", "", 3L, "周", "", false, "", 0));
    assertEquals(1, updated.rowVersion());
    assertEquals("类型改", updated.name());
    assertFalse(updated.enabled());
    assertEquals(
        409,
        assertThrows(
                ResponseStatusException.class,
                () ->
                    typeService.save(
                        Long.parseLong(created.id()),
                        new MaintenanceTypeRequest(
                            "TYPE-CODE", "覆盖", "", 3L, "周", "", true, "", 0)))
            .getStatusCode()
            .value());
    var mvc =
        MockMvcBuilders.standaloneSetup(new MaintenanceTypeController(typeService))
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    var response =
        mvc.perform(get("/api/v1/maintenance/types/" + created.id()))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    assertEquals(
        created.id(),
        json.readTree(response.getContentAsByteArray()).path("data").path("id").asText());
    for (String invalid : List.of("0.5", "\"0\"", "true")) {
      assertThrows(
          com.fasterxml.jackson.core.JsonProcessingException.class,
          () -> json.readValue("{\"rowVersion\":" + invalid + "}", MaintenanceTypeRequest.class));
    }
    when(auth.tenantId()).thenReturn(TENANT + 1);
    assertEquals(
        404,
        assertThrows(
                ResponseStatusException.class, () -> typeService.get(Long.parseLong(created.id())))
            .getStatusCode()
            .value());
    when(auth.tenantId()).thenReturn(TENANT);
    typeService.delete(Long.parseLong(created.id()));
    assertEquals(0L, count("eam_maintenance_type"));
  }

  @Test
  void sharedImportBatchesSeparateValidationConfirmationObjectsAndRetries() throws Exception {
    stocks(); db.update("UPDATE eam_org_unit SET name='Excel部门' WHERE tenant_id=? AND id=?", TENANT, ORG);
    definitionStorage.insert(TYPE, TENANT, "types", "EXCEL-TYPE", "类型", ORG, USER, "{}");
    var source = standardService.save(null, json.convertValue(spareStandard(9007199254741661L), MaintenanceStandardRequest.class));
    var output = new java.io.ByteArrayOutputStream(); standardExcel.export(ListQuery.from(Map.of("q", source.code())), output);
    long before = count("eam_maintenance_standard");
    var mvc = MockMvcBuilders.standaloneSetup(new com.windasoft.eam.controller.maintenance.MaintenanceStandardImportController(standardImports)).setControllerAdvice(new ApiExceptionHandler()).build();
    var uploadResponse = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/v1/maintenance/standards/import-batches").file(standardExcelFile(output.toByteArray(), "BATCH-COPY", true, false))).andExpect(status().isOk()).andReturn().getResponse();
    var ready = json.readValue(uploadResponse.getContentAsByteArray(), com.windasoft.eam.dto.imports.ImportBatchView.class);
    ContractTypes.assertExplicit(com.windasoft.eam.controller.maintenance.MaintenanceStandardImportController.Confirm.class);
    for (String invalidVersion : List.of("0.5", "true", "null")) {
      mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/v1/maintenance/standards/import-batches/"+ready.id()+"/confirm").contentType("application/json").content("{\"rowVersion\":"+invalidVersion+",\"idempotencyKey\":\""+java.util.UUID.randomUUID()+"\"}")).andExpect(status().isBadRequest());
    }
    assertEquals("READY", ready.state()); assertEquals(2, ready.totalRows()); assertEquals(1, ready.recordCount());
    assertEquals(before, count("eam_maintenance_standard"), "预检不可写入正式标准");
    var preview = standardImports.preview(ready.id(), ListQuery.from(Map.of("page","1","size","1")), false);
    assertEquals(1, preview.data().size()); assertEquals(2, preview.page().total());
    assertThrows(IllegalArgumentException.class, () -> equipmentImports.state(ready.id()));
    String equipmentBatch = java.util.UUID.randomUUID().toString();
    importBatches.create(equipmentBatch, TENANT, USER, "equipment.xlsx", 1, "abc");
    importBatches.columns(equipmentBatch, List.of(new com.windasoft.eam.dto.imports.ImportColumn("name","设备名称",true,"")));
    importBatches.saveCells(equipmentBatch, List.of(new com.windasoft.eam.dto.imports.ImportWorkbook.InputRow(3, Map.of("name","设备预览"), Set.of())));
    importBatches.validated(equipmentBatch,0,1,1,List.of());
    var equipmentPreview = equipmentImports.preview(equipmentBatch,ListQuery.from(Map.of()),false);
    assertEquals("设备预览",equipmentPreview.data().getFirst().values().get("name"));
    assertEquals(1,equipmentPreview.page().total());
    db.update("UPDATE eam_import_batch SET state='VALIDATING' WHERE id=?", equipmentBatch);
    assertThrows(IllegalArgumentException.class, () -> standardImports.state(equipmentBatch));
    db.update("UPDATE eam_import_batch SET state='VALIDATING' WHERE id=?", ready.id());
    importBatches.recover();
    assertEquals("VALIDATING", standardImports.state(ready.id()).state(), "设备恢复不得处理标准批次");
    db.update("UPDATE eam_import_batch SET state='READY' WHERE id=?", ready.id());
    when(auth.userId()).thenReturn(USER+1);
    assertThrows(IllegalArgumentException.class, () -> standardImports.state(ready.id()));
    when(auth.userId()).thenReturn(USER);
    when(auth.tenantId()).thenReturn(TENANT+1);
    assertThrows(IllegalArgumentException.class, () -> standardImports.state(ready.id()));
    when(auth.tenantId()).thenReturn(TENANT);
    // 人为制造关系写入失败：正式主体、关系和成功批次必须一起回滚，随后仍能重试。
    org.mockito.Mockito.doThrow(new IllegalStateException("isolated write failure")).when(standardSpares).insertAll(any());
    String key = java.util.UUID.randomUUID().toString();
    assertThrows(IllegalStateException.class, () -> standardImports.confirm(ready.id(), ready.rowVersion(), key));
    assertEquals(before, count("eam_maintenance_standard")); assertEquals("READY", standardImports.state(ready.id()).state());
    org.mockito.Mockito.doCallRealMethod().when(standardSpares).insertAll(any());
    var done = standardImports.confirm(ready.id(), ready.rowVersion(), key);
    assertEquals("SUCCEEDED", done.state()); assertEquals(1, done.successRows()); assertEquals(before+1,count("eam_maintenance_standard"));
    standardImports.confirm(ready.id(), ready.rowVersion(), key); assertEquals(before+1,count("eam_maintenance_standard"));
    assertEquals(409,assertThrows(ResponseStatusException.class, () -> standardImports.confirm(ready.id(), ready.rowVersion(), java.util.UUID.randomUUID().toString())).getStatusCode().value());
    var invalid = standardImports.upload(standardExcelFile(output.toByteArray(), "BATCH-COPY", true, false));
    assertEquals("INVALID",invalid.state()); assertEquals(2,invalid.errorRows()); assertEquals(0,invalid.validRows());
    var report = new java.io.ByteArrayOutputStream(); standardImports.report(invalid.id(), report); assertTrue(report.size()>0);
    var changed = standardImports.upload(standardExcelFile(output.toByteArray(), "BATCH-CHANGED", false, false));
    var all = new PermissionScope(true, null, Set.of(), false); var none = new PermissionScope(false, null, Set.of(), false);
    when(permissions.maintenance("standards",PermissionAction.CREATE)).thenReturn(none);
    assertEquals("INVALID",standardImports.confirm(changed.id(),changed.rowVersion(),java.util.UUID.randomUUID().toString()).state());
    assertEquals(before+1,count("eam_maintenance_standard"));
    when(permissions.maintenance("standards",PermissionAction.CREATE)).thenReturn(all);
    db.update("UPDATE eam_import_batch SET expires_at=DATE_SUB(NOW(),INTERVAL 1 DAY) WHERE id=?", ready.id());
    standardImports.cleanup(); assertEquals("SUCCEEDED",standardImports.state(ready.id()).state());
    assertEquals(0,importBatches.inputs(ready.id()).size()); assertEquals(before+1,count("eam_maintenance_standard"));
    assertThrows(IllegalArgumentException.class,()->standardImports.report(ready.id(), new java.io.ByteArrayOutputStream()));
    assertEquals("FAILED", equipmentImports.state(equipmentBatch).state(), "标准清理不能修改设备批次");
  }

  @Test
  void standardExcelRoundTripRollbackScopesAndTemplateIsolation() throws Exception {
    ContractTypes.assertExplicit(com.windasoft.eam.dto.maintenance.MaintenanceStandardImportResult.class);
    stocks();
    db.update("UPDATE eam_org_unit SET name='Excel部门' WHERE tenant_id=? AND id=?", TENANT, ORG);
    definitionStorage.insert(TYPE, TENANT, "types", "EXCEL-TYPE", "类型", ORG, USER, "{}");
    db.update("INSERT INTO eam_equipment(id,tenant_id,equipment_code,name,category,company,department) VALUES(?,?,?,'Excel设备','','','')", EQUIPMENT, TENANT, "EXCEL-EQ");
    db.update("INSERT INTO eam_base_item(id,tenant_id,item_type,code,name,status) VALUES(?,?,'CATEGORY','EXCEL-CATEGORY','Excel分类',1)", TYPE + 20, TENANT);
    db.update("INSERT INTO eam_equipment(id,tenant_id,equipment_code,name,category,company,department) VALUES(?,?,?,'第二设备','','','')", EQUIPMENT+1, TENANT, "EXCEL-EQ2");
    var raw = spareStandard(9007199254741661L);
    raw.put("departmentId", Long.toString(ORG + 1));
    raw.put("equipmentIds", List.of(Long.toString(EQUIPMENT),Long.toString(EQUIPMENT+1)));
    raw.put("categoryIds", List.of(Long.toString(TYPE + 20)));
    raw.put("owners", List.of(Long.toString(USER)));
    var originalItem = (Map<String, Object>) ((List<?>) raw.get("items")).getFirst();
    originalItem.put("references", attachment(PDF));
    originalItem.put("valueType", "选项");
    originalItem.put("options", List.of("正常", "异常,需处理", "包含\n换行", "含；分号", "带\"引号\""));
    originalItem.put("normalOptions", List.of("正常", "含；分号"));
    var source = standardService.save(null, json.convertValue(raw, MaintenanceStandardRequest.class));
    var template = new java.io.ByteArrayOutputStream(); standardExcel.template(template);
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(template.toByteArray()))) {
      assertEquals("保养标准及项目", workbook.getSheetAt(0).getSheetName());
      assertTrue(workbook.getSheetAt(0).getRow(0).getCell(0).getStringCellValue().startsWith("eam-maintenance-standard-v1|1|"));
      assertFalse(workbook.getSheetAt(1).getRow(0).getCell(0).getStringCellValue().contains("10000"));
    }
    var output = new java.io.ByteArrayOutputStream();
    standardExcel.export(ListQuery.from(Map.of("q", source.code())), output);
    var bytes = output.toByteArray();
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
      assertTrue(workbook.getSheetAt(0).isColumnHidden(19));
      assertTrue(workbook.getSheetAt(0).isColumnHidden(20));
      assertTrue(workbook.getSheetAt(0).isColumnHidden(21));
      assertEquals("EXCEL-EQ；EXCEL-EQ2", workbook.getSheetAt(0).getRow(2).getCell(5).getStringCellValue());
      assertFalse(workbook.getSheetAt(0).getRow(2).getCell(12).getStringCellValue().startsWith("["));
      assertEquals("Excel部门/归属组织", workbook.getSheetAt(0).getRow(2).getCell(2).getStringCellValue(), "导出路径不附加空格");
    }
    // Excel内容实际往返：多行合并为一份标准，保留备件、附件、精度和设备关联。
    var uploaded = standardExcel.upload(standardExcelFile(bytes, "EXCEL-COPY", true, false));
    assertEquals(1, uploaded.standardCount());
    assertEquals(2, uploaded.itemCount());
    var copied = standardService.all("[]").stream().filter(row -> row.detail().code().equals("EXCEL-COPY")).findFirst().orElseThrow();
    var detail = standardService.get(Long.parseLong(copied.id()));
    assertEquals(source.equipmentIds(), detail.equipmentIds());
    assertEquals(source.categoryIds(), detail.categoryIds());
    assertEquals(source.owners(), detail.owners());
    assertEquals(source.items().getFirst().spareRequirements(), detail.items().getFirst().spareRequirements());
    assertEquals(source.items().getFirst().references(), detail.items().getFirst().references());
    assertEquals(source.items().getFirst().options(), detail.items().getFirst().options());
    assertEquals(source.items().getFirst().normalOptions(), detail.items().getFirst().normalOptions());
    // 旧数组文件继续兼容，客户不需要重做已有文件。
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(standardExcelFile(bytes,"EXCEL-LEGACY",false,false).getBytes()))) {
      var row = workbook.getSheetAt(0).getRow(2);
      for (var entry : Map.of(5,json.writeValueAsString(List.of("EXCEL-EQ","EXCEL-EQ2")),12,json.writeValueAsString(source.items().getFirst().options()),13,json.writeValueAsString(source.items().getFirst().normalOptions())).entrySet()) {
        row.removeCell(row.getCell(entry.getKey())); row.createCell(entry.getKey()).setCellValue(entry.getValue());
      }
      var legacy = new java.io.ByteArrayOutputStream(); workbook.write(legacy);
      assertEquals(1,standardExcel.upload(new org.springframework.mock.web.MockMultipartFile("file","legacy.xlsx","application/octet-stream",legacy.toByteArray())).standardCount());
    }
    assertEquals(2, detail.items().size());
    assertThrows(IllegalArgumentException.class, () -> standardExcel.upload(standardExcelFile(bytes, "EXCEL-COPY", false, false)));
    long before = count("eam_maintenance_standard");
    // 第一份标准已调用真实保存后，第二份标准的选项规则失败：事务必须撤回第一份的主体和全部关系。
    assertThrows(IllegalArgumentException.class, () -> standardExcel.upload(standardExcelFile(bytes, "EXCEL-ROLLBACK", true, true)));
    assertEquals(before, count("eam_maintenance_standard"));
    assertEquals(0L, db.queryForObject("SELECT COUNT(*) FROM eam_maintenance_standard WHERE tenant_id=? AND code LIKE 'EXCEL-ROLLBACK%'", Long.class, TENANT));
    var none = new PermissionScope(false, null, Set.of(), false);
    when(permissions.maintenance("standards", PermissionAction.CREATE)).thenReturn(none);
    assertThrows(IllegalArgumentException.class, () -> standardExcel.upload(standardExcelFile(bytes, "EXCEL-DENIED", false, false)));
    assertEquals(before, count("eam_maintenance_standard"));
    when(permissions.maintenance("standards", PermissionAction.VIEW)).thenReturn(none);
    var hidden = new java.io.ByteArrayOutputStream();
    standardExcel.export(ListQuery.from(Map.of()), hidden);
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(hidden.toByteArray()))) {
      assertEquals(1, workbook.getSheetAt(0).getLastRowNum(), "查看范围为空时导出也只能有表头");
    }
    when(permissions.maintenance("standards", PermissionAction.VIEW)).thenReturn(new PermissionScope(true, null, Set.of(), false));
    when(auth.tenantId()).thenReturn(TENANT + 1);
    assertThrows(IllegalArgumentException.class, () -> standardExcel.upload(standardExcelFile(bytes, "EXCEL-FOREIGN", false, false)));
    when(auth.tenantId()).thenReturn(TENANT);
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
      var row = workbook.getSheetAt(0).getRow(2); row.removeCell(row.getCell(8)); row.createCell(8).setCellFormula("1+2");
      var formula = new java.io.ByteArrayOutputStream(); workbook.write(formula);
      assertTrue(assertThrows(IllegalArgumentException.class, () -> standardExcel.upload(new org.springframework.mock.web.MockMultipartFile("file", "formula.xlsx", "application/octet-stream", formula.toByteArray()))).getMessage().contains("公式"));
    }
    // 严格协议拒绝误上传设备台账模板，不执行任何写入。
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
      var identity = workbook.getSheetAt(0).getRow(0);
      identity.removeCell(identity.getCell(0)); identity.createCell(0).setCellValue("eam-equipment-v1|1|code");
      var bad = new java.io.ByteArrayOutputStream(); workbook.write(bad);
      assertThrows(IllegalArgumentException.class, () -> standardExcel.upload(new org.springframework.mock.web.MockMultipartFile("file", "bad.xlsx", "application/octet-stream", bad.toByteArray())));
    }
    assertEquals(before, count("eam_maintenance_standard"));
    verify(permissions, org.mockito.Mockito.never()).require("maintenanceStandard", PermissionAction.IMPORT);
    verify(permissions, org.mockito.Mockito.never()).maintenance("standards", PermissionAction.IMPORT);
  }

  private org.springframework.mock.web.MockMultipartFile standardExcelFile(byte[] bytes, String code, boolean second, boolean fail) throws Exception {
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new java.io.ByteArrayInputStream(bytes))) {
      var sheet = workbook.getSheetAt(0); var keys = new java.util.HashMap<String, Integer>();
      for (var cell : sheet.getRow(0)) {
        String key = cell.getStringCellValue();
        keys.put(key.contains("|") ? key.substring(key.lastIndexOf('|') + 1) : key, cell.getColumnIndex());
      }
      var row = sheet.getRow(2);
      // 同一标准的一行使用旧模板带空格路径，另一行使用无空格路径，均应解析为同一部门。
      String spacedDepartment = row.getCell(keys.get("department")).getStringCellValue().replace("/", " / ");
      row.removeCell(row.getCell(keys.get("department"))); row.createCell(keys.get("department")).setCellValue(spacedDepartment);
      row.removeCell(row.getCell(keys.get("code"))); row.createCell(keys.get("code")).setCellValue(code);
      if (second) {
        var next = sheet.createRow(3);
        for (var cell : row) next.createCell(cell.getColumnIndex()).setCellValue(cell.getStringCellValue());
        next.getCell(keys.get("department")).setCellValue(spacedDepartment.replace(" / ", "/"));
        next.getCell(keys.get("itemName")).setCellValue("第二项目");
        next.getCell(keys.get("itemCode")).setCellValue("EXCEL-ITEM-2");
        if (fail) {
          next.getCell(keys.get("code")).setCellValue(code + "-FAIL");
          next.getCell(keys.get("valueType")).setCellValue("选项");
          next.getCell(keys.get("options")).setCellValue("[]");
          next.getCell(keys.get("normalOptions")).setCellValue("[]");
        }
      }
      var output = new java.io.ByteArrayOutputStream(); workbook.write(output);
      var temporary = java.nio.file.Files.createTempFile("excel-test", ".xlsx");
      try {
        java.nio.file.Files.write(temporary, output.toByteArray());
        var parsed = new com.windasoft.eam.service.imports.ImportWorkbookService().read(temporary, "eam-maintenance-standard-v1");
        assertEquals(code, parsed.rows().getFirst().values().get("code"));
        if (second && !fail) assertEquals(code, parsed.rows().get(1).values().get("code"));
      } finally { java.nio.file.Files.deleteIfExists(temporary); }
      return new org.springframework.mock.web.MockMultipartFile("file", "standard.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", output.toByteArray());
    }
  }

  @Test
  void typedStandardsPreserveDetailsListsAndReplaceRelationsAtomically() throws Exception {
    ContractTypes.assertExplicit(MaintenanceStandardRequest.class);
    ContractTypes.assertExplicit(MaintenanceStandardView.class);
    ContractTypes.assertExplicit(MaintenanceStandardRow.class);
    stocks();
    definitionStorage.insert(TYPE, TENANT, "types", "STANDARD-TYPE", "类型", ORG, USER, "{}");
    db.update(
        "INSERT INTO eam_base_item(id,tenant_id,item_type,code,name,status)"
            + " VALUES(?,?,'CATEGORY','STANDARD-CATEGORY','实际分类',1)",
        TYPE + 20,
        TENANT);
    var raw = spareStandard(9007199254741661L);
    raw.put("categoryIds", List.of(Long.toString(TYPE + 20)));
    var initialItem = (Map<String, Object>) ((List<?>) raw.get("items")).getFirst();
    initialItem.put("valueType", "数值");
    initialItem.put("lower", "1.25");
    initialItem.put("upper", "9.50");
    var input = json.convertValue(raw, MaintenanceStandardRequest.class);
    var saved = standardService.save(null, input);
    assertEquals(1, saved.items().size());
    assertEquals(List.of("实际分类"), saved.categoryNames());
    assertEquals("轴承 · M-1 × 1.5", saved.items().getFirst().spares());
    long id = Long.parseLong(saved.id());
    // 旧公开协议作为独立对照，数值按实际JSON解析比较，避免BigDecimal和Double内存类型差异。
    assertEquals(
        json.readTree(
            json.writeValueAsString(
                viewAssembler.definition(
                    repository.loadDefinition(TENANT, "standards", id).getFirst()))),
        json.readTree(json.writeValueAsString(saved)));
    var page = standardService.query(ListQuery.from(Map.of("page", "1", "size", "20")), false);
    assertEquals(1L, page.page().total());
    assertEquals(saved.id(), page.data().getFirst().detail().id());
    assertFalse(json.valueToTree(page.data().getFirst()).has("owner"));
    assertEquals(1, standardService.all("[]").size());
    var mvc =
        MockMvcBuilders.standaloneSetup(
                new MaintenanceStandardController(standardService), maintenanceController)
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    var response =
        mvc.perform(get("/api/v1/maintenance/standards").param("page", "1").param("size", "20"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    var http = json.readTree(response.getContentAsByteArray());
    assertEquals(saved.id(), http.path("data").get(0).path("id").asText());
    assertTrue(http.has("page"));
    var csv =
        mvc.perform(
                get("/api/v1/maintenance/standards/export").param("columns", "[\"code\",\"name\"]"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertTrue(csv.contains("STOCK-STANDARD"));
    mvc.perform(get("/api/v1/maintenance/standards/export.csv"))
        .andExpect(status().isTemporaryRedirect());
    var update = json.convertValue(raw, new TypeReference<LinkedHashMap<String, Object>>() {});
    update.put("rowVersion", 0);
    var item = (Map<String, Object>) ((List<?>) update.get("items")).get(0);
    item.put("lower", "");
    item.put("upper", "");
    item.put("references", fileReference(PDF));
    item.put("spareRequirements", List.of());
    // 故障发生在旧备件已清理后，必须一起回滚主体版本、附件和备件，不能因批次执行提前提交。
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new IllegalStateException("标准明细写入失败");
            })
        .when(standardSpares)
        .insertAll(org.mockito.ArgumentMatchers.anyList());
    assertThrows(
        IllegalStateException.class,
        () ->
            standardService.save(id, json.convertValue(update, MaintenanceStandardRequest.class)));
    assertEquals(0, standardService.get(id).rowVersion());
    assertEquals(0, standardService.get(id).items().getFirst().references().size());
    assertEquals(1, standardService.get(id).items().getFirst().spareRequirements().size());
    org.mockito.Mockito.doCallRealMethod()
        .when(standardSpares)
        .insertAll(org.mockito.ArgumentMatchers.anyList());
    var changed =
        standardService.save(id, json.convertValue(update, MaintenanceStandardRequest.class));
    assertEquals(1, changed.rowVersion());
    assertEquals("", changed.items().getFirst().lower());
    assertEquals("", changed.items().getFirst().upper());
    assertEquals(1, changed.items().getFirst().references().size());
    assertEquals(0, changed.items().getFirst().spareRequirements().size());
    assertEquals(
        0L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_item_spare WHERE tenant_id=?",
            Long.class,
            TENANT));
    assertEquals(
        409,
        assertThrows(
                ResponseStatusException.class,
                () ->
                    standardService.save(
                        id, json.convertValue(update, MaintenanceStandardRequest.class)))
            .getStatusCode()
            .value());
    when(auth.tenantId()).thenReturn(TENANT + 1);
    assertEquals(
        404,
        assertThrows(ResponseStatusException.class, () -> standardService.get(id))
            .getStatusCode()
            .value());
    when(auth.tenantId()).thenReturn(TENANT);
    standardService.delete(id);
    assertEquals(0L, count("eam_maintenance_standard"));
    assertEquals(
        0L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_item_file WHERE tenant_id=?",
            Long.class,
            TENANT));
  }

  @Test
  void standardReferencedProjectAndTargetDepartmentRemainProtected() {
    stocks();
    definitionStorage.insert(TYPE, TENANT, "types", "REFERENCE-TYPE", "类型", ORG, USER, "{}");
    var body = spareStandard(9007199254741661L);
    var created =
        standardService.save(null, json.convertValue(body, MaintenanceStandardRequest.class));
    long standard = Long.parseLong(created.id());
    definitionStorage.insert(PLAN, TENANT, "plans", "REFERENCE-PLAN", "计划", ORG, USER, "{}");
    var date = LocalDate.of(2026, 11, 16);
    definitionStorage.device(
        true,
        TENANT,
        SCHEDULE,
        PLAN,
        EQUIPMENT,
        TYPE,
        date,
        date,
        0,
        jsonText(
            Map.of(
                "projectRefs",
                List.of(Map.of("standardId", created.id(), "itemId", "stock-item")))));
    body.put("rowVersion", 0);
    var item = (Map<String, Object>) ((List<?>) body.get("items")).getFirst();
    item.put("id", "replacement");
    assertThrows(
        IllegalArgumentException.class,
        () ->
            standardService.save(
                standard, json.convertValue(body, MaintenanceStandardRequest.class)));
    assertEquals(0, standardService.get(standard).rowVersion());
    assertEquals("stock-item", standardService.get(standard).items().getFirst().id());
    assertThrows(IllegalArgumentException.class, () -> standardService.delete(standard));
    item.put("id", "stock-item");
    body.put("departmentId", Long.toString(ORG + 1));
    when(permissions.maintenance("standards", PermissionAction.EDIT))
        .thenReturn(new PermissionScope(false, null, Set.of(ORG), false));
    assertEquals(
        403,
        assertThrows(
                ResponseStatusException.class,
                () ->
                    standardService.save(
                        standard, json.convertValue(body, MaintenanceStandardRequest.class)))
            .getStatusCode()
            .value());
    assertEquals(Long.toString(ORG), standardService.get(standard).departmentId());
    db.update(
        "UPDATE eam_maintenance_plan_device SET enabled=0 WHERE tenant_id=? AND id=?",
        TENANT,
        SCHEDULE);
    standardService.delete(standard);
    assertEquals(0L, count("eam_maintenance_standard"));
  }

  @Test
  void repeatedProjectFactsAreReadOncePerStandardSave() {
    stocks();
    definitionStorage.insert(TYPE, TENANT, "types", "PROFILE-TYPE", "类型", ORG, USER, "{}");
    var body = spareStandard(9007199254741661L);
    var prepared = new ArrayList<Map<String, Object>>();
    var template = ((List<Map<String, Object>>) body.get("items")).getFirst();
    for (int i = 0; i < 50; i++) {
      var row = new LinkedHashMap<>(template);
      row.put("id", "profile-" + i);
      prepared.add(row);
    }
    // 旧实现103次基线已记录；删除重复规则后，仅约束新链路的真实数据库开销。
    body.put("items", prepared);
    body.put("code", "PROFILE-TYPED");
    clearInvocations(typeFacts);
    selects(
        15,
        () ->
            standardService.save(null, json.convertValue(body, MaintenanceStandardRequest.class)));
    verify(typeFacts, times(1)).find(TENANT, TYPE, true);
  }

  @Test
  void planSaveRetainsScheduleAnchorAndRollsBackFailedGeneration() throws Exception {
    pendingAcceptance();
    long standard = TYPE + 10;
    definitionStorage.insert(
        standard,
        TENANT,
        "standards",
        "PLAN-STANDARD",
        "标准",
        ORG,
        USER,
        jsonText(
            Map.of(
                "items",
                List.of(Map.of("id", "plan-item", "name", "项目", "typeId", Long.toString(TYPE))))));
    var next = LocalDate.now(ZoneId.of("Asia/Shanghai")).plusDays(30);
    var detail = new LinkedHashMap<String, Object>();
    detail.put("equipmentId", Long.toString(EQUIPMENT));
    detail.put("typeId", Long.toString(TYPE));
    detail.put("nextDate", next.toString());
    detail.put("period", 1);
    detail.put("unit", "月");
    detail.put("validDuration", 1);
    detail.put("validUnit", "周");
    detail.put(
        "projectRefs",
        List.of(Map.of("standardId", Long.toString(standard), "itemId", "plan-item")));
    var body = new LinkedHashMap<String, Object>();
    body.put("code", "PLAN-CREATE");
    body.put("reminderMode", "OFF");
    body.put("reminderPolicyId", "");
    detail.put("id", "");
    detail.put("standardId", "");
    body.put("name", "保存计划");
    body.put("departmentId", Long.toString(ORG));
    body.put("enabled", true);
    body.put("calculation", "固定间隔");
    body.put("advanceDays", 0);
    body.put("remindDays", 0);
    body.put("reviewMode", "无需验收");
    body.put("owners", List.of(Long.toString(USER)));
    body.put("details", List.of(detail));
    var saved =
        new TransactionTemplate(transactionManager)
            .execute(
                status -> {
                  long before = selectCount();
                  var value = definitions.save("plans", null, body);
                  System.out.println("保养计划创建含单设备单项目：实际Com_select=" + (selectCount() - before));
                  return value;
                });
    long id = Long.parseLong(saved.get("id").toString());
    assertEquals("OFF", saved.get("reminderMode"));
    var reminderAt = saved.get("reminderEffectiveAt");
    var stored = (Map<String, Object>) ((List<?>) saved.get("details")).getFirst();
    long schedule = Long.parseLong(stored.get("id").toString());
    assertEquals(7, ((Number) stored.get("validDays")).intValue());
    assertEquals("周", stored.get("validUnit"));
    var projected =
        repository.listPlanSchedules(TENANT, id).stream()
            .map(
                row -> {
                  try {
                    return json.readTree(row.get("payload").toString());
                  } catch (JsonProcessingException failure) {
                    throw new AssertionError(failure);
                  }
                })
            .toList();
    assertEquals(json.valueToTree(projected), json.valueToTree(saved.get("details")));
    for (long tenant : List.of(TENANT, TENANT + 1)) {
      db.update(
          "INSERT INTO eam_business_schema(tenant_id,object_key,draft,published)"
              + " VALUES(?,'maintenance_plan',CAST(? AS JSON),CAST(? AS JSON))",
          tenant,
          jsonText(Map.of("fields", List.of())),
          jsonText(Map.of("fields", List.of())));
    }
    var legacy =
        viewAssembler.definition(repository.loadDefinition(TENANT, "plans", id).getFirst());
    reminderPolicies.attachBinding(TENANT, "maintenance", id, legacy);
    var mvc =
        MockMvcBuilders.standaloneSetup(
                new MaintenancePlanController(planService, lists, generation),
                maintenanceController)
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    var http =
        mvc.perform(get("/api/v1/maintenance/plans/" + id))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    assertEquals(
        json.readTree(json.writeValueAsString(legacy)),
        json.readTree(http.getContentAsByteArray()).path("data"));
    var csv =
        mvc.perform(get("/api/v1/maintenance/plans/export").param("columns", "[\"code\",\"name\"]"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertTrue(csv.contains("PLAN-CREATE"));
    mvc.perform(get("/api/v1/maintenance/plans/export.csv"))
        .andExpect(status().isTemporaryRedirect());

    // 列表走相同授权与筛选，按实际SQL投影独立对照旧协议，而不是对照同一个兼容适配器。
    var query = ListQuery.from(Map.of("q", "PLAN-CREATE", "page", "1", "size", "20"));
    var selected =
        standardViews.select(
            TENANT,
            USER,
            "plans",
            new PermissionScope(true, null, Set.of(), false),
            false,
            null,
            query,
            SqlPredicate.of("1=1"),
            null);
    var oldRows =
        standardViews.page(selected, query).stream().map(viewAssembler::definition).toList();
    doAnswer(
            call -> {
              assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
              assertTrue(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
              return call.callRealMethod();
            })
        .when(standardViews)
        .planRows(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    var listHttp =
        mvc.perform(
                get("/api/v1/maintenance/plans")
                    .param("q", "PLAN-CREATE")
                    .param("page", "1")
                    .param("size", "20"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    assertEquals(
        json.readTree(json.writeValueAsString(oldRows)),
        json.readTree(listHttp.getContentAsByteArray()).path("data"));
    assertEquals(
        1, json.readTree(listHttp.getContentAsByteArray()).path("page").path("total").asInt());
    var extension =
        new BusinessValueService.Values(
            Map.of("maint-field", "原值"), Map.of("maint-field", "显示值"), 3);
    when(extensions.read("maintenance_plan", id)).thenReturn(extension);
    when(extensions.batch(eq("maintenance_plan"), org.mockito.ArgumentMatchers.anyCollection()))
        .thenReturn(Map.of(id, extension));
    var extended =
        mvc.perform(get("/api/v1/maintenance/plans/" + id))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    var extendedData = json.readTree(extended.getContentAsByteArray()).path("data");
    assertEquals("原值", extendedData.path("customFields").path("maint-field").asText());
    assertEquals("显示值", extendedData.path("customFieldLabels").path("maint-field").asText());
    assertEquals(3, extendedData.path("customSchemaVersion").asInt());
    clearInvocations(extensions);
    var batch =
        mvc.perform(get("/api/v1/maintenance/plans").param("q", "PLAN-CREATE"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    assertEquals(
        "原值",
        json.readTree(batch.getContentAsByteArray())
            .path("data")
            .get(0)
            .path("customFields")
            .path("maint-field")
            .asText());
    verify(extensions, times(1))
        .batch(eq("maintenance_plan"), org.mockito.ArgumentMatchers.anyCollection());

    var anchor = next.minusMonths(3);
    db.update(
        "UPDATE eam_maintenance_plan_device SET anchor_date=?,cycle_index=3,period_unit=' 月 ' WHERE"
            + " tenant_id=? AND id=?",
        anchor,
        TENANT,
        schedule);
    body.remove("reminderMode");
    detail.put("id", Long.toString(schedule));
    body.put("rowVersion", 0);
    definitions.save("plans", id, body);
    assertEquals("OFF", definitions.definition("plans", id).get("reminderMode"));
    assertEquals(reminderAt, definitions.definition("plans", id).get("reminderEffectiveAt"));
    assertEquals(
        anchor,
        db.queryForObject(
            "SELECT anchor_date FROM eam_maintenance_plan_device WHERE tenant_id=? AND id=?",
            LocalDate.class,
            TENANT,
            schedule));
    assertEquals(
        3,
        db.queryForObject(
            "SELECT cycle_index FROM eam_maintenance_plan_device WHERE tenant_id=? AND id=?",
            Integer.class,
            TENANT,
            schedule));
    body.put("rowVersion", 1);
    detail.put("period", 2);
    definitions.save("plans", id, body);
    assertEquals(
        next,
        db.queryForObject(
            "SELECT anchor_date FROM eam_maintenance_plan_device WHERE tenant_id=? AND id=?",
            LocalDate.class,
            TENANT,
            schedule));
    assertEquals(
        0,
        db.queryForObject(
            "SELECT cycle_index FROM eam_maintenance_plan_device WHERE tenant_id=? AND id=?",
            Integer.class,
            TENANT,
            schedule));
    body.put("rowVersion", 2);
    body.put("name", "不能部分保存");
    detail.put("nextDate", LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
    doAnswer(
            call -> {
              call.callRealMethod();
              throw new IllegalStateException("生成通知故障");
            })
        .when(notifications)
        .captureSource(eq("eam_maintenance_inbox"), eq(TENANT), anyLong());
    assertThrows(IllegalStateException.class, () -> definitions.save("plans", id, body));
    assertEquals("保存计划", definitions.definition("plans", id).get("name"));
    assertEquals(2, definitions.definition("plans", id).get("rowVersion"));
    assertEquals(
        next,
        db.queryForObject(
            "SELECT next_date FROM eam_maintenance_plan_device WHERE tenant_id=? AND id=?",
            LocalDate.class,
            TENANT,
            schedule));
    body.put("owners", List.of(Long.toString(USER), "0"));
    assertThrows(IllegalArgumentException.class, () -> definitions.save("plans", id, body));
    assertEquals(
        0L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_plan_person WHERE tenant_id=? AND plan_id=? AND"
                + " user_id=0",
            Long.class,
            TENANT,
            id));
    body.put("owners", List.of(Long.toString(USER)));
    body.put("rowVersion", 1);
    assertEquals(
        409,
        assertThrows(ResponseStatusException.class, () -> definitions.save("plans", id, body))
            .getStatusCode()
            .value());
    body.put("rowVersion", 2);
    var none = new PermissionScope(false, null, Set.of(), false);
    when(permissions.maintenance("plans", PermissionAction.VIEW)).thenReturn(none);
    assertEquals(
        403,
        assertThrows(ResponseStatusException.class, () -> planService.get(id))
            .getStatusCode()
            .value());
    assertEquals(0L, lists.queryPlans(query, false).page().total());
    when(permissions.maintenance("plans", PermissionAction.EXPORT))
        .thenReturn(new PermissionScope(true, null, Set.of(), false));
    assertEquals(0L, lists.queryPlans(query, true).page().total(), "导出范围不能覆盖更窄的查看范围");
    when(permissions.maintenance("plans", PermissionAction.EDIT)).thenReturn(none);
    assertEquals(
        403,
        assertThrows(ResponseStatusException.class, () -> definitions.save("plans", id, body))
            .getStatusCode()
            .value());
    when(permissions.maintenance("plans", PermissionAction.VIEW))
        .thenReturn(new PermissionScope(true, null, Set.of(), false));
    when(auth.tenantId()).thenReturn(TENANT + 1);
    assertEquals(
        404,
        assertThrows(ResponseStatusException.class, () -> planService.get(id))
            .getStatusCode()
            .value());
    assertEquals(0L, lists.queryPlans(query, false).page().total());
    when(auth.tenantId()).thenReturn(TENANT);
  }

  @Test
  void typedCursorUpdateOnlyAddsDriverReadOnlyProbe() {
    pendingAcceptance();
    var next = LocalDate.of(2027, 1, 1);
    // 相同UPDATE：旧JDBC不附加SELECT，MP经驱动execute额外探测一次只读状态。
    // 单独计数防止把业务N+1误解释为驱动开销；两个路径都受同一事务约束。
    selects(
        0,
        () ->
            db.update(
                "UPDATE eam_maintenance_plan_device SET next_date=?,cycle_index=1 WHERE tenant_id=?"
                    + " AND id=?",
                next,
                TENANT,
                SCHEDULE));
    selects(1, () -> scheduleWrites.advance(TENANT, SCHEDULE, next, 2));
    assertEquals(
        2,
        db.queryForObject(
            "SELECT cycle_index FROM eam_maintenance_plan_device WHERE tenant_id=? AND id=?",
            Integer.class,
            TENANT,
            SCHEDULE));
  }

  @Test
  void typedApplicabilityRetainsExplicitEquipmentAncestorsAndLegacyRestriction() {
    var leaf = new BaseItem();
    leaf.setId(11L);
    leaf.setParentId(10L);
    var rootCategory = new BaseItem();
    rootCategory.setId(10L);
    rootCategory.setParentId(11L);
    var categories = List.of(leaf, rootCategory);
    assertTrue(
        BaseDataReferenceService.applicable(List.of(), List.of(), false, 1L, 11L, categories));
    assertFalse(
        BaseDataReferenceService.applicable(List.of(), List.of(), true, 1L, 11L, categories));
    assertTrue(
        BaseDataReferenceService.applicable(
            List.of("1"), List.of("99"), false, 1L, 11L, categories));
    assertTrue(
        BaseDataReferenceService.applicable(List.of(), List.of("10"), false, 1L, 11L, categories));
    assertFalse(
        BaseDataReferenceService.applicable(
            List.of("2"), List.of("99"), false, 1L, 11L, categories));
    // 错误的历史分类父链有环时仍有限遍历，不能卡住生成事务。
    assertFalse(
        BaseDataReferenceService.applicable(List.of(), List.of("99"), false, 1L, 11L, categories));
  }

  @Test
  void executionReplacementPreservesFactsAndRollsBackAsOneTaskTransaction() throws Exception {
    pendingAcceptance();
    String content =
        """
        {"description":"处理记录","startedAt":"2026-11-01T07:59:01.123456",
         "startAt":"2026-11-01T08:00:00","endAt":"2026-11-01T09:00:00.654321",
         "collaborators":["9911126221","9911126221","9911126222"],
         "items":[{"id":"std:item-A","value":"12.50","abnormal":true,"resolved":true,
                   "measure":"紧固","remark":"备注","images":[{"id":"图片","name":"现场.jpg",
                     "size":123,"contentType":"image/jpeg","url":"/files/image"}]},
                  {"id":"std:item-B","value":"","implicitNormal":true,"skipped":true}],
         "attachments":[{"id":"附件","url":"/files/pdf"}],
         "acceptance":{"decision":"accept","description":"通过","score":3,
                       "reviewerId":"9911126221","reviewer":"验收人",
                       "reviewedAt":"2026-11-01T10:00:00.111111",
                       "attachments":[{"id":"验收附件","url":"/files/review"}]}}
        """;
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              long before = selectCount();
              saveExecution(TENANT, TASK, content);
              System.out.println(
                  "maintenance-execution-replace Com_select=" + (selectCount() - before));
            });
    var first =
        json.readTree(
            db.queryForObject(
                "SELECT result FROM v_maintenance_task WHERE tenant_id=? AND id=?",
                String.class,
                TENANT,
                TASK));
    assertEquals("2026-11-01T07:59:01.123456", first.path("startedAt").asText());
    assertEquals("2026-11-01T09:00:00.654321", first.path("endAt").asText());
    assertEquals("std:item-A", first.path("items").get(0).path("id").asText());
    assertEquals("std:item-B", first.path("items").get(1).path("id").asText());
    assertTrue(first.path("items").get(0).path("abnormal").asBoolean());
    assertTrue(first.path("items").get(1).path("skipped").asBoolean());
    assertEquals(123L, first.path("items").get(0).path("images").get(0).path("size").asLong());
    assertEquals(2, first.path("collaborators").size());
    assertEquals("9911126221", first.path("acceptance").path("reviewerId").asText());
    assertEquals(
        "2026-11-01T10:00:00.111111", first.path("acceptance").path("reviewedAt").asText());
    assertEquals("验收附件", first.path("acceptance").path("attachments").get(0).path("id").asText());
    // 后续主体保存失败时，必须恢复级联删除的项目、图片、两阶段附件和协同人。
    assertThrows(
        IllegalStateException.class,
        () ->
            new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                    status -> {
                      saveExecution(TENANT, TASK, "{}");
                      throw new IllegalStateException("模拟后续主体保存失败");
                    }));
    assertEquals(
        first,
        json.readTree(
            db.queryForObject(
                "SELECT result FROM v_maintenance_task WHERE tenant_id=? AND id=?",
                String.class,
                TENANT,
                TASK)));
    saveExecution(TENANT + 1, TASK, null);
    assertEquals(
        first,
        json.readTree(
            db.queryForObject(
                "SELECT result FROM v_maintenance_task WHERE tenant_id=? AND id=?",
                String.class,
                TENANT,
                TASK)));
    saveExecution(TENANT, TASK, "{}");
    var empty =
        json.readTree(
            db.queryForObject(
                "SELECT result FROM v_maintenance_task WHERE tenant_id=? AND id=?",
                String.class,
                TENANT,
                TASK));
    assertEquals(0, empty.path("items").size());
    assertEquals(0, empty.path("attachments").size());
    assertEquals(0, empty.path("collaborators").size());
    assertTrue(empty.path("acceptance").path("score").isNull());
    assertEquals("", empty.path("startedAt").asText());
    assertEquals(
        2L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_task_person WHERE tenant_id=? AND task_id=?",
            Long.class,
            TENANT,
            TASK));
    saveExecution(TENANT, TASK, null);
    assertEquals(
        1L,
        db.queryForObject(
            "SELECT COUNT(*) FROM v_maintenance_task WHERE tenant_id=? AND id=? AND result IS NULL",
            Long.class,
            TENANT,
            TASK));
  }

  @Test
  void taskLifecycleRetainsVersionsReviewRoundsAndRelationalResults() {
    pendingAcceptance();
    db.update(
        "DELETE FROM eam_maintenance_execution WHERE tenant_id=? AND task_id=?", TENANT, TASK);
    db.update(
        "UPDATE eam_maintenance_task SET status='待执行',owner_id=NULL,snapshot=? WHERE tenant_id=?"
            + " AND id=?",
        jsonText(
            Map.of(
                "reviewMode",
                "整机验收",
                "calculation",
                "固定间隔",
                "equipmentName",
                "保养设备",
                "items",
                List.of(
                    Map.of(
                        "id",
                        "standard:A",
                        "name",
                        "润滑",
                        "valueType",
                        "文本",
                        "required",
                        true,
                        "photoRequired",
                        true)))),
        TENANT,
        TASK);
    db.update(
        "UPDATE eam_maintenance_task_person SET user_id=? WHERE tenant_id=? AND task_id=? AND"
            + " role_code='owner'",
        USER,
        TENANT,
        TASK);
    var started = taskAction(TASK, "start", Map.of("rowVersion", 0));
    assertEquals("执行中", started.get("status"));
    assertFalse(((Map<?, ?>) started.get("result")).get("startedAt").toString().isBlank());
    assertEquals(
        409,
        assertThrows(
                ResponseStatusException.class,
                () -> taskAction(TASK, "suspend", Map.of("rowVersion", 0, "description", "等材料")))
            .getStatusCode()
            .value());
    taskAction(TASK, "suspend", Map.of("rowVersion", 1, "description", "等材料"));
    taskAction(TASK, "resume", Map.of("rowVersion", 2));
    var body = new LinkedHashMap<String, Object>();
    body.put("rowVersion", 3);
    body.put("startAt", "2026-11-01T08:00:00");
    body.put("endAt", "2026-11-01T09:00:00");
    body.put("description", "完成润滑");
    body.put("collaborators", List.of(Long.toString(USER)));
    body.put("attachments", attachment(PDF));
    body.put("items", List.of(Map.of("id", "standard:A", "value", "")));
    assertThrows(IllegalArgumentException.class, () -> taskAction(TASK, "process", body));
    assertEquals(3, tasks.task(TASK).getRowVersion());
    body.put(
        "items",
        List.of(
            Map.of("id", "standard:A", "value", "已润滑", "images", Collections.singletonList(null))));
    assertThrows(IllegalArgumentException.class, () -> taskAction(TASK, "process", body));
    body.put(
        "items", List.of(Map.of("id", "standard:A", "value", "已润滑", "images", attachment(IMAGE))));
    var submitted = taskAction(TASK, "process", body);
    assertEquals("待验收", submitted.get("status"));
    assertEquals("", ((Map<?, ?>) submitted.get("result")).get("startedAt"));
    assertEquals(0L, count("eam_equipment_history"));
    var rejected =
        taskAction(
            TASK,
            "accept",
            Map.of("rowVersion", 4, "decision", "reject", "score", 2, "description", "重新检查"));
    assertEquals("执行中", rejected.get("status"));
    body.put("rowVersion", 5);
    var resubmitted = taskAction(TASK, "process", body);
    assertEquals("待验收", resubmitted.get("status"));
    assertEquals(
        "",
        ((Map<?, ?>) ((Map<?, ?>) resubmitted.get("result")).get("acceptance")).get("decision"));
    var completed =
        taskAction(
            TASK,
            "accept",
            Map.of(
                "rowVersion",
                6,
                "decision",
                "accept",
                "score",
                5,
                "description",
                "复验通过",
                "attachments",
                attachment(PDF)));
    assertEquals("已完成", completed.get("status"));
    assertEquals(7, completed.get("rowVersion"));
    assertEquals(1L, count("eam_equipment_history"));
    var result = (Map<?, ?>) completed.get("result");
    var review = (Map<?, ?>) result.get("acceptance");
    assertEquals(Long.toString(USER), review.get("reviewerId"));
    assertEquals("验收人", review.get("reviewer"));
    assertEquals(1, ((List<?>) review.get("attachments")).size());
    assertEquals(1, ((List<?>) result.get("items")).size());
    assertEquals(1, ((List<?>) result.get("collaborators")).size());
    assertEquals(
        1, ((Number) ((Map<?, ?>) completed.get("statistics")).get("completed")).intValue());
  }

  @Test
  void taskPersonClearHasOnlyOneDriverProbeAndExecutionReadsDoNotGrowPerItem() {
    pendingAcceptance();
    // 同一DELETE对照：MP默认execute会向MySQL探测只读状态，旧JDBC的executeUpdate不会。
    selects(
        0,
        () ->
            db.update(
                "DELETE FROM eam_maintenance_task_person WHERE tenant_id=? AND task_id=? AND"
                    + " role_code='collaborator'",
                TENANT,
                TASK));
    selects(1, () -> taskPeople.clear(TENANT, TASK, List.of("collaborator")));
    var duplicate = new MaintenanceTask();
    duplicate.setId(TASK);
    duplicate.setTenantId(TENANT);
    duplicate.setCode("MAINT-REFERENCE");
    duplicate.setPlanId(PLAN);
    duplicate.setScheduleId(SCHEDULE);
    duplicate.setEquipmentId(EQUIPMENT);
    duplicate.setTypeId(TYPE);
    duplicate.setDueDate(LocalDate.now());
    duplicate.setSnapshot("{}");
    selects(1, () -> assertEquals(0, taskWrites.insertTask(duplicate)));
    assertEquals(1L, count("eam_maintenance_task"));

    var result = new MaintenanceExecutionResult();
    var values = new ArrayList<MaintenanceExecutionResult.Item>();
    for (int i = 0; i < 100; i++) {
      var item = new MaintenanceExecutionResult.Item();
      item.setId("composite:" + i);
      item.setValue("正常");
      values.add(item);
    }
    result.setItems(values);
    // 框架批次固定一次探测，不能随着项目数增长；真实数据库断言项目全部写入且顺序正确。
    selects(4, () -> executions.save(TENANT, TASK, result));
    assertEquals(
        100L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_execution_item WHERE tenant_id=? AND task_id=?",
            Long.class,
            TENANT,
            TASK));
    assertEquals(
        "composite:99",
        db.queryForObject(
            "SELECT item_key FROM eam_maintenance_execution_item WHERE tenant_id=? AND task_id=?"
                + " AND sort_no=99",
            String.class,
            TENANT,
            TASK));
  }

  @Test
  void typedTaskHttpAndInboxPreserveTheExistingJsonProjection() throws Exception {
    pendingAcceptance();
    db.update(
        "UPDATE eam_maintenance_task SET"
            + " snapshot=JSON_SET(snapshot,'$.legacySection',JSON_OBJECT('empty',NULL),'$.remark',NULL,'$.canExecute',TRUE,'$.result',JSON_OBJECT('forged',TRUE))"
            + " WHERE tenant_id=? AND id=?",
        TENANT,
        TASK);
    var raw =
        db.queryForMap("SELECT * FROM v_maintenance_task WHERE tenant_id=? AND id=?", TENANT, TASK);
    var expected = (ObjectNode) json.readTree(raw.get("snapshot").toString());
    for (var pair :
        Map.ofEntries(
                Map.entry("id", "id"),
                Map.entry("typeId", "type_id"),
                Map.entry("companyId", "company_id"),
                Map.entry("departmentId", "department_id"),
                Map.entry("planId", "plan_id"),
                Map.entry("equipmentId", "equipment_id"),
                Map.entry("ownerId", "owner_id"))
            .entrySet()) {
      expected.put(pair.getKey(), Objects.toString(raw.get(pair.getValue()), ""));
    }
    expected.put("code", raw.get("code").toString());
    expected.put("status", "待验收");
    expected.put("dueDate", raw.get("due_date").toString());
    expected.put("expiresDate", "");
    expected.put("rowVersion", 0);
    expected.put("createdAt", raw.get("created_at").toString().replace('T', ' '));
    expected.set("result", json.readTree(raw.get("result").toString()));
    expected.put("actualStartAt", "2026-11-01T08:00:00.000000");
    expected.put("actualEndAt", "2026-11-01T09:00:00.000000");
    expected.put("canExecute", false);
    expected.put("canAccept", true);
    expected.put("canDelete", false);
    expected.put("canPostpone", false);
    expected.set("customFields", json.createObjectNode());
    expected.set("customFieldLabels", json.createObjectNode());
    expected.put("customSchemaVersion", 0);
    expected.set("events", json.createArrayNode());
    expected.set(
        "statistics",
        json.readTree(
            """
            {"total":0,"completed":0,"abnormal":0,"completionRate":null,
             "completedItemIds":[],"abnormalItemIds":[],"submitted":true,"reliable":true}
            """));
    var mvc =
        MockMvcBuilders.standaloneSetup(
                new MaintenanceTaskController(tasks, lists), maintenanceController)
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    var response =
        mvc.perform(get("/api/v1/maintenance/tasks/" + TASK))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    assertEquals(expected, json.readTree(response.getContentAsByteArray()).path("data"));
    journal.notify(TENANT, TASK, List.of(USER, INACTIVE), "保养待执行", "保养设备", true);
    var oldInbox =
        db.queryForList(
            """
SELECT CAST(i.id AS CHAR) id,CAST(t.id AS CHAR) orderId,'maintenance' module,t.code orderNo,
  JSON_UNQUOTE(JSON_EXTRACT(t.snapshot,'$.equipmentName')) equipmentName,t.status,i.kind,
  i.title,i.message_key messageKey,i.message_args messageArgs,i.is_todo todo,i.done,
  i.read_at IS NOT NULL isRead,DATE_FORMAT(i.created_at,'%Y-%m-%d %H:%i:%s') time
FROM eam_maintenance_inbox i JOIN v_maintenance_task t
  ON t.id=i.task_id AND t.tenant_id=i.tenant_id
WHERE i.tenant_id=? AND i.user_id=? ORDER BY i.created_at DESC,i.id DESC LIMIT 300
""",
            TENANT, USER);
    var inboxResponse =
        mvc.perform(get("/api/v1/maintenance/inbox"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    assertEquals(
        json.readTree(json.writeValueAsBytes(NotificationMessages.render(oldInbox))),
        json.readTree(inboxResponse.getContentAsByteArray()).path("data"));
    assertEquals(1, oldInbox.size(), "收件人范围不能包含其他用户");
    assertEquals(1, expected.path("legacySection").size());
  }

  @Test
  void prefillKeepsAnswersButClearsExecutionEvidenceAndDistinguishesAbsentHistory()
      throws Exception {
    pendingAcceptance();
    var today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    db.update(
        "UPDATE eam_maintenance_task SET status='已完成',due_date=? WHERE tenant_id=? AND id=?",
        today.minusDays(1),
        TENANT,
        TASK);
    db.update(
        "UPDATE eam_maintenance_plan SET auto_fill='上次结果' WHERE tenant_id=? AND id=?",
        TENANT,
        PLAN);
    long standard = TYPE + 10;
    String itemKey = standard + ":lubricate";
    definitionStorage.insert(
        standard,
        TENANT,
        "standards",
        "PREFILL",
        "预填标准",
        ORG,
        USER,
        jsonText(
            Map.of(
                "items",
                List.of(Map.of("id", "lubricate", "typeId", Long.toString(TYPE), "name", "润滑")))));
    saveExecution(
        TENANT,
        TASK,
        jsonText(
            Map.of(
                "description",
                "上次处理",
                "items",
                List.of(
                    Map.of(
                        "id",
                        itemKey,
                        "value",
                        "12.50",
                        "abnormal",
                        true,
                        "resolved",
                        true,
                        "measure",
                        "旧措施",
                        "remark",
                        "保留备注",
                        "images",
                        fileReference(IMAGE))))));
    var original =
        db.queryForObject(
            "SELECT result FROM v_maintenance_task WHERE tenant_id=? AND id=?",
            String.class,
            TENANT,
            TASK);
    for (int day = 0; day < 3; day++) {
      if (day == 1) {
        saveExecution(TENANT, TASK, null);
      } else if (day == 2) {
        db.update(
            "UPDATE eam_maintenance_task SET status='已作废' WHERE tenant_id=? AND id=?",
            TENANT,
            TASK);
      }
      db.update(
          "UPDATE eam_maintenance_plan SET advance_days=? WHERE tenant_id=? AND id=?",
          day,
          TENANT,
          PLAN);
      definitionStorage.device(
          false,
          TENANT,
          SCHEDULE,
          PLAN,
          EQUIPMENT,
          TYPE,
          today.plusDays(day),
          today.plusDays(day),
          0,
          jsonText(
              Map.of(
                  "typeId",
                  Long.toString(TYPE),
                  "period",
                  1,
                  "unit",
                  "周",
                  "projectRefs",
                  List.of(Map.of("standardId", Long.toString(standard), "itemId", "lubricate")))));
      assertEquals(1, generation.generate(TENANT, PLAN));
      String result =
          db.queryForObject(
              "SELECT result FROM v_maintenance_task WHERE tenant_id=? AND schedule_id=? AND"
                  + " due_date=?",
              String.class,
              TENANT,
              SCHEDULE,
              today.plusDays(day));
      if (day == 0) {
        var value = json.readTree(result);
        var answer = value.path("items").get(0);
        assertEquals(itemKey, answer.path("id").asText());
        assertEquals("12.50", answer.path("value").asText());
        assertEquals("保留备注", answer.path("remark").asText());
        assertTrue(answer.path("abnormal").asBoolean());
        assertFalse(answer.path("resolved").asBoolean());
        assertEquals("", answer.path("measure").asText());
        assertEquals(0, answer.path("images").size());
        assertEquals("", value.path("startedAt").asText());
        assertEquals("", value.path("description").asText());
        assertEquals(
            original,
            db.queryForObject(
                "SELECT result FROM v_maintenance_task WHERE tenant_id=? AND id=?",
                String.class,
                TENANT,
                TASK));
      } else if (day == 1) {
        assertNotNull(result, "存在无执行的完成记录仍生成空执行模型");
        assertEquals(0, json.readTree(result).path("items").size());
      } else {
        assertEquals(null, result, "没有完成历史时不创建执行记录");
      }
      assertEquals(0, generation.generate(TENANT, PLAN));
    }
  }

  @Test
  void batchAcceptanceSortsLocksAndRollsBackEarlierRowsWhenLaterVersionConflicts() {
    pendingAcceptance();
    long second = TASK + 100;
    db.update(
        """
INSERT INTO eam_maintenance_task(id,tenant_id,code,plan_id,schedule_id,equipment_id,type_id,
  due_date,owner_id,status,snapshot)
SELECT ?,tenant_id,'MAINT-SECOND',plan_id,schedule_id,equipment_id,type_id,
  DATE_ADD(due_date,INTERVAL 1 DAY),owner_id,status,snapshot
FROM eam_maintenance_task WHERE tenant_id=? AND id=?
""",
        second,
        TENANT,
        TASK);
    db.update(
        """
INSERT INTO eam_maintenance_task_person(tenant_id,task_id,role_code,user_id,sort_no)
SELECT tenant_id,?,role_code,user_id,sort_no FROM eam_maintenance_task_person WHERE tenant_id=? AND task_id=?
""",
        second,
        TENANT,
        TASK);
    var first = new MaintenanceBatchAcceptance(TASK, 0, "accept", 3L, "通过", List.of());
    var stale = new MaintenanceBatchAcceptance(second, 1, "accept", 3L, "通过", List.of());
    assertEquals(
        409,
        assertThrows(ResponseStatusException.class, () -> tasks.batchAccept(List.of(stale, first)))
            .getStatusCode()
            .value());
    assertEquals(0L, count("eam_equipment_history"));
    assertEquals(0L, count("eam_maintenance_inbox"));
    assertEquals(
        2L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_task WHERE tenant_id=? AND status='待验收' AND"
                + " row_version=0",
            Long.class,
            TENANT));
    clearInvocations(taskWrites);
    tasks.batchAccept(
        List.of(new MaintenanceBatchAcceptance(second, 0, "accept", 3L, "通过", List.of()), first));
    var locks = inOrder(taskWrites);
    locks.verify(taskWrites).loadTask(TENANT, TASK, true);
    locks.verify(taskWrites).loadTask(TENANT, second, true);
    assertEquals(2L, count("eam_equipment_history"));
    assertEquals(
        2L,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_maintenance_task WHERE tenant_id=? AND status='已完成' AND"
                + " row_version=1",
            Long.class,
            TENANT));
  }

  private Map<String, Object> taskAction(long task, String action, Map<String, Object> body) {
    Class<? extends MaintenanceTaskCommand> type =
        switch (action) {
          case "start" -> MaintenanceTaskCommand.Start.class;
          case "process" -> MaintenanceTaskCommand.Process.class;
          case "accept" -> MaintenanceTaskCommand.Accept.class;
          case "suspend" -> MaintenanceTaskCommand.Suspend.class;
          case "resume" -> MaintenanceTaskCommand.Resume.class;
          case "transfer" -> MaintenanceTaskCommand.Transfer.class;
          case "void" -> MaintenanceTaskCommand.Void.class;
          default -> throw new IllegalArgumentException(action);
        };
    return json.convertValue(
        tasks.action(task, json.convertValue(body, type)),
        new TypeReference<Map<String, Object>>() {});
  }

  private void saveExecution(long tenant, long task, String content) {
    try {
      executions.save(
          tenant,
          task,
          content == null ? null : json.readValue(content, MaintenanceExecutionResult.class));
    } catch (JsonProcessingException e) {
      throw new AssertionError(e);
    }
  }

  private String jsonText(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new AssertionError(e);
    }
  }

  private static List<Map<String, Object>> fileReference(String id) {
    return List.of(Map.of("id", id, "url", "/api/v1/maintenance/files/" + id));
  }

  private Map<String, Object> spareStandard(long stock) {
    return json.convertValue(
        Map.of(
            "name",
            "备件标准",
            "code",
            "STOCK-STANDARD",
            "departmentId",
            Long.toString(ORG),
            "items",
            List.of(
                Map.of(
                    "id",
                    "stock-item",
                    "code",
                    "stock-item",
                    "name",
                    "检查",
                    "content",
                    "检查部位",
                    "typeId",
                    Long.toString(TYPE),
                    "valueType",
                    "文本",
                    "spareRequirements",
                    List.of(Map.of("stockId", Long.toString(stock), "quantity", "1.500"))))),
        new TypeReference<LinkedHashMap<String, Object>>() {});
  }

  private void stockView(String kind, PermissionScope scope) {
    String menu = PermissionService.maintenanceMenu(kind);
    when(permissions.allowed(menu, PermissionAction.VIEW)).thenReturn(true);
    when(permissions.maintenance(kind, PermissionAction.VIEW)).thenReturn(scope);
    when(permissions.companyAllowed(eq(menu), eq("查看"), anyLong()))
        .thenAnswer(call -> scope.all() || scope.companyIds().contains(call.getArgument(2)));
  }

  private void stocks() {
    db.update(
        "INSERT INTO eam_spare_stock(id,tenant_id,company_id,code,name,model,quantity)"
            + " VALUES(?,?,?,'STOCK-A',' 轴承 ',' M-1"
            + " ',0.125),(?,?,?,'STOCK-B','油杯','',2),(?,?,?,'STOCK-F','外租户','',1),(?,?,?,'STOCK-N','禁止','',0)",
        9007199254741661L,
        TENANT,
        ORG,
        9007199254741662L,
        TENANT,
        ORG + 1,
        9007199254741663L,
        TENANT + 1,
        ORG + 3,
        9007199254741664L,
        TENANT,
        ORG + 99);
  }

  private long updates() {
    return db.queryForObject(
        "SHOW SESSION STATUS LIKE 'Com_update'", (row, index) -> Long.parseLong(row.getString(2)));
  }

  private void pendingAcceptance() {
    db.update(
        "INSERT INTO eam_equipment(id,tenant_id,equipment_code,name,category,company,department)"
            + " VALUES(?,?,?,?,'分类','公司','部门')",
        EQUIPMENT,
        TENANT,
        "MAINT-EQ",
        "保养设备");
    definitionStorage.insert(TYPE, TENANT, "types", "MAINT-TYPE", "保养类型", ORG, USER, "{}");
    definitionStorage.insert(PLAN, TENANT, "plans", "MAINT-PLAN", "保养计划", ORG, USER, "{}");
    definitionStorage.device(
        true,
        TENANT,
        SCHEDULE,
        PLAN,
        EQUIPMENT,
        TYPE,
        LocalDate.now(),
        LocalDate.now(),
        0,
        "{\"projectRefs\":[]}");
    db.update(
        "INSERT INTO"
            + " eam_maintenance_task(id,tenant_id,code,plan_id,schedule_id,equipment_id,type_id,due_date,owner_id,status,snapshot)"
            + " VALUES(?,?,?,?,?,?,?,CURRENT_DATE,?,'待验收',?)",
        TASK,
        TENANT,
        "MAINT-REFERENCE",
        PLAN,
        SCHEDULE,
        EQUIPMENT,
        TYPE,
        DELETED,
        "{\"reviewMode\":\"整机验收\",\"calculation\":\"固定间隔\",\"equipmentName\":\"保养设备\",\"items\":[]}");
    db.update(
        "INSERT INTO eam_maintenance_task_person VALUES(?,?,'owner',?,0),(?,?,'reviewer',?,0)",
        TENANT,
        TASK,
        DELETED,
        TENANT,
        TASK,
        USER);
    saveExecution(
        TENANT,
        TASK,
        "{\"description\":\"保养处理记录\",\"startAt\":\"2026-11-01T08:00:00\",\"endAt\":\"2026-11-01T09:00:00\"}");
  }

  private static List<Map<String, Object>> attachment(String id) {
    return List.of(Map.of("url", "/api/v1/maintenance/files/" + id));
  }

  private static Map<String, Object> accept() {
    return Map.of("rowVersion", 0, "decision", "accept", "score", 3, "description", "验收说明");
  }

  private long count(String table) {
    return db.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE tenant_id IN (?,?)",
        Long.class,
        TENANT,
        TENANT + 1);
  }

  private void selects(long expected, Runnable action) {
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              long before = selectCount();
              action.run();
              assertEquals(expected, selectCount() - before);
            });
  }

  private long selectCount() {
    return db.queryForObject(
        "SHOW SESSION STATUS LIKE 'Com_select'", (row, index) -> Long.parseLong(row.getString(2)));
  }
}
