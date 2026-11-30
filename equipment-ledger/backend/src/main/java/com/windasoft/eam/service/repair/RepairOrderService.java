package com.windasoft.eam.service.repair;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.common.VersionGuard;
import com.windasoft.eam.domain.repair.RepairApprovalGate;
import com.windasoft.eam.domain.repair.RepairOrderStatus;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.repair.RepairAction;
import com.windasoft.eam.dto.repair.RepairForm;
import com.windasoft.eam.dto.repair.RepairOrderView;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.repository.equipment.EquipmentNumberRepository;
import com.windasoft.eam.repository.equipment.EquipmentWriteRepository;
import com.windasoft.eam.repository.equipment.EquipmentQueryRepository;
import com.windasoft.eam.repository.repair.RepairOrderRepository;
import com.windasoft.eam.service.basedata.BaseDataReferenceService;
import com.windasoft.eam.service.business.BusinessValueService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 维修报修的创建、编辑与旧接口兼容入口；新版维修动作的状态权威由工作流服务维护。 */
@Service
public class RepairOrderService {
  @Autowired private RepairApprovalService approvals;

  @Autowired private BusinessValueService custom;

  private final BaseDataReferenceService references;
  private final RepairOrderRepository repository;
  private final EquipmentQueryRepository equipmentRows;
  private final EquipmentNumberRepository numbers;
  private final EquipmentWriteRepository equipmentWrites;
  private final RepairWorkflowService workflow;
  private final ObjectMapper objectMapper;
  private final RepairRelationsService relations;
  private final RepairQueryService viewData;
  private final AuthContext auth;
  private final PermissionService permissions;
  private final RepairViewAssembler views;

  public RepairOrderService(
      RepairOrderRepository repository,
      RepairWorkflowService workflow,
      ObjectMapper objectMapper,
      AuthContext auth,
      PermissionService permissions,
      RepairViewAssembler views,
      BaseDataReferenceService references,
      RepairRelationsService relations,
      EquipmentQueryRepository equipmentRows,
      EquipmentNumberRepository numbers,
      RepairQueryService viewData,
      EquipmentWriteRepository equipmentWrites) {
    this.equipmentWrites = equipmentWrites;
    this.viewData = viewData;
    this.equipmentRows = equipmentRows;
    this.numbers = numbers;
    this.relations = relations;
    this.references = references;
    this.repository = repository;
    this.workflow = workflow;
    this.objectMapper = objectMapper;
    this.auth = auth;
    this.permissions = permissions;
    this.views = views;
  }

  @Transactional
  public RepairOrderView create(RepairForm form) {
    var row = new RepairOrder();
    copy(form, row);
    setEquipmentAndReporter(row, form.equipmentCode());
    permissions.checkRepair(row, PermissionAction.REPORT);
    String month =
        LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyyyMM"));
    numbers.nextMonthlyNumber("repair-" + auth.tenantId(), month);
    row.setOrderNo("WX-" + month + "-" + String.format(Locale.ROOT, "%04d", numbers.currentValue()));
    row.setStatus(RepairOrderStatus.PENDING_DISPATCH.code());
    row.setReportedAt(LocalDateTime.now());
    row.setRowVersion(0);
    row.setDeleted(0);
    approvals.prepare(row);
    repository.insert(row);
    synchronizeEquipmentStatus(row);
    relations.saveReport(row);
    custom.save(
        "repair_report",
        row.getId(),
        form.customFields(),
        form.customSchemaVersion(),
        String.valueOf(
            equipmentRows.findByCode(auth.tenantId(), form.equipmentCode()).getCategoryId()),
        true);
    workflow.record(
        row,
        "报修",
        Map.of(
            "equipmentStatus",
            row.getEquipmentStatus(),
            "description",
            row.getDescription(),
            "faultTypeId",
            row.getFaultTypeId() == null ? "" : row.getFaultTypeId().toString(),
            "faultType",
            row.getFaultType(),
            "reportedAt",
            row.getReportedAt().toString(),
            "attachments",
            views.json(row.getAttachmentsJson())));
    approvals.start(row);
    return views.view(viewData.prepareDetail(require(row.getId())));
  }

  @Transactional
  public RepairOrderView update(Long id, RepairForm form, int rowVersion) {
    var row = require(id);
    boolean ownReturned =
        RepairOrderStatus.PENDING_SUBMISSION.code().equals(row.getStatus())
            && Objects.equals(row.getReporterUserId(), auth.userId());
    permissions.checkRepair(row, ownReturned ? PermissionAction.REPORT : PermissionAction.EDIT);
    VersionGuard.check(row.getRowVersion(), rowVersion);
    Long originalCompany = row.getCompanyOrgId();
    if (!ownReturned
        && !(RepairOrderStatus.PENDING_DISPATCH.code().equals(row.getStatus())
            && !RepairApprovalGate.REQUIRED.code().equals(row.getApprovalGate())))
      throw new LocalizedArgumentException("server.repair.message0041");
    copy(form, row);
    setEquipment(row, form.equipmentCode());
    permissions.checkRepair(row, ownReturned ? PermissionAction.REPORT : PermissionAction.EDIT);
    approvals.requireCompanyChangeAllowed(originalCompany, row);
    VersionGuard.updated(repository.update(row));
    synchronizeEquipmentStatus(row);
    relations.saveReport(row);
    custom.save(
        "repair_report",
        row.getId(),
        form.customFields(),
        form.customSchemaVersion(),
        String.valueOf(
            equipmentRows.findByCode(auth.tenantId(), form.equipmentCode()).getCategoryId()),
        false);
    workflow.record(
        row,
        "编辑报修",
        Map.of(
            "equipmentStatus",
            row.getEquipmentStatus(),
            "description",
            row.getDescription(),
            "faultTypeId",
            row.getFaultTypeId() == null ? "" : row.getFaultTypeId().toString(),
            "faultType",
            row.getFaultType(),
            "attachments",
            views.json(row.getAttachmentsJson())));
    return views.view(viewData.prepareDetail(require(id)));
  }

  /** 旧接口兼容：除撤回以外的动作转交新版工作流；撤回沿用既有路径。 删除兼容分支前必须核对实际调用方、权限和历史工单状态。 */
  @Transactional
  public RepairOrderView action(Long id, RepairAction request, int rowVersion) {
    if (workflow != null) {
      if ("complete".equals(request.action()))
        throw new LocalizedArgumentException("server.repair.message0042");
      var body = objectMapper.valueToTree(request);
      if ("dispatch".equals(request.action()))
        ((ObjectNode) body)
            .set(
                "userIds",
                objectMapper.valueToTree(List.of(permissions.userIdByName(request.assignee()))));
      if (!"cancel".equals(request.action()))
        return views.view(workflow.action(id, rowVersion, body));
    }
    var row = require(id);
    String next;
    PermissionAction requiredAction =
        switch (request.action()) {
          case "dispatch" -> PermissionAction.DISPATCH;
          case "complete", "suspend", "resume" -> PermissionAction.PROCESS;
          case "accept", "reject", "return" -> PermissionAction.ACCEPT;
          case "cancel" -> PermissionAction.WITHDRAW;
          default -> throw new LocalizedArgumentException("server.repair.message0025");
        };
    permissions.checkRepair(row, requiredAction);
    VersionGuard.check(row.getRowVersion(), rowVersion);
    switch (request.action()) {
      case "dispatch" -> {
        if (!RepairOrderStatus.PENDING_DISPATCH.code().equals(row.getStatus())) throw invalid();
        if (request.assignee() == null || request.assignee().isBlank())
          throw new LocalizedArgumentException("server.repair.message0043");
        row.setAssignee(request.assignee().trim());
        row.setAssigneeUserId(permissions.userIdByName(row.getAssignee()));
        if (row.getAssigneeUserId() == null)
          throw new LocalizedArgumentException("server.repair.message0044");
        next = RepairOrderStatus.PROCESSING.code();
      }
      case "complete" -> {
        if (!RepairOrderStatus.PROCESSING.code().equals(row.getStatus())) throw invalid();
        if (request.repairAction() == null || request.repairAction().isBlank())
          throw new LocalizedArgumentException("server.repair.message0045");
        row.setRepairAction(request.repairAction().trim());
        row.setDowntimeMinutes(
            Math.max(0, request.downtimeMinutes() == null ? 0 : request.downtimeMinutes()));
        row.setCompletedAt(LocalDateTime.now());
        next = RepairOrderStatus.PENDING_ACCEPTANCE.code();
      }
      case "accept" -> {
        if (!RepairOrderStatus.PENDING_ACCEPTANCE.code().equals(row.getStatus())) throw invalid();
        next = RepairOrderStatus.COMPLETED.code();
      }
      case "reject", "return" -> {
        if (!RepairOrderStatus.PENDING_ACCEPTANCE.code().equals(row.getStatus())) throw invalid();
        next = RepairOrderStatus.PROCESSING.code();
      }
      case "suspend" -> {
        if (!RepairOrderStatus.PROCESSING.code().equals(row.getStatus())) throw invalid();
        next = RepairOrderStatus.SUSPENDED.code();
      }
      case "resume" -> {
        if (!RepairOrderStatus.SUSPENDED.code().equals(row.getStatus())) throw invalid();
        next = RepairOrderStatus.PROCESSING.code();
      }
      case "cancel" -> {
        if (!RepairOrderStatus.PENDING_DISPATCH.code().equals(row.getStatus())) throw invalid();
        next = RepairOrderStatus.CANCELLED.code();
      }
      default -> throw new LocalizedArgumentException("server.repair.message0025");
    }
    row.setStatus(next);
    VersionGuard.updated(repository.update(row));
    if (workflow != null) workflow.record(row, "撤销工单", Map.of("status", next));
    return views.view(viewData.prepareDetail(require(id)));
  }

  private RepairOrder require(Long id) {
    var row = repository.find(auth.tenantId(), id);
    if (row == null || Integer.valueOf(1).equals(row.getDeleted()))
      throw new LocalizedArgumentException("server.repair.message0046");
    return row;
  }

  private static IllegalArgumentException invalid() {
    return new LocalizedArgumentException("server.repair.message0029");
  }

  private void copy(RepairForm f, RepairOrder row) {
    // 故障类型由维修处理阶段确认；编辑报修不清除历史已确认分类。
    if (f.faultTypeId() != null) {
      // 兼容异常转维修等内部调用提供的已确认分类；报修表单不再采集该字段。
      var fault = references.required(auth.tenantId(), f.faultTypeId(), "FAULT_TYPE", "faultTypeId", "故障类型");
      row.setFaultTypeId(fault.getId());
      row.setFaultType(fault.getName());
    }
    if (row.getFaultType() == null) row.setFaultType("");
    if (!List.of("带病运行", "故障").contains(f.equipmentStatus() == null ? "" : f.equipmentStatus()))
      throw new LocalizedArgumentException("ui.validation.message8");
    row.setEquipmentStatus(f.equipmentStatus());
    row.setSeverity(f.severity());
    row.setDescription(f.description().trim());
    row.setAttachmentsJson(
        workflow == null ? jsonString(f.attachments()) : workflow.attachments(f.attachments()));
  }

  /** 报修授权已校验后，在同一事务内更新台账；版本冲突或后续失败会回滚工单和设备状态。
   * 报修权限允许此处更新健康状态，不要求额外的台账编辑权限；不修改使用状态。
   */
  private void synchronizeEquipmentStatus(RepairOrder row) {
    var equipment = equipmentWrites.find(auth.tenantId(), row.getEquipmentId());
    if (equipment == null) throw new LocalizedArgumentException("server.common.message0064");
    VersionGuard.updated(equipmentWrites.updateRepairStatus(auth.tenantId(), equipment.getId(),
        equipment.getRowVersion(), row.getEquipmentStatus(), auth.userId()));
  }

  private void setEquipmentAndReporter(RepairOrder row, String code) {
    setEquipment(row, code);
    row.setTenantId(auth.tenantId());
    row.setReporterUserId(auth.userId());
    row.setReporter(auth.user().getDisplayName());
  }

  private void setEquipment(RepairOrder row, String code) {
    var equipment = equipmentRows.findByCode(auth.tenantId(), code);
    if (equipment == null) throw new LocalizedArgumentException("server.common.message0064");
    permissions.checkEquipment(equipment, PermissionAction.VIEW);
    row.setEquipmentId(equipment.getId());
    row.setCompanyOrgId(equipment.getCompanyOrgId());
    row.setEquipmentCode(equipment.getEquipmentCode());
    row.setEquipmentName(equipment.getName());
    row.setDepartment(equipment.getDepartment());
    row.setDepartmentOrgId(equipment.getDepartmentOrgId());
    row.setTenantId(auth.tenantId());
  }

  private String jsonString(JsonNode node) {
    try {
      return node == null || node.isNull() ? "[]" : objectMapper.writeValueAsString(node);
    } catch (Exception e) {
      return "[]";
    }
  }
}
