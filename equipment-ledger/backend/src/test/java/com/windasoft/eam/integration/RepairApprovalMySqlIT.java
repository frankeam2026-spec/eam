package com.windasoft.eam.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.common.workflow.WorkflowExpression;
import com.windasoft.eam.controller.repair.RepairOrderController;
import com.windasoft.eam.domain.repair.RepairCandidateStatus;
import com.windasoft.eam.domain.repair.RepairOrderStatus;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.knowledge.AiBusinessPlan;
import com.windasoft.eam.dto.repair.RepairAssistantRequest;
import com.windasoft.eam.dto.repair.RepairForm;
import com.windasoft.eam.dto.repair.RepairReadViews;
import com.windasoft.eam.dto.repair.RepairUpload;
import com.windasoft.eam.dto.system.PermissionScope;
import com.windasoft.eam.dto.workflow.WorkflowDefinition;
import com.windasoft.eam.dto.workflow.WorkflowDefinition.Node;
import com.windasoft.eam.entity.repair.RepairCollaborator;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.entity.system.SystemUser;
import com.windasoft.eam.repository.equipment.EquipmentSpareRepository;
import com.windasoft.eam.repository.repair.RepairCandidateRepository;
import com.windasoft.eam.repository.repair.RepairCollaboratorRepository;
import com.windasoft.eam.repository.repair.RepairInboxRepository;
import com.windasoft.eam.repository.repair.RepairMaterialRepository;
import com.windasoft.eam.repository.repair.RepairOrderRepository;
import com.windasoft.eam.repository.repair.RepairOrderMapper;
import com.windasoft.eam.repository.repair.RepairUploadRepository;
import com.windasoft.eam.repository.repair.RepairWorkflowRepository;
import com.windasoft.eam.repository.system.AuthorizationRepository;
import com.windasoft.eam.scheduler.experience.RepairPlanScheduler;
import com.windasoft.eam.scheduler.inspection.InspectionScheduler;
import com.windasoft.eam.scheduler.inventory.InventoryReservationCleanup;
import com.windasoft.eam.scheduler.knowledge.KnowledgeScheduler;
import com.windasoft.eam.scheduler.maintenance.MaintenanceScheduler;
import com.windasoft.eam.scheduler.system.NotificationScheduler;
import com.windasoft.eam.service.inventory.RequisitionService;
import com.windasoft.eam.service.repair.*;
import com.windasoft.eam.service.repair.RepairDetailService;
import com.windasoft.eam.service.system.*;
import com.windasoft.eam.service.workflow.*;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@EnabledIfEnvironmentVariable(named = "EAM_REPAIR_APPROVAL_TEST_URL", matches = ".+")
@Transactional
class RepairApprovalMySqlIT {
  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry p) {
    String url = System.getenv("EAM_REPAIR_APPROVAL_TEST_URL");
    if (url == null
        || !url.matches(
            "jdbc:mysql://127\\.0\\.0\\.1:3308/(?:eam_repair_approval_test_20261030|eam_workflow_test_20261117)(\\?.*)?"))
      throw new IllegalStateException("Requires isolated repair approval database");
    p.add("spring.datasource.url", () -> url);
    p.add("spring.datasource.username", () -> "root");
    p.add("spring.datasource.password", () -> "");
    p.add(
        "eam.upload.directory",
        () ->
            Path.of("../../.local-runtime/repair-quality-20261102/security-uploads")
                .toAbsolutePath()
                .normalize()
                .toString());
    p.add("eam.notification.secret-key", () -> Base64.getEncoder().encodeToString(new byte[32]));
  }

  @MockitoBean AuthContext auth;
  @MockitoBean PermissionService permissions;
  @MockitoBean NotificationScheduler notificationScheduler;
  @MockitoBean InspectionScheduler inspectionScheduler;
  @MockitoBean MaintenanceScheduler maintenanceScheduler;
  @MockitoBean InventoryReservationCleanup cleanup;
  @MockitoBean RepairPlanScheduler repairScheduler;
  @MockitoBean KnowledgeScheduler knowledgeScheduler;
  @Autowired JdbcTemplate db;
  @Autowired ObjectMapper json;
  @Autowired WorkflowTemplateService templates;
  @Autowired WorkflowRuntimeService runtime;
  @Autowired RepairOrderService orders;
  @Autowired RepairApprovalService approvals;
  @Autowired RepairWorkflowService repairWorkflow;
  @Autowired RepairOrderRepository repairs;
  @Autowired RequisitionService requisitions;
  @Autowired PlatformTransactionManager transactions;
  long actor = 73001L, fault, faultCause;

  @BeforeEach
  void fixture() {
    actor = 73001L;
    when(auth.tenantId()).thenReturn(10001L);
    when(auth.userId()).thenAnswer(i -> actor);
    when(auth.user())
        .thenAnswer(
            i -> {
              var u = new SystemUser();
              u.setId(actor);
              u.setTenantId(10001L);
              u.setOrgId(71003L);
              u.setDisplayName("approval tester");
              return u;
            });
    when(permissions.scope(eq("workflow"), any(PermissionAction.class)))
        .thenReturn(new PermissionScope(true, null, Set.of(), false));
    when(permissions.companyAllowed(eq("workflow"), anyString(), anyLong())).thenReturn(true);
    when(permissions.companyOfOrganization(any()))
        .thenAnswer(
            i -> {
              Long id = i.getArgument(0);
              return id != null && Set.of(71006L, 71007L).contains(id) ? 71006L : 71002L;
            });
    db.update(
        "INSERT INTO"
            + " eam_equipment(id,tenant_id,equipment_code,name,category,company,department,company_org_id,department_org_id,category_id)"
            + " VALUES(990410001,10001,'QA-APPROVAL','审批设备','测试分类','测试公司','测试部门',71002,71003,?)",
        db.queryForObject(
            "SELECT MIN(id) FROM eam_base_item WHERE tenant_id=10001 AND item_type='CATEGORY' AND"
                + " deleted=0",
            Long.class));
    fault =
        db.queryForObject(
            "SELECT MIN(id) FROM eam_base_item WHERE tenant_id=10001 AND item_type='FAULT_TYPE' AND"
                + " deleted=0 AND status=1",
            Long.class);
    // The isolated approval database has no guaranteed FAULT_CAUSE seed; processing requires
    // a real tenant-owned dictionary reference, so create one as part of this rolled-back fixture.
    faultCause = com.baomidou.mybatisplus.core.toolkit.IdWorker.getId();
    db.update(
        "INSERT INTO"
            + " eam_base_item(id,tenant_id,item_type,code,name,parent_id,decimal_precision,sort_no,status,deleted)"
            + " VALUES(?,10001,'FAULT_CAUSE',?,'测试故障原因',NULL,0,999,1,0)",
        faultCause,
        "QA_CAUSE_" + faultCause);
  }

  WorkflowDefinition publish(String business, String mode, String company) {
    var d =
        templates.save(
            new WorkflowDefinition(
                null,
                0,
                "审批回归",
                business,
                company,
                "",
                null,
                "DRAFT",
                List.of(
                    new Node(
                        "start", "START", "提交", "approve", "ANY", List.of(), List.of(), List.of()),
                    new Node(
                        "approve",
                        "APPROVAL",
                        "主管审批",
                        "end",
                        mode,
                        company.equals("71002") ? List.of("73001", "73002") : List.of("990410002"),
                        List.of(),
                        List.of()),
                    new Node("end", "END", "结束", null, "ANY", List.of(), List.of(), List.of()))));
    return templates.publish(Long.parseLong(d.id()), d.rowVersion());
  }

  void enable() {
    var v = templates.approvalSetting(71002);
    templates.approvalSetting(71002, true, v.rowVersion());
  }

  RepairForm form() {
    return new RepairForm(
        "QA-APPROVAL",
        "审批设备",
        "",
        fault,
        "紧急",
        "测试故障",
        "不可信前端人员",
        null,
        null,
        null,
        json.createArrayNode(),
        json.createObjectNode(),
        db.queryForObject(
            "SELECT published_version FROM eam_business_schema WHERE tenant_id=10001 AND"
                + " object_key='repair_report'",
            Integer.class), "故障");
  }

  RepairForm reportForm(String status) {
    var f = form();
    return new RepairForm(f.equipmentCode(), f.equipmentName(), f.department(), null,
        f.severity(), f.description(), f.reporter(), f.assignee(), f.repairAction(),
        f.downtimeMinutes(), f.attachments(), f.customFields(), f.customSchemaVersion(), status);
  }

  @Test
  void reportWithoutFaultTypeSynchronizesLedgerAndPreservesSnapshot() {
    var result = orders.create(reportForm("带病运行"));
    assertEquals("带病运行", result.equipmentStatus());
    assertEquals("", result.faultTypeId());
    assertEquals("带病运行", db.queryForObject(
        "SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
    assertEquals(1, db.queryForObject(
        "SELECT row_version FROM eam_equipment WHERE id=990410001", Integer.class));
    var updated = orders.update(Long.parseLong(result.id()), reportForm("故障"), result.rowVersion());
    assertEquals("故障", updated.equipmentStatus());
    assertEquals("故障", db.queryForObject(
        "SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
    assertThrows(ResponseStatusException.class,
        () -> orders.update(Long.parseLong(result.id()), reportForm("带病运行"), result.rowVersion()));
    assertEquals("故障", db.queryForObject(
        "SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
  }

  @Test
  void invalidReportStateAndPermissionDenialDoNotChangeLedger() {
    var previous = db.queryForObject(
        "SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class);
    for (String state : new String[] {null, "", "正常", "维修中"})
      assertThrows(IllegalArgumentException.class, () -> orders.create(reportForm(state)));
    doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(permissions)
        .checkRepair(any(RepairOrder.class), eq(PermissionAction.REPORT));
    assertThrows(ResponseStatusException.class, () -> orders.create(reportForm("故障")));
    assertEquals(previous, db.queryForObject(
        "SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
  }

  long create() {
    var result = orders.create(form());
    return Long.parseLong(result.id());
  }

  Map<String, Object> instance(long id) {
    return db.queryForMap(
        "SELECT * FROM wf_instance WHERE tenant_id=10001 AND business_type='repair_report' AND"
            + " business_id=? ORDER BY round_no DESC LIMIT 1",
        id);
  }

  long n(Map<String, Object> m, String k) {
    return ((Number) m.get(k)).longValue();
  }

  void act(long id, boolean approve) {
    var i = instance(id);
    long task =
        db.queryForObject(
            "SELECT id FROM wf_approval WHERE tenant_id=10001 AND instance_id=? AND user_id=? AND"
                + " state='PENDING'",
            Long.class,
            n(i, "id"),
            actor);
    runtime.act(n(i, "id"), task, n(i, "row_version"), approve, "测试意见");
  }

  @Test
  void generatesUppercaseWorkOrderNumberAndPersistsIt() {
    var result = orders.create(form());
    assertTrue(result.orderNo().matches("WX-[0-9]{6}-[0-9]{4,}"), result.orderNo());
    assertEquals(result.orderNo(), repairs.find(10001, Long.parseLong(result.id())).getOrderNo());
  }

  @Test
  void optionalCompanyAndPublishedButNotEnabledKeepExistingPath() {
    publish("repair_report", "ANY", "71002");
    long id = create();
    var row = repairs.find(10001, id);
    assertEquals("EXEMPT", row.getApprovalGate());
    assertEquals("待派工", row.getStatus());
    assertEquals(row.getReportedAt(), row.getApprovalReadyAt());
    assertEquals(
        0,
        db.queryForObject(
            "SELECT COUNT(*) FROM wf_instance WHERE business_id=?", Integer.class, id));
  }

  @Test
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  void enablingWithoutTemplateRollsBackTheEntireSubmission() {
    long count =
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_repair_order WHERE tenant_id=10001", Long.class);
    String previousState = db.queryForObject(
        "SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class);
    try {
      var transaction = new TransactionTemplate(transactions);
      assertThrows(
          IllegalArgumentException.class,
          () ->
              transaction.execute(
                  s -> {
                    enable();
                    return create();
                  }));
      assertEquals(previousState, db.queryForObject(
          "SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
      assertEquals(0, db.queryForObject(
          "SELECT row_version FROM eam_equipment WHERE id=990410001", Integer.class));
      assertEquals(
          count,
          db.queryForObject(
              "SELECT COUNT(*) FROM eam_repair_order WHERE tenant_id=10001", Long.class));
      assertEquals(
          0,
          db.queryForObject(
              "SELECT COUNT(*) FROM wf_binding WHERE tenant_id=10001 AND company_id=71002 AND"
                  + " business_type='repair_report'",
              Integer.class));
    } finally {
      db.update("DELETE FROM eam_equipment WHERE tenant_id=10001 AND id=990410001");
    }
  }

  @Test
  void stoppingTemplateDoesNotDisableTheCompanyRequirement() {
    var d = publish("repair_report", "ANY", "71002");
    enable();
    templates.disable(Long.parseLong(d.id()), d.rowVersion());
    assertThrows(IllegalArgumentException.class, this::create);
  }

  @Test
  void anyApprovalReleasesDispatchAndRoutesOnlyRepairTodos() throws Exception {
    publish("repair_report", "ANY", "71002");
    enable();
    long id = create();
    var row = repairs.find(10001, id);
    assertEquals("审批中", row.getStatus());
    assertNull(row.getApprovalReadyAt());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            repairWorkflow.action(
                id,
                repairs.find(10001, id).getRowVersion(),
                json.readTree("{\"action\":\"dispatch\",\"userIds\":[\"73001\"]}")));
    assertEquals(
        2,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_repair_inbox WHERE order_id=? AND kind='报修审批' AND done=0",
            Integer.class,
            id));
    assertEquals(
        0,
        db.queryForObject("SELECT COUNT(*) FROM inv_inbox WHERE document_id=?", Integer.class, id));
    act(id, true);
    row = repairs.find(10001, id);
    assertEquals("待派工", row.getStatus());
    assertNotNull(row.getApprovalReadyAt());
    assertFalse(row.getApprovalReadyAt().isBefore(row.getReportedAt()));
    assertEquals(
        0,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_repair_inbox WHERE order_id=? AND is_todo=1 AND done=0",
            Integer.class,
            id));
    assertThrows(
        IllegalArgumentException.class,
        () -> orders.update(id, form(), repairs.find(10001, id).getRowVersion()));
    var dispatched =
        repairWorkflow.action(
            id,
            repairs.find(10001, id).getRowVersion(),
            json.readTree("{\"action\":\"dispatch\",\"userIds\":[\"73001\"]}"));
    assertEquals("待接单", dispatched.getStatus());
  }

  @Test
  void allApprovalRejectWithdrawAndResubmitKeepRoundsAndVersion() {
    publish("repair_report", "ALL", "71002");
    enable();
    long id = create();
    act(id, true);
    assertEquals("审批中", repairs.find(10001, id).getStatus());
    actor = 73002L;
    act(id, false);
    assertEquals("待提交", repairs.find(10001, id).getStatus());
    actor = 73001L;
    doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
        .when(permissions)
        .checkRepair(any(), eq(PermissionAction.EDIT));
    orders.update(id, form(), repairs.find(10001, id).getRowVersion());
    verify(permissions, atLeastOnce()).checkRepair(any(), eq(PermissionAction.REPORT));
    assertEquals(
        1,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_repair_inbox WHERE order_id=? AND kind='报修待修改' AND done=0",
            Integer.class,
            id));
    approvals.submit(id, repairs.find(10001, id).getRowVersion());
    assertEquals(
        0,
        db.queryForObject(
            "SELECT COUNT(*) FROM eam_repair_inbox WHERE order_id=? AND kind='报修待修改' AND done=0",
            Integer.class,
            id));
    assertEquals(2, n(instance(id), "round_no"));
    var i = instance(id);
    actor = 73002L;
    assertThrows(
        ResponseStatusException.class, () -> runtime.withdraw(n(i, "id"), n(i, "row_version")));
    actor = 73001L;
    runtime.withdraw(n(i, "id"), n(i, "row_version"));
    assertEquals("待提交", repairs.find(10001, id).getStatus());
    assertThrows(ResponseStatusException.class, () -> approvals.submit(id, 0));
  }

  @Test
  void turningCompanyOffNeverReleasesExistingPendingOrder() {
    publish("repair_report", "ANY", "71002");
    enable();
    long id = create();
    var s = templates.approvalSetting(71002);
    templates.approvalSetting(71002, false, s.rowVersion());
    assertThrows(
        IllegalArgumentException.class, () -> approvals.requireReleased(repairs.find(10001, id)));
    assertEquals("审批中", repairs.find(10001, id).getStatus());
    assertEquals("EXEMPT", repairs.find(10001, create()).getApprovalGate());
    act(id, true);
    assertEquals("待派工", repairs.find(10001, id).getStatus());
  }

  @Test
  void companySettingsEnforcePermissionAndOptimisticVersion() {
    when(permissions.companyAllowed(eq("workflow"), anyString(), eq(71006L))).thenReturn(false);
    assertThrows(ResponseStatusException.class, () -> templates.approvalSetting(71006, true, -1));
    enable();
    assertThrows(IllegalArgumentException.class, () -> templates.approvalSetting(71002, false, -1));
    when(auth.tenantId()).thenReturn(99999L);
    assertThrows(IllegalArgumentException.class, () -> approvals.requireActive(990410001));
  }

  @Test
  void repairVariableCatalogSupportsTypedDynamicBranches() {
    var fields = new WorkflowVariables().catalog("repair_report");
    assertTrue(fields.containsKey("severity"));
    assertFalse(fields.containsKey("warehouseId"));
    var expression =
        WorkflowExpression.parse("severity == \"紧急\" AND departmentId == 71003", fields);
    assertTrue(
        WorkflowExpression.test(expression, Map.of("severity", "紧急", "departmentId", 71003L))
            .matched());
  }

  @Test
  void companiesUseTheirOwnTemplateAndAssignedApproversOnly() {
    var a = publish("repair_report", "ANY", "71002");
    enable();
    long first = create();
    db.update(
        "INSERT INTO eam_sys_user(id,tenant_id,account,display_name,org_id)"
            + " VALUES(990410002,10001,'QA-APPROVAL-B','B公司审批人',71007)");
    var b = publish("repair_report", "ANY", "71006");
    var setting = templates.approvalSetting(71006);
    templates.approvalSetting(71006, true, setting.rowVersion());
    db.update(
        "UPDATE eam_equipment SET company_org_id=71006,department_org_id=71007 WHERE id=990410001");
    long second = create();
    assertEquals(a.versionId(), instance(first).get("version_id").toString());
    assertEquals(b.versionId(), instance(second).get("version_id").toString());
    var i = instance(first);
    long task =
        db.queryForObject(
            "SELECT id FROM wf_approval WHERE instance_id=? AND user_id=73001",
            Long.class,
            n(i, "id"));
    actor = 990410002L;
    assertThrows(
        ResponseStatusException.class,
        () -> runtime.act(n(i, "id"), task, n(i, "row_version"), true, "越权测试"));
    act(second, true);
    assertEquals("待派工", repairs.find(10001, second).getStatus());
    assertEquals("审批中", repairs.find(10001, first).getStatus());
  }

  @Test
  void editingAnExemptOrderCannotMoveItIntoACompanyRequiringApproval() {
    long id = create();
    templates.approvalSetting(71006, true, -1);
    db.update(
        "UPDATE eam_equipment SET company_org_id=71006,department_org_id=71007 WHERE id=990410001");
    assertThrows(
        IllegalArgumentException.class,
        () -> orders.update(id, form(), repairs.find(10001, id).getRowVersion()));
    assertEquals(71002L, repairs.find(10001, id).getCompanyOrgId());
  }

  @Autowired RepairCandidateRepository candidates;
  @Autowired RepairInboxRepository inboxes;
  @Autowired RepairCollaboratorRepository collaborators;
  @Autowired RepairMaterialRepository materials;
  @Autowired EquipmentSpareRepository spares;
  @Autowired RepairRelationsService relationService;
  @Autowired RepairQueryService repairQueries;
  @Autowired RepairOrderController repairController;
  @Autowired RepairOrderMapper repairMapper;

  @Test
  void repairListOffersClaimOnlyToCurrentCandidatesAndClearsTheFlagAfterClaim() throws Exception {
    long mine = create(), other = create();
    db.update(
        "UPDATE eam_repair_order SET status=? WHERE tenant_id=10001 AND id IN (?,?)",
        RepairOrderStatus.PENDING_CLAIM.code(), mine, other);
    candidates.addCandidate(993112081L, 10001, mine, 73001);
    candidates.addCandidate(993112082L, 10001, other, 73002);
    candidates.addCandidate(993112083L, 10002, other, 73001);
    var params = Map.of("keyword", "QA-APPROVAL", "size", "20");

    long before = counter("Com_select");
    var projected = repairMapper.selectListPage(
        new Page<>(1, 20, false),
        new LambdaQueryWrapper<RepairOrder>()
            .eq(RepairOrder::getTenantId, 10001)
            .in(RepairOrder::getId, mine, other),
        actor, RepairOrderStatus.PENDING_CLAIM.code(), RepairCandidateStatus.PENDING_CLAIM.code());
    assertEquals(1, counter("Com_select") - before);
    assertEquals(2, projected.getRecords().size());

    var page = repairController.list(params);
    var rows = page.data().stream().filter(row -> row.canClaim()).map(row -> row.id()).toList();
    assertEquals(List.of(Long.toString(mine)), rows);
    assertTrue(page.data().stream().anyMatch(row -> row.id().equals(Long.toString(other)) && !row.canClaim()));
    assertEquals(2, page.page().total());

    repairWorkflow.action(mine, repairs.find(10001, mine).getRowVersion(),
        json.readTree("{\"action\":\"claim\"}"));
    var refreshed = repairController.list(params).data().stream()
        .filter(row -> row.id().equals(Long.toString(mine))).findFirst().orElseThrow();
    assertEquals(RepairOrderStatus.PROCESSING.code(), refreshed.status());
    assertFalse(refreshed.canClaim());
  }

  @Test
  void candidateClaimKeepsTenantAndUsesOneAtomicUpdate() {
    long order = create();
    candidates.addCandidate(993112001L, 10001, order, 73001);
    candidates.addCandidate(993112002L, 10001, order, 73002);
    candidates.addCandidate(993112003L, 10002, order, 73001);
    long before = counter("Com_update");
    candidates.claim(10001, order, 73001);
    assertEquals(1, counter("Com_update") - before);
    assertEquals(0, candidates.candidate(10001, order, 73001));
    assertEquals(1, candidates.candidate(10002, order, 73001));
    assertEquals(
        Set.of("已接单", "已由他人接单"),
        candidates.candidates(10001, order).stream()
            .map(RepairReadViews.Candidate::status)
            .collect(Collectors.toSet()));
    candidates.clearCandidates(10001, order);
    assertEquals(1, candidates.candidate(10002, order, 73001));
  }

  @Test
  void todoClosureSeparatesWarehouseAndApprovalAndKeepsRecipientScope() {
    long order = create();
    inboxes.inbox(993112011, 10001, 73001, order, "待出库", "仓库", true);
    inboxes.inbox(993112012, 10001, 73001, order, "待接单", "接单", true);
    inboxes.inbox(993112013, 10001, 73001, order, "报修待修改", "修改", true);
    inboxes.closeTodos(10002, order);
    assertEquals(
        0,
        db.queryForObject(
            "SELECT SUM(done) FROM eam_repair_inbox WHERE id BETWEEN 993112011 AND 993112013",
            Integer.class));
    inboxes.closeApprovalReturnTodos(10001, order);
    assertEquals(
        1,
        db.queryForObject("SELECT done FROM eam_repair_inbox WHERE id=993112013", Integer.class));
    inboxes.closeTodos(10001, order);
    assertEquals(
        0,
        db.queryForObject("SELECT done FROM eam_repair_inbox WHERE id=993112011", Integer.class));
    assertEquals(0, inboxes.markRead(10001, 73002, 993112011));
    assertEquals(1, inboxes.markRead(10001, 73001, 993112011));
    inboxes.closeIssueTodos(10001, order);
    assertEquals(
        1,
        db.queryForObject("SELECT done FROM eam_repair_inbox WHERE id=993112011", Integer.class));
    assertNotNull(
        db.queryForObject(
            "SELECT message_args FROM eam_repair_inbox WHERE id=993112011", String.class));
  }

  @Test
  void collaboratorReplacePreservesOtherOrderAndRejectsForeignKeysBeforeDelete() {
    long first = create(), second = create();
    var row = repairs.find(10001, first);
    row.setCollaboratorsJson("[{\"id\":\"73001\",\"name\":\"甲\",\"extra\":\"兼容字段\"}]");
    relationService.saveProcessing(row);
    var other = repairs.find(10001, second);
    other.setCollaboratorsJson("[{\"id\":\"73002\",\"name\":\"乙\"}]");
    relationService.saveProcessing(other);
    assertEquals("甲", collaborators.list(10001, List.of(first)).getFirst().getNameSnapshot());
    assertTrue(collaborators.list(10002, List.of(first)).isEmpty());
    var wrong = new RepairCollaborator();
    wrong.setTenantId(10002L);
    wrong.setOrderId(first);
    assertThrows(
        IllegalArgumentException.class, () -> collaborators.replace(10001, first, List.of(wrong)));
    assertEquals(1, collaborators.list(10001, List.of(first)).size());
    row.setCollaboratorsJson("[]");
    relationService.saveProcessing(row);
    assertTrue(collaborators.list(10001, List.of(first)).isEmpty());
    assertEquals(1, collaborators.list(10001, List.of(second)).size());
  }

  @Test
  void legacyMaterialConsumptionAndSpareRemovalRemainAtomic() {
    long order = create();
    db.update(
        "INSERT INTO eam_spare_stock(id,tenant_id,company_id,code,name,model,quantity)"
            + " VALUES(993112021,10001,71002,'QA-LEGACY','旧轴承','M',10)");
    db.update(
        "INSERT INTO"
            + " eam_repair_material(id,tenant_id,order_id,stock_id,applicant_id,quantity,issued_quantity,installed_quantity,status,created_at)"
            + " VALUES(993112022,10001,?,993112021,73001,2,2,0,'已出库',NOW())",
        order);
    assertNull(materials.lockMaterial(10002, 993112022, order));
    assertEquals(0, materials.consume(10001, 993112022, new BigDecimal("3")));
    assertEquals(1, materials.consume(10001, 993112022, new BigDecimal("1.25")));
    assertEquals(0, materials.consume(10001, 993112022, new BigDecimal("1")));
    assertEquals(0, materials.consume(10002, 993112022, new BigDecimal("0.1")));
    assertEquals(993112021L, materials.lockMaterial(10001, 993112022, order).getStockId());
    spares.install(993112023, 10001, 990410001, 993112021, order, new BigDecimal("1.25"));
    var row =
        spares.installed(10001, 990410001).stream()
            .filter(x -> x.getId().equals("993112023"))
            .findFirst()
            .orElseThrow();
    assertEquals(0, row.getQuantity().compareTo(new BigDecimal("1.25")));
    assertEquals("旧轴承", row.getName());
    assertEquals(0, spares.remove(10002, 990410001, 993112023));
    assertEquals(1, spares.remove(10001, 990410001, 993112023));
    assertEquals(0, spares.remove(10001, 990410001, 993112023));
  }

  @Test
  void assistantUsesRepairListAuthorizationAndRejectsInvalidDomain() throws Exception {
    long id = create();
    doAnswer(
            call -> {
              LambdaQueryWrapper<RepairOrder> q = call.getArgument(0);
              q.eq(RepairOrder::getId, id);
              return null;
            })
        .when(permissions)
        .filterRepair(any());
    var plan =
        AiBusinessPlan.parse(json.readTree("{\"domain\":\"repair\",\"operation\":\"COUNT\"}"));
    var request = new RepairAssistantRequest(plan, null, 1, 20, LocalDateTime.now(), null, null);
    assertEquals(1, ((Number) repairQueries.queryAssistant(request).get("value")).intValue());
    doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN))
        .when(permissions)
        .require("repair", PermissionAction.VIEW);
    assertThrows(ResponseStatusException.class, () -> repairQueries.queryAssistant(request));
  }

  private long counter(String name) {
    return Long.parseLong(
        db.queryForList("SHOW SESSION STATUS LIKE '" + name + "'")
            .getFirst()
            .get("Value")
            .toString());
  }

  @Test
  void auditInsertsStillUseDatabaseClock() {
    long order = create();
    try {
      db.execute("SET timestamp=1000000000");
      candidates.addCandidate(993112031, 10001, order, 73001);
      inboxes.inbox(993112032, 10001, 73001, order, "待接单", "时钟", true);
      assertEquals(
          db.queryForObject("SELECT NOW()", Timestamp.class),
          db.queryForObject(
              "SELECT created_at FROM eam_repair_candidate WHERE id=993112031", Timestamp.class));
      assertEquals(
          db.queryForObject("SELECT NOW()", Timestamp.class),
          db.queryForObject(
              "SELECT created_at FROM eam_repair_inbox WHERE id=993112032", Timestamp.class));
    } finally {
      db.execute("SET timestamp=0");
    }
  }

  @Test
  void inboxTypedProjectionKeepsOriginalJsonShape() throws Exception {
    long order = create();
    inboxes.inbox(993112041, 10001, 73001, order, "未知历史消息", "旧标题", true);
    var old =
        db.queryForList(
            "SELECT CAST(i.id AS CHAR) id,CAST(i.order_id AS CHAR)"
                + " orderId,i.kind,i.title,i.message_key messageKey,i.message_args"
                + " messageArgs,i.is_todo todo,i.done,i.read_at IS NOT NULL"
                + " isRead,DATE_FORMAT(i.created_at,'%Y-%m-%d %H:%i:%s') time,r.order_no"
                + " orderNo,r.equipment_name equipmentName,r.status FROM eam_repair_inbox i JOIN"
                + " eam_repair_order r ON r.id=i.order_id AND r.tenant_id=i.tenant_id WHERE"
                + " i.tenant_id=10001 AND i.user_id=73001 AND r.deleted=0 ORDER BY i.created_at"
                + " DESC,i.id DESC LIMIT 300");
    // 比较实际HTTP JSON；JDBC的Integer/Long包装差异不改变JSON数字契约。
    assertEquals(
        json.readTree(json.writeValueAsString(old)),
        json.readTree(json.writeValueAsString(inboxes.inboxRows(10001, 73001))));
  }

  @Autowired RepairWorkflowRepository workflowQueries;
  @Autowired AuthorizationRepository authorization;

  @Test
  void parameterizedParticipationAndDispatchQueriesKeepExistingMeaning() {
    long order = create(), user = 993112055;
    assertFalse(authorization.personalRepairAccess(10001, user));
    candidates.addCandidate(993112056, 10001, order, user);
    assertTrue(authorization.personalRepairAccess(10001, user));
    assertFalse(authorization.personalRepairAccess(10002, user));
    candidates.claim(10001, order, user);
    assertFalse(authorization.personalRepairAccess(10001, user));
    assertFalse(workflowQueries.users(10001).isEmpty());
    assertTrue(workflowQueries.users(10001).stream().allMatch(row -> row.unfinished() >= 0));
  }

  @Autowired RepairFileService repairFiles;
  @Autowired RepairFileStorage repairStorage;
  @Autowired RepairUploadRepository uploadRecords;

  @Test
  void registeredForeignFileCannotBeReboundOrDownloadedThroughForgedLocalRelation()
      throws Exception {
    when(auth.tenantId()).thenReturn(10002L);
    var file =
        repairFiles.upload(
            new RepairUpload(
                "security.txt",
                "text/plain",
                6,
                false,
                new ByteArrayInputStream("secret".getBytes(StandardCharsets.UTF_8))));
    try {
      when(auth.tenantId()).thenReturn(10001L);
      assertEquals(10002L, uploadRecords.ownership(file.id()).getTenantId());
      var f = form();
      var metadata = json.createArrayNode();
      metadata
          .addObject()
          .put("id", file.id())
          .put("name", file.name())
          .put("url", file.url())
          .put("size", file.size())
          .put("contentType", file.contentType());
      var request =
          new RepairForm(
              f.equipmentCode(),
              f.equipmentName(),
              f.department(),
              f.faultTypeId(),
              f.severity(),
              f.description(),
              f.reporter(),
              f.assignee(),
              f.repairAction(),
              f.downtimeMinutes(),
              metadata,
              f.customFields(),
              f.customSchemaVersion(), "故障");
      long order = create();
      // 模拟已有伪造关联；文件原归属仍是另一个租户，下载不能只信新关系。
      db.update(
          "INSERT INTO eam_repair_report_file(tenant_id,order_id,sort_no,file_id)"
              + " VALUES(10001,?,0,?)",
          order,
          file.id());
      assertThrows(IllegalArgumentException.class, () -> repairFiles.download(file.id()));
      assertThrows(IllegalArgumentException.class, () -> orders.create(request));
    } finally {
      repairStorage.remove(file.id(), ".txt");
    }
  }

  @Test
  void nonRelationStateTransitionDoesNotRewriteAttachmentRows() throws Exception {
    long order = create();
    candidates.addCandidate(993112070, 10001, order, 73001);
    db.update("UPDATE eam_repair_order SET status='待接单' WHERE tenant_id=10001 AND id=?", order);
    // 以真实关系写入次数为依据，接单可更新工单/候选/消息，但不应删除、重插附件或协同关系。
    long before = counter("Com_delete");
    repairWorkflow.action(
        order, repairs.find(10001, order).getRowVersion(), json.readTree("{\"action\":\"claim\"}"));
    assertEquals(0, counter("Com_delete") - before);
  }

  @Autowired RepairDetailService detailQueries;

  @Test
  void typedApprovalHistoryPreservesProviderWireContract() throws Exception {
    publish("repair_report", "ANY", "71002");
    enable();
    long id = create();
    var original = runtime.history("repair_report", id);
    var actual = detailQueries.detail(id).approvalRounds();
    assertEquals(
        json.readTree(json.writeValueAsString(original)),
        json.readTree(json.writeValueAsString(actual)));
  }

  @Test
  void processingStillSavesOwnRelationsAndPreservesReportAttachments() throws Exception {
    long id = create();
    db.update("UPDATE eam_repair_order SET status='处理中',assignee_user_id=73001 WHERE id=?", id);
    db.update(
        "INSERT INTO eam_repair_report_file(tenant_id,order_id,sort_no,file_id,name_snapshot)"
            + " VALUES(10001,?,0,'historical-test-reference','历史文件')",
        id);
    var body =
        json.createObjectNode()
            .put("action", "process")
            .put("content", "已处理并确认")
            .put("repairMethod", "自修")
            .put("faultTypeId", fault);
    body.put("faultCauseId", faultCause);
    body.put(
        "processingResultId",
        db.queryForObject(
            "SELECT MIN(id) FROM eam_base_item WHERE tenant_id=10001 AND item_type='PROCESS_RESULT'"
                + " AND status=1 AND deleted=0",
            Long.class));
    body.set("collaboratorIds", json.valueToTree(List.of("73001")));
    body.set("attachments", json.createArrayNode());
    body.set("customFields", json.createObjectNode());
    body.put(
        "customSchemaVersion",
        db.queryForObject(
            "SELECT published_version FROM eam_business_schema WHERE tenant_id=10001 AND"
                + " object_key='repair_process'",
            Integer.class));
    repairWorkflow.action(id, repairs.find(10001, id).getRowVersion(), body);
    assertEquals(1, collaborators.list(10001, List.of(id)).size());
    assertEquals(
        "historical-test-reference",
        db.queryForObject(
            "SELECT file_id FROM eam_repair_report_file WHERE tenant_id=10001 AND order_id=?",
            String.class,
            id));
  }
  long pendingAcceptance() {
    long id = create();
    db.update("UPDATE eam_repair_order SET status='待验收',assignee_user_id=73001 WHERE id=?", id);
    when(permissions.canAccept(any(SystemUser.class), any(RepairOrder.class))).thenReturn(true);
    return id;
  }

  com.fasterxml.jackson.databind.node.ObjectNode review(String action, String status) {
    var body = json.createObjectNode().put("action", action).put("score", 5).put("comment", "验收状态同步");
    if (status != null) body.put("equipmentStatus", status);
    return body;
  }

  @Test
  void acceptanceAndReturnSynchronizeAllThreeEquipmentStatesAndKeepReportSnapshot() {
    for (String action : List.of("accept", "reject", "return")) {
      for (String status : List.of("正常", "带病运行", "故障")) {
        long id = pendingAcceptance();
        int version = repairs.find(10001, id).getRowVersion();
        var result = repairWorkflow.action(id, version, review(action, status));
        assertEquals(action.equals("accept") ? "已完成" : "处理中", result.getStatus());
        assertEquals(status, db.queryForObject("SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
        assertEquals("故障", repairs.find(10001, id).getEquipmentStatus());
        assertEquals(status, db.queryForObject("SELECT JSON_UNQUOTE(JSON_EXTRACT(details_json,'$.equipmentStatus')) FROM eam_repair_event WHERE order_id=? AND action=? ORDER BY id DESC LIMIT 1", String.class, id, action.equals("accept") ? "验收通过" : "验收打回"));
        assertThrows(ResponseStatusException.class, () -> repairWorkflow.action(id, version, review(action, "正常")));
        assertEquals(status, db.queryForObject("SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
      }
    }
  }

  @Test
  void acceptanceRejectsMissingInvalidStateAndUnauthorizedCallerBeforeUpdatingEquipment() {
    long id = pendingAcceptance();
    int version = repairs.find(10001, id).getRowVersion();
    int equipmentVersion = db.queryForObject("SELECT row_version FROM eam_equipment WHERE id=990410001", Integer.class);
    for (String status : new String[] {null, "", "维修中", "正常 ", "报废"}) {
      assertThrows(com.windasoft.eam.common.FieldValidationException.class,
          () -> repairWorkflow.action(id, version, review("accept", status)));
    }
    when(permissions.canAccept(any(SystemUser.class), any(RepairOrder.class))).thenReturn(false);
    assertThrows(ResponseStatusException.class, () -> repairWorkflow.action(id, version, review("accept", "正常")));
    assertEquals("故障", db.queryForObject("SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
    assertEquals(equipmentVersion, db.queryForObject("SELECT row_version FROM eam_equipment WHERE id=990410001", Integer.class));
    assertEquals("待验收", repairs.find(10001, id).getStatus());
  }

  @Test
  void lateAcceptanceAttachmentFailureRollsBackEquipmentVersionAndOrder() {
    long id = pendingAcceptance();
    int version = repairs.find(10001, id).getRowVersion();
    int equipmentVersion = db.queryForObject("SELECT row_version FROM eam_equipment WHERE id=990410001", Integer.class);
    var transaction = new TransactionTemplate(transactions);
    transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_NESTED);
    var body = review("accept", "正常");
    body.set("attachments", json.createArrayNode().add(json.createObjectNode().put("id", "missing-acceptance-file")));
    var invalid = assertThrows(com.windasoft.eam.common.LocalizedArgumentException.class,
        () -> transaction.execute(s -> repairWorkflow.action(id, version, body)));
    assertEquals("server.repair.message0038", invalid.messageRef().key());
    assertEquals("故障", db.queryForObject("SELECT equipment_status FROM eam_equipment WHERE id=990410001", String.class));
    assertEquals(equipmentVersion, db.queryForObject("SELECT row_version FROM eam_equipment WHERE id=990410001", Integer.class));
    assertEquals("待验收", repairs.find(10001, id).getStatus());
  }

}
