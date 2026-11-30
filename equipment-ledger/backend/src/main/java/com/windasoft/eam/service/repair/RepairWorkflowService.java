package com.windasoft.eam.service.repair;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.common.AcceptanceDecision;
import com.windasoft.eam.common.FieldValidationException;
import com.windasoft.eam.common.MessageRef;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.common.LocalizedStatusException;
import com.windasoft.eam.common.MessageContext;
import com.windasoft.eam.common.MessageRef;
import com.windasoft.eam.common.VersionGuard;
import com.windasoft.eam.domain.equipment.EquipmentSpareStatus;
import com.windasoft.eam.domain.repair.LegacyRepairMaterialStatus;
import com.windasoft.eam.domain.repair.RepairMethod;
import com.windasoft.eam.domain.repair.RepairNoticeKind;
import com.windasoft.eam.domain.repair.RepairEventLabel;
import com.windasoft.eam.domain.repair.RepairOrderStatus;
import com.windasoft.eam.domain.repair.RepairWorkflowAction;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.repair.RepairInboxView;
import com.windasoft.eam.dto.repair.RepairReadViews;
import com.windasoft.eam.dto.repair.RepairWorkflowCommand;
import com.windasoft.eam.entity.equipment.Equipment;
import com.windasoft.eam.entity.equipment.EquipmentHistory;
import com.windasoft.eam.entity.inventory.LegacySpareStock;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.entity.system.SystemUser;
import com.windasoft.eam.event.experience.ExperienceEvents;
import com.windasoft.eam.repository.equipment.EquipmentHistoryRepository;
import com.windasoft.eam.repository.equipment.EquipmentQueryRepository;
import com.windasoft.eam.repository.equipment.EquipmentWriteRepository;
import com.windasoft.eam.repository.equipment.EquipmentSpareRepository;
import com.windasoft.eam.repository.inventory.LegacySpareStockRepository;
import com.windasoft.eam.repository.repair.RepairCandidateRepository;
import com.windasoft.eam.repository.repair.RepairEventRepository;
import com.windasoft.eam.repository.repair.RepairInboxRepository;
import com.windasoft.eam.repository.repair.RepairMaterialRepository;
import com.windasoft.eam.repository.repair.RepairOrderRepository;
import com.windasoft.eam.repository.repair.RepairWorkflowRepository;
import com.windasoft.eam.repository.system.NotificationRepository;
import com.windasoft.eam.repository.system.SystemUserRepository;
import com.windasoft.eam.service.basedata.BaseDataReferenceService;
import com.windasoft.eam.service.basedata.BaseDataType;
import com.windasoft.eam.service.business.BusinessValueService;
import com.windasoft.eam.service.experience.AnomalyService;
import com.windasoft.eam.service.experience.MaterialCustodyService;
import com.windasoft.eam.service.inventory.InventoryMutex;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 维修状态流转的事务编排入口：协调派工、接单、处理、验收、材料及履历。 跨工单、待办和库存的写入保持同一事务，不按代码行数机械拆分职责。 */
@Service
public class RepairWorkflowService {
  @Autowired private RepairApprovalService approvals;

  @Autowired private BusinessValueService custom;

  private final BaseDataReferenceService references;

  @Autowired private InventoryMutex experienceInventoryMutex;

  private final RepairWorkflowRepository flow;
  private final RepairOrderRepository orders;
  private final RepairCandidateRepository candidates;
  private final RepairEventRepository events;
  private final RepairInboxRepository inboxes;
  private final RepairMaterialRepository materials;
  private final LegacySpareStockRepository stocks;
  private final EquipmentSpareRepository spares;
  private final EquipmentQueryRepository equipmentRows;
  private final EquipmentWriteRepository equipmentWrites;
  private final SystemUserRepository userRows;
  private final EquipmentHistoryRepository history;
  private final NotificationRepository notifications;
  private final RepairRelationsService relations;
  private final RepairAttachmentAccessService attachmentAccess;
  private final RepairAccessService access;
  private final RepairQueryService viewData;
  private final AuthContext auth;
  private final PermissionService permissions;
  private final ObjectMapper json;

  public RepairWorkflowService(
      RepairWorkflowRepository flow,
      AuthContext auth,
      PermissionService permissions,
      ObjectMapper json,
      BaseDataReferenceService references,
      RepairOrderRepository orders,
      RepairCandidateRepository candidates,
      RepairEventRepository events,
      RepairInboxRepository inboxes,
      RepairMaterialRepository materials,
      LegacySpareStockRepository stocks,
      EquipmentSpareRepository spares,
      EquipmentQueryRepository equipmentRows,
      SystemUserRepository userRows,
      EquipmentHistoryRepository history,
      NotificationRepository notifications,
      RepairRelationsService relations,
      RepairAttachmentAccessService attachmentAccess,
      RepairAccessService access,
      RepairQueryService viewData,
      EquipmentWriteRepository equipmentWrites) {
    this.equipmentWrites = equipmentWrites;
    this.viewData = viewData;
    this.attachmentAccess = attachmentAccess;
    this.access = access;
    this.relations = relations;
    this.orders = orders;
    this.candidates = candidates;
    this.events = events;
    this.inboxes = inboxes;
    this.materials = materials;
    this.stocks = stocks;
    this.spares = spares;
    this.equipmentRows = equipmentRows;
    this.userRows = userRows;
    this.history = history;
    this.notifications = notifications;
    this.references = references;
    this.flow = flow;
    this.auth = auth;
    this.permissions = permissions;
    this.json = json;
  }

  public List<RepairReadViews.DispatchUser> userChoices() {
    if (!permissions.allowed("repair", PermissionAction.DISPATCH) && !permissions.allowed("repair", PermissionAction.PROCESS)) {
      if (orders.assignedOrderCount(auth.tenantId(), auth.userId()) == 0) deny();
    }
    return flow.users(auth.tenantId());
  }

  public RepairOrder require(long id) {
    var row = orders.find(auth.tenantId(), id);
    if (row == null) throw new LocalizedArgumentException("server.repair.message0012");
    return row;
  }

  public void viewAllowed(RepairOrder row) {
    access.requireView(row);
  }

  public boolean isOwner(RepairOrder row) {
    return Objects.equals(row.getAssigneeUserId(), auth.userId());
  }

  public boolean canAccept(RepairOrder row) {
    return permissions.canAccept(auth.user(), row);
  }

  /** 执行动作前先获取互斥锁与工单数据库锁，再校验客户端版本。 后续任一业务校验失败时依靠事务回滚，避免状态和领料记录部分写入。 */
  /** 旧Java调用方的受控适配入口；实际状态机只消费类型化命令，不在内部传递任意字段树。 */
  @Transactional
  public RepairOrder action(long id, int version, JsonNode body) {
    try {
      return action(id, version, json.treeToValue(body, RepairWorkflowCommand.class));
    } catch (JsonProcessingException invalid) {
      throw new LocalizedArgumentException("server.repair.message0025");
    }
  }

  @Transactional
  public RepairOrder action(long id, int version, RepairWorkflowCommand body) {
    experienceInventoryMutex.enter();
    var row = orders.lock(auth.tenantId(), id);
    if (row == null) throw new LocalizedArgumentException("server.repair.message0012");
    VersionGuard.check(row.getRowVersion(), version);
    String action = text(body.action(), "action", 30), previous = row.getStatus();
    approvals.requireReleased(row);
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("before", previous);
    String label;
    var workflowAction = RepairWorkflowAction.parse(action);
    switch (workflowAction) {
      case DISPATCH, TRANSFER -> {
        if (workflowAction == RepairWorkflowAction.DISPATCH) {
          permissions.checkRepair(row, PermissionAction.DISPATCH);
          state(row, RepairOrderStatus.PENDING_DISPATCH.code());
        } else {
          if (!isOwner(row)) permissions.checkRepair(row, PermissionAction.DISPATCH);
          state(
              row,
              RepairOrderStatus.PROCESSING.code(),
              RepairOrderStatus.SUSPENDED.code(),
              RepairOrderStatus.PENDING_CLAIM.code());
          String reason = text(body.reason(), "reason", 2000);
          details.put("reason", reason);
        }
        List<Long> ids = ids(body.userIds());
        if (ids.isEmpty()) throw new LocalizedArgumentException("server.repair.message0013");
        var names = new ArrayList<String>();
        for (long userId : ids) names.add(user(userId).getDisplayName());
        inboxes.closeTodos(auth.tenantId(), id);
        candidates.clearCandidates(auth.tenantId(), id);
        for (long userId : ids) {
          candidates.addCandidate(IdWorker.getId(), auth.tenantId(), id, userId);
          todo(row, userId, RepairNoticeKind.PENDING_CLAIM.code(), true);
        }
        row.setDispatcherUserId(auth.userId());
        row.setAssigneeUserId(null); // Explicit SQL clears the previous owner (MP skips nulls).
        row.setAssignee(String.join("、", names));
        if (workflowAction == RepairWorkflowAction.DISPATCH) row.setDispatchedAt(LocalDateTime.now());
        row.setStatus(RepairOrderStatus.PENDING_CLAIM.code());
        orders.clearOwner(auth.tenantId(), id);
        if (!ids.contains(auth.userId())) todo(row, auth.userId(), "等待接单", true);
        details.put("recipients", names);
        label = (workflowAction == RepairWorkflowAction.DISPATCH
            ? RepairEventLabel.DISPATCHED
            : RepairEventLabel.TRANSFERRED).code();
      }
      case CLAIM -> {
        row.setClaimedAt(LocalDateTime.now());
        state(row, RepairOrderStatus.PENDING_CLAIM.code());
        if (candidates.candidate(auth.tenantId(), id, auth.userId()) == 0) deny();
        row.setAssigneeUserId(auth.userId());
        row.setAssignee(auth.user().getDisplayName());
        row.setStatus(RepairOrderStatus.PROCESSING.code());
        candidates.claim(auth.tenantId(), id, auth.userId());
        inboxes.closeTodos(auth.tenantId(), id);
        todo(row, auth.userId(), RepairNoticeKind.PENDING_PROCESS.code(), true);
        for (var candidate : candidates.candidates(auth.tenantId(), id))
          if (!String.valueOf(auth.userId()).equals(candidate.id()))
            todo(
                row,
                Long.parseLong(String.valueOf(candidate.id())),
                "已由" + auth.user().getDisplayName() + "接单",
                false);
        if (row.getDispatcherUserId() != null
            && !Objects.equals(row.getDispatcherUserId(), auth.userId()))
          todo(row, row.getDispatcherUserId(), RepairNoticeKind.CLAIMED.code(), false);
        label = "接单";
      }
      case PROCESS -> {
        owner(row);
        state(row, RepairOrderStatus.PROCESSING.code());
        custom.save(
            "repair_process",
            id,
            body.customFields(),
            body.customSchemaVersion(),
            Objects.toString(equipment(row).getCategoryId(), ""),
            false);
        String content = text(body.content(), "content", 20000),
            method = text(body.repairMethod(), "repairMethod", 20);
        if (content.isBlank()) throw new FieldValidationException("content", "请填写处理内容");
        if (!Set.of(RepairMethod.INTERNAL.code(), RepairMethod.EXTERNAL.code()).contains(method))
          throw new LocalizedArgumentException("server.repair.message0014");
        var typeItem =
            references.required(
                auth.tenantId(), body.faultTypeId(), "FAULT_TYPE", "faultTypeId", "故障类型");
        var causeItem =
            references.required(
                auth.tenantId(), body.faultCauseId(), "FAULT_CAUSE", "faultCauseId", "故障原因");
        var resultItem =
            references.required(
                auth.tenantId(),
                body.processingResultId(),
                BaseDataType.PROCESS_RESULT.code(),
                "processingResultId",
                "处理结果");
        String type = typeItem.getName(),
            cause = causeItem.getName(),
            result = resultItem.getName();
        boolean resolved = BaseDataReferenceService.fixed(resultItem);
        var collaborators = ids(body.collaboratorIds());
        var collaboratorsView = new ArrayList<Map<String, String>>();
        for (long userId : collaborators)
          collaboratorsView.add(
              Map.of("id", String.valueOf(userId), "name", user(userId).getDisplayName()));
        row.setFaultCauseId(causeItem.getId());
        row.setFaultTypeId(typeItem.getId());
        row.setProcessingResultId(resultItem.getId());
        row.setFaultCause(cause);
        row.setFaultType(type);
        row.setRepairMethod(method);
        row.setRepairAction(content);
        row.setProcessingResult(result);
        row.setPreventiveMeasures(text(body.prevention(), "prevention", 20000));
        row.setCollaboratorsJson(write(collaboratorsView));
        row.setProcessAttachmentsJson(attachments(body.attachments()));
        if (resolved) custody.finishTask("维修", id, json.convertValue(body, Map.class));
        details.put("faultTypeId", typeItem.getId().toString());
        details.put("faultCauseId", causeItem.getId().toString());
        details.put("processingResultId", resultItem.getId().toString());
        details.putAll(
            Map.of(
                "faultCause",
                cause,
                "faultType",
                type,
                "repairMethod",
                method,
                "content",
                content,
                "result",
                result,
                "prevention",
                row.getPreventiveMeasures(),
                "collaborators",
                collaboratorsView,
                "attachments",
                read(row.getProcessAttachmentsJson())));
        if (resolved) {
          if (hasPendingIssue(id))
            throw new LocalizedArgumentException("server.repair.message0015");
          row.setCompletedAt(LocalDateTime.now());
          row.setStatus(RepairOrderStatus.PENDING_ACCEPTANCE.code());
          inboxes.closeTodos(auth.tenantId(), id);
          Set<Long> recipients = new HashSet<>();
          recipients.add(row.getReporterUserId());
          for (var candidate : userRows.employees(auth.tenantId()))
            if (permissions.canAccept(candidate, row)) recipients.add(candidate.getId());
          for (long userId : recipients)
            todo(row, userId, RepairNoticeKind.PENDING_ACCEPTANCE.code(), true);
        }
        label = resolved ? "提交验收" : "记录处理";
      }
      case SUSPEND, RESUME -> {
        owner(row);
        state(
            row,
            action.equals("suspend")
                ? RepairOrderStatus.PROCESSING.code()
                : RepairOrderStatus.SUSPENDED.code());
        String reason = text(body.reason(), "reason", 2000);
        if (reason.isBlank()) throw new LocalizedArgumentException("server.repair.message0016");
        row.setStatus(
            action.equals("suspend")
                ? RepairOrderStatus.SUSPENDED.code()
                : RepairOrderStatus.PROCESSING.code());
        details.put("reason", reason);
        label = action.equals("suspend") ? RepairOrderStatus.SUSPENDED.code() : "恢复处理";
      }
      case OUTSOURCE -> {
        owner(row);
        state(row, RepairOrderStatus.PROCESSING.code(), RepairOrderStatus.SUSPENDED.code());
        String vendor = text(body.vendor(), "vendor", 200);
        if (vendor.isBlank()) throw new LocalizedArgumentException("server.repair.message0017");
        row.setRepairMethod("外协");
        row.setOutsourceVendor(vendor);
        details.put("vendor", vendor);
        details.put("reason", text(body.reason(), "reason", 2000));
        label = "委外";
      }
      case ACCEPT, REJECT, RETURN -> {
        var decision = AcceptanceDecision.parse(action);
        state(row, RepairOrderStatus.PENDING_ACCEPTANCE.code());
        if (!canAccept(row)) deny();
        int score = body.score() == null ? 0 : body.score();
        if (score < 1 || score > 5)
          throw new LocalizedArgumentException("server.repair.message0018");
        String comment = text(body.comment(), "comment", 10000);
        if (comment.isBlank()) throw new LocalizedArgumentException("ui.equipment.text1088");
        synchronizeAcceptanceEquipment(row, body.equipmentStatus(), details);
        if (decision == AcceptanceDecision.ACCEPT) {
          row.setAcceptedAt(LocalDateTime.now());
          row.setAcceptedOwnerId(row.getAssigneeUserId());
          row.setAcceptanceScore(score);
          details.put("ownerId", Objects.toString(row.getAssigneeUserId(), ""));
        }
        details.put("score", score);
        details.put("decision", decision.code());
        details.put("result", decision.label());
        details.put("comment", comment);
        details.put("attachments", read(attachments(body.attachments())));
        row.setAcceptanceComment(comment);
        row.setStatus(
            decision == AcceptanceDecision.ACCEPT
                ? RepairOrderStatus.COMPLETED.code()
                : RepairOrderStatus.PROCESSING.code());
        inboxes.closeTodos(auth.tenantId(), id);
        todo(
            row,
            row.getAssigneeUserId(),
            decision == AcceptanceDecision.ACCEPT ? "验收通过" : "待处理",
            decision != AcceptanceDecision.ACCEPT);
        if (row.getReporterUserId() != null
            && !Objects.equals(row.getReporterUserId(), auth.userId()))
          todo(
              row,
              row.getReporterUserId(),
              decision == AcceptanceDecision.ACCEPT ? "验收通过" : "验收打回",
              false);
        label = decision == AcceptanceDecision.ACCEPT ? "验收通过" : "验收打回";
      }
      case MATERIAL -> throw new LocalizedArgumentException("server.repair.message0019");
      case CANCEL_MATERIAL -> {
        owner(row);
        state(row, RepairOrderStatus.PROCESSING.code(), RepairOrderStatus.SUSPENDED.code());
        long materialId = id(body.materialId(), "materialId");
        if (materials.cancelMaterial(auth.tenantId(), materialId, id) != 1)
          throw new LocalizedArgumentException("server.repair.message0020");
        details.put("materialId", String.valueOf(materialId));
        label = "撤回领料";
        if (!hasPendingIssue(id)) inboxes.closeIssueTodos(auth.tenantId(), id);
      }
      case ISSUE -> throw new LocalizedArgumentException("server.repair.message0021");
      case INSTALL -> {
        owner(row);
        state(row, RepairOrderStatus.PROCESSING.code());
        var eq = equipment(row);
        long materialId = id(body.materialId(), "materialId");
        var material = materials.lockMaterial(auth.tenantId(), materialId, id);
        BigDecimal quantity = quantity(body);
        if (material == null || materials.consume(auth.tenantId(), materialId, quantity) != 1)
          throw new LocalizedArgumentException("server.repair.message0022");
        long stockId = material.getStockId();
        var stock = stocks.lockStock(auth.tenantId(), stockId);
        spares.install(IdWorker.getId(), auth.tenantId(), eq.getId(), stockId, id, quantity);
        String name = stock.getName();
        recordSpareHistory(
            IdWorker.getId(),
            auth.tenantId(),
            eq.getId(),
            row.getOrderNo(),
            "换上 " + name + " × " + quantity,
            auth.user().getDisplayName(),
            EquipmentSpareStatus.INSTALLED.code(),
            "已安装");
        details.putAll(Map.of("name", name, "quantity", quantity));
        label = "换上备件";
      }
      case REMOVE -> {
        owner(row);
        state(row, RepairOrderStatus.PROCESSING.code());
        var eq = equipment(row);
        long installedId = id(body.installedId(), "installedId");
        var installed =
            spares.installed(auth.tenantId(), eq.getId()).stream()
                .filter(x -> String.valueOf(installedId).equals(x.getId()))
                .findFirst()
                .orElseThrow(() -> new LocalizedArgumentException("server.repair.message0023"));
        if (spares.remove(auth.tenantId(), eq.getId(), installedId) != 1)
          throw new LocalizedArgumentException("server.repair.message0024");
        String reason = text(body.reason(), "reason", 2000);
        recordSpareHistory(
            IdWorker.getId(),
            auth.tenantId(),
            eq.getId(),
            row.getOrderNo(),
            "换下 " + installed.getName() + " × " + installed.getQuantity(),
            auth.user().getDisplayName(),
            EquipmentSpareStatus.REMOVED.code(),
            reason);
        details.putAll(
            Map.of(
                "name",
                installed.getName(),
                "quantity",
                installed.getQuantity(),
                "reason",
                reason));
        label = "换下备件";
      }
      default -> throw new LocalizedArgumentException("server.repair.message0025");
    }
    details.put("after", row.getStatus());
    VersionGuard.updated(orders.update(row));
    if (workflowAction == RepairWorkflowAction.PROCESS) {
      relations.saveProcessing(row);
    }
    record(row, label, details);
    return viewData.prepareDetail(require(id));
  }

  @Autowired private ApplicationEventPublisher experiencePublisher;

  @Autowired private MaterialCustodyService custody;

  /** 写入维修审计事件并发布状态事件；调用者负责保持业务事务边界。 */
  public void record(RepairOrder row, String action, Object details) {
    experiencePublisher.publishEvent(
        new ExperienceEvents.RepairState(row.getId(), row.getStatus()));
    events.event(
        IdWorker.getId(),
        auth.tenantId(),
        row.getId(),
        action,
        auth.userId(),
        auth.user().getDisplayName(),
        write(details));
  }

  /** 按现有消息元数据渲染标题；历史元数据损坏时沿用原始标题，不影响消息读取。 */
  public List<RepairInboxView> inbox() {
    var rows = inboxes.inboxRows(auth.tenantId(), auth.userId());
    for (var row : rows) {
      if (row.getMessageKey() != null && !row.getMessageKey().isBlank()) {
        try {
          Map<String, Object> args =
              json.readValue(row.getMessageArgs(), new TypeReference<Map<String, Object>>() {});
          row.setTitle(MessageContext.render(new MessageRef(row.getMessageKey(), args)));
        } catch (Exception invalidHistoricalMetadata) {
          /* 旧消息可能没有完整翻译参数，保留入库标题。 */
        }
      }
    }
    return rows;
  }

  public void markRead(long id) {
    if (inboxes.markRead(auth.tenantId(), auth.userId(), id) != 1)
      throw new LocalizedArgumentException("server.repair.message0026");
  }

  public List<RepairReadViews.Stock> stockChoices(long orderId) {
    var row = require(orderId);
    viewAllowed(row);
    return stocks.stocks(auth.tenantId(), equipment(row).getCompanyOrgId()).stream()
        .map(RepairWorkflowService::stockView)
        .toList();
  }

  public List<RepairReadViews.Stock> inventory() {
    permissions.require("inventory", PermissionAction.VIEW);
    return stocks.stocks(auth.tenantId(), permissions.companyOfUser()).stream()
        .map(RepairWorkflowService::stockView)
        .toList();
  }

  @Transactional
  public void addStock() {
    throw new LocalizedArgumentException("server.repair.message0027");
  }

  /** 维修工单有待出库领料时不得提交验收；撤回最后一笔待出库领料后关闭出库待办。 */
  private boolean hasPendingIssue(long orderId) {
    return materials.materials(auth.tenantId(), orderId).stream()
        .anyMatch(
            material -> LegacyRepairMaterialStatus.PENDING_ISSUE.code().equals(material.status()));
  }

  private void todo(RepairOrder row, Long userId, String kind, boolean todo) {
    if (userId != null) {
      long noticeId = IdWorker.getId();
      inboxes.inbox(
          noticeId,
          auth.tenantId(),
          userId,
          row.getId(),
          kind,
          row.getOrderNo() + " · " + row.getEquipmentName(),
          todo);
      notifications.captureSource("eam_repair_inbox", auth.tenantId(), noticeId);
    }
  }

  private void owner(RepairOrder row) {
    if (!isOwner(row)) deny();
  }

  /**
   * 验收授权、工单状态和输入校验通过后，按设备ID更新健康状态；仅旧单无ID时回退编号。
   * 验收权限允许本次状态联动，不要求额外的台账编辑权限，不更新报修状态快照或使用状态。
   * 设备版本冲突、附件验证或后续待办/事件写入失败由动作入口事务统一回滚。
   */
  private void synchronizeAcceptanceEquipment(RepairOrder row, String status, Map<String, Object> details) {
    if (status == null || !Set.of("正常", "带病运行", "故障").contains(status))
      throw new FieldValidationException("equipmentStatus", MessageRef.of("ui.validation.message8"));
    var equipment = row.getEquipmentId() == null
        ? equipmentRows.findByCode(auth.tenantId(), row.getEquipmentCode())
        : equipmentWrites.find(auth.tenantId(), row.getEquipmentId());
    if (equipment == null || Integer.valueOf(1).equals(equipment.getDeleted()))
      throw new LocalizedArgumentException("server.common.message0064");
    VersionGuard.updated(equipmentWrites.updateRepairStatus(auth.tenantId(), equipment.getId(),
        equipment.getRowVersion(), status, auth.userId()));
    details.put("equipmentStatus", status);
  }

  private Equipment equipment(RepairOrder row) {
    var e = equipmentRows.findByCode(auth.tenantId(), row.getEquipmentCode());
    if (e == null) throw new LocalizedArgumentException("server.common.message0064");
    return e;
  }

  private SystemUser user(long id) {
    var u = userRows.activeUser(auth.tenantId(), id);
    if (u == null) throw new LocalizedArgumentException("server.repair.message0028");
    return u;
  }

  private static void state(RepairOrder row, String... allowed) {
    if (!Arrays.asList(allowed).contains(row.getStatus()))
      throw new LocalizedArgumentException("server.repair.message0029");
  }

  private static void deny() {
    throw new LocalizedStatusException(HttpStatus.FORBIDDEN, "server.repair.message0030");
  }

  private static String text(String value, String key, int max) {
    String v = value == null ? "" : value.trim();
    if (v.length() > max) throw new LocalizedArgumentException("server.repair.message0031", key);
    return v;
  }

  private static long id(Long value, String key) {
    if (value == null || value <= 0) {
      throw new LocalizedArgumentException("server.repair.message0032", key);
    }
    return value;
  }

  private static List<Long> ids(List<Long> values) {
    if (values == null) {
      return List.of();
    }
    if (values.size() > 50) {
      throw new LocalizedArgumentException("server.repair.message0033");
    }
    var ids = new LinkedHashSet<Long>();
    for (var value : values) {
      if (value == null || value <= 0) {
        throw new LocalizedArgumentException("server.repair.message0034");
      }
      ids.add(value);
    }
    return List.copyOf(ids);
  }

  private static BigDecimal quantity(RepairWorkflowCommand body) {
    try {
      var value = body.quantity();
      if (value.signum() <= 0
          || value.scale() > 3
          || value.compareTo(new BigDecimal("99999999999")) > 0) throw new ArithmeticException();
      return value;
    } catch (Exception e) {
      throw new LocalizedArgumentException("server.repair.message0035");
    }
  }

  @Autowired @Lazy private AnomalyService anomalySources;

  public String attachments(JsonNode node) {
    if (node == null || node.isNull()) return "[]";
    if (!node.isArray() || node.size() > 30)
      throw new LocalizedArgumentException("server.repair.message0036");
    for (var file : node) {
      String fileId = file.path("id").asText();
      String sourceUrl = file.path("url").asText();
      if (sourceUrl.matches("/api/v1/anomalies/[0-9]+/files/[0-9a-f-]{36}")) {
        var segments = sourceUrl.split("/");
        if (!sourceUrl.endsWith("/" + fileId))
          throw new LocalizedArgumentException("server.repair.message0037");
        anomalySources.checkRepairAttachment(Long.parseLong(segments[4]), fileId);
        continue;
      }
      if (!fileId.matches("[0-9a-fA-F-]{36}")
          || !file.path("url").asText().equals("/api/v1/repairs/attachments/" + fileId))
        throw new LocalizedArgumentException("server.repair.message0038");
      attachmentAccess.requireAttachable(fileId);
    }
    return write(node);
  }

  private String write(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (Exception e) {
      throw new LocalizedArgumentException("server.repair.message0039");
    }
  }

  private JsonNode read(String value) {
    try {
      return json.readTree(value == null ? "[]" : value);
    } catch (Exception e) {
      throw new IllegalStateException("维修审计JSON损坏，不能作为空数据返回", e);
    }
  }

  /** 备件安装、拆卸与履历保存共用当前维修事务，不在设备仓储编排维修流程。 */
  private void recordSpareHistory(
      long id,
      long tenant,
      long equipment,
      String number,
      String description,
      String actor,
      String status,
      String result) {
    var row = new EquipmentHistory();
    row.setId(id);
    row.setTenantId(tenant);
    row.setEquipmentId(equipment);
    row.setRecordType("SPARE_CHANGE");
    row.setRecordNo(number);
    row.setDescription(description);
    row.setOperatorName(actor);
    row.setStatus(status);
    row.setResult(result);
    history.insert(row);
  }

  private static RepairReadViews.Stock stockView(LegacySpareStock row) {
    return new RepairReadViews.Stock(
        row.getId().toString(), row.getCode(), row.getName(), row.getModel(), row.getQuantity());
  }
}
