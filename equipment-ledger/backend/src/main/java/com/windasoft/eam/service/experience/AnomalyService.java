package com.windasoft.eam.service.experience;

import static com.windasoft.eam.common.experience.ExperienceSupport.*;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.common.LocalizedStatusException;
import com.windasoft.eam.common.experience.ExperienceSupport;
import com.windasoft.eam.domain.experience.AnomalyAction;
import com.windasoft.eam.domain.experience.AnomalyStatus;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.experience.ExperienceCommands.AttachmentRef;
import com.windasoft.eam.dto.experience.ExperienceCommands.ChangeAnomaly;
import com.windasoft.eam.dto.experience.ExperienceCommands.ChangeRepairPlan;
import com.windasoft.eam.dto.experience.ExperienceCommands.CreateAnomaly;
import com.windasoft.eam.dto.experience.ExperienceCommands.SaveRepairPlan;
import com.windasoft.eam.dto.experience.ExperienceDetails.Anomaly;
import com.windasoft.eam.dto.experience.ExperienceDetails.RepairPlan;
import com.windasoft.eam.dto.repair.RepairForm;
import com.windasoft.eam.entity.equipment.Equipment;
import com.windasoft.eam.event.experience.ExperienceEvents;
import com.windasoft.eam.repository.experience.AnomalyRepository;
import com.windasoft.eam.service.basedata.BaseDataReferenceService;
import com.windasoft.eam.service.business.BusinessConfigService;
import com.windasoft.eam.service.inspection.InspectionTaskService;
import com.windasoft.eam.service.inspection.InspectionListService;
import com.windasoft.eam.service.maintenance.MaintenanceService;
import com.windasoft.eam.service.repair.RepairOrderService;
import com.windasoft.eam.service.repair.RepairWorkflowService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AnomalyService {
  private final BusinessConfigService businessConfig;

  private final BaseDataReferenceService references;
  final AnomalyRepository repository;
  final AuthContext auth;
  final PermissionService permissions;
  final ObjectMapper json;
  final RepairOrderService repairs;
  final RepairWorkflowService workflow;
  final MaintenanceService maintenance;
  final InspectionTaskService inspectionTasks;
  final InspectionListService inspectionLists;

  public AnomalyService(
      AnomalyRepository repository,
      AuthContext auth,
      PermissionService permissions,
      ObjectMapper json,
      RepairOrderService repairs,
      RepairWorkflowService workflow,
      MaintenanceService maintenance,
      InspectionTaskService inspectionTasks,
      InspectionListService inspectionLists,
      BusinessConfigService businessConfig,
      BaseDataReferenceService references) {
    this.references = references;
    this.repository = repository;
    this.auth = auth;
    this.permissions = permissions;
    this.json = json;
    this.repairs = repairs;
    this.workflow = workflow;
    this.maintenance = maintenance;
    this.inspectionTasks = inspectionTasks;
    this.inspectionLists = inspectionLists;
    this.businessConfig = businessConfig;
  }

  Equipment eq(long id) {
    var e = repository.findEquipment(id);
    check(
        e != null
            && Objects.equals(e.getTenantId(), auth.tenantId())
            && !Integer.valueOf(1).equals(e.getDeleted()),
        "设备不存在");
    return e;
  }

  boolean scope(String menu, PermissionAction action, Equipment e, Long owner) {
    try {
      return permissions
          .scope(menu, action)
          .matches(e.getCompanyOrgId(), e.getDepartmentOrgId(), owner, auth.userId());
    } catch (ResponseStatusException denied) {
      if (denied.getStatusCode().value() != 403) throw denied;
      return false;
    }
  }

  Map<String, Object> source(String kind, long id) {
    check(Set.of("保养", "点巡检").contains(kind), "异常来源类型无效");
    return kind.equals("保养") ? maintenance.task(id) : inspectionTasks.task(id);
  }

  public boolean canView(Map<String, Object> r) {
    var e = eq(id(r.get("equipment_id")));
    if (scope("anomaly", PermissionAction.VIEW, e, id(r.get("discovered_by")))) return true;
    if (r.get("source_task_id") != null) {
      try {
        source(text(r, "source_kind"), id(r.get("source_task_id")));
        return true;
      } catch (ResponseStatusException denied) {
        if (denied.getStatusCode().value() != 403) throw denied;
      }
    }
    if (r.get("repair_id") != null) {
      try {
        workflow.viewAllowed(workflow.require(id(r.get("repair_id"))));
        return true;
      } catch (ResponseStatusException denied) {
        if (denied.getStatusCode().value() != 403) throw denied;
      }
    }
    return false;
  }

  void checkAction(Map<String, Object> r, PermissionAction action) {
    permissions.require("anomaly", action);
    if (!scope("anomaly", action, eq(id(r.get("equipment_id"))), id(r.get("discovered_by"))))
      throw new LocalizedStatusException(HttpStatus.FORBIDDEN, "server.experience.message0019");
  }

  String number(String prefix) {
    String month =
        LocalDate.now(ZoneId.of("Asia/Shanghai")).format(DateTimeFormatter.ofPattern("yyyyMM"));
    repository.nextMonthlyNumber(prefix + "-" + auth.tenantId(), month);
    return prefix + "-" + month + "-" + String.format("%04d", repository.currentNumber());
  }

  void event(String kind, long id, String action, Object details) {
    if (kind.equals("anomaly")) repository.captureOrganization(auth.tenantId(), id);
    repository.insertEvent(
        IdWorker.getId(),
        auth.tenantId(),
        kind,
        id,
        action,
        auth.userId(),
        auth.user().getDisplayName(),
        encode(json, details));
    if (kind.equals("anomaly")) {
      var row = repository.loadAnomalyState(auth.tenantId(), id);
      if (text(row, "status").equals(AnomalyStatus.PENDING.code()))
        notify(
            "anomaly",
            id,
            ExperienceSupport.id(row.get("discovered_by")),
            "异常待处理",
            text(row, "description"),
            true);
      repository.syncAnomalyTodos(
          text(row, "status").equals(AnomalyStatus.PENDING.code()) ? 0 : 1, auth.tenantId(), id);
    } else if (kind.equals("repairPlan")) {
      var row = repository.loadPlanState(auth.tenantId(), id);
      if (text(row, "status").equals("待生成"))
        notify(
            "repairPlan",
            id,
            ExperienceSupport.id(row.get("owner_id")),
            "计划维修跟进",
            text(row, "description"),
            true);
      repository.syncPlanTodos(
          auth.tenantId(), id, ExperienceSupport.id(row.get("owner_id")), text(row, "status"));
      if (text(row, "status").equals("已生成"))
        notify(
            "repairPlan",
            id,
            ExperienceSupport.id(row.get("owner_id")),
            "维修工单已生成",
            text(row, "description"),
            false);
    }
  }

  void notify(String kind, long id, long user, String label, String title, boolean todo) {
    repository.insertInbox(
        IdWorker.getId(),
        auth.tenantId(),
        kind,
        id,
        user,
        label,
        title.length() > 250 ? title.substring(0, 250) : title,
        todo ? 1 : 0);
  }

  public Map<String, Object> raw(long id, boolean lock) {
    var rs = repository.loadAnomaly(auth.tenantId(), id, lock);
    check(rs.size() == 1, "异常不存在");
    return rs.getFirst();
  }

  Map<String, Object> viewAnomaly(Map<String, Object> r) {
    var v = view(r);
    var e = eq(id(r.get("equipment_id")));
    v.put("equipmentCode", e.getEquipmentCode());
    v.put("equipmentName", e.getName());
    v.put("description", r.get("description"));
    v.put(
        "attachments",
        rows(decode(json, r.get("attachments"))).stream()
            .map(
                f -> {
                  var ref = new LinkedHashMap<>(f);
                  ref.put("url", "/api/v1/anomalies/" + r.get("id") + "/files/" + f.get("id"));
                  return ref;
                })
            .toList());
    v.put("rowVersion", r.get("row_version"));
    v.put("url", "/anomalies/" + r.get("id"));
    v.put("name", r.get("description"));
    return v;
  }

  public Map<String, Object> list(
      String q, Long equipmentId, int page, int size, boolean personal) {
    return list(q, equipmentId, page, size, personal, "");
  }

  public Map<String, Object> list(
      String q, Long equipmentId, int page, int size, boolean personal, String rawFilters) {
    var condition =
        filters(
            json,
            rawFilters,
            Set.of(
                "code",
                "equipmentCode",
                "equipmentName",
                "description",
                "status",
                "severity",
                "source_kind",
                "discovered_name",
                "discovered_at"));
    page = Math.max(1, page);
    size = Math.min(100, Math.max(1, size));
    var values =
        repository.searchAnomalies(auth.tenantId(), equipmentId).stream()
            .filter(this::canView)
            .filter(r -> !personal || id(r.get("discovered_by")) == auth.userId())
            .map(this::viewAnomaly)
            .filter(condition)
            .filter(
                r ->
                    q.isBlank()
                        || text(r, "code").contains(q)
                        || text(r, "equipmentName").contains(q)
                        || text(r, "description").contains(q))
            .toList();
    return Map.of(
        "data",
        values.stream().skip((long) (page - 1) * size).limit(size).toList(),
        "total",
        values.size(),
        "url",
        "/anomalies");
  }

  public Object sourceAnomalies(String kind, long task) {
    var items = new ArrayList<Map<String, Object>>();
    if (kind.equals("维修")) {
      workflow.viewAllowed(workflow.require(task));
    } else {
      var source = source(kind, task);
      long maintenanceEq =
          kind.equals("保养")
              ? id(repository.findMaintenanceEquipment(auth.tenantId(), task).get("equipment_id"))
              : 0;
      for (var item : rows(source.get("items")))
        items.add(
            Map.of(
                "id",
                item.get("id"),
                "name",
                text(item, "name"),
                "equipmentId",
                kind.equals("保养") ? Long.toString(maintenanceEq) : text(item, "equipmentId")));
    }
    return Map.of(
        "data",
        repository.sourceAnomalies(auth.tenantId(), kind, task).stream()
            .filter(this::canView)
            .map(this::viewAnomaly)
            .toList(),
        "items",
        items);
  }

  public Anomaly detail(long id) {
    var r = raw(id, false);
    if (!canView(r))
      throw new LocalizedStatusException(HttpStatus.FORBIDDEN, "server.experience.message0020");
    var v = viewAnomaly(r);
    v.put("events", events("anomaly", id));
    v.put(
        "actions",
        List.of(PermissionAction.RESOLVE_ANOMALY, PermissionAction.REPORT, PermissionAction.SCHEDULE_REPAIR, PermissionAction.VOID).stream()
            .filter(
                a ->
                    scope(
                        "anomaly",
                        a,
                        eq(ExperienceSupport.id(r.get("equipment_id"))),
                        ExperienceSupport.id(r.get("discovered_by"))))
            .map(PermissionAction::code)
            .toList());
    return json.convertValue(v, Anomaly.class);
  }

  List<Map<String, Object>> events(String kind, long id) {
    return repository.listEvents(auth.tenantId(), kind, id).stream()
        .map(
            r -> {
              r.put("details", decode(json, r.get("details")));
              return r;
            })
        .toList();
  }

  public String fileSource(Map<String, Object> f, Map<String, Object> a) {
    String source = text(f, "source");
    if (source.equals("anomalies")) return source;
    return text(a, "source_kind").equals("保养") ? "maintenance" : "inspection";
  }

  /** 附件只采用服务器保存的元数据，表单中的名称、大小和下载地址不参与写入。 */
  List<Map<String, Object>> ownFiles(List<AttachmentRef> files) {
    var out = new ArrayList<Map<String, Object>>();
    if (files == null) {
      return out;
    }
    check(files.size() <= 30, "最多30个附件");
    for (var file : files) {
      String fid = file == null ? "" : Objects.toString(file.id(), "").trim();
      check(fid.matches("[0-9a-f-]{36}"), "附件编号无效");
      var rs = repository.findAttachment(auth.tenantId(), auth.userId(), fid);
      check(rs.size() == 1, "附件未上传或不属于当前用户");
      var ref = new LinkedHashMap<>(rs.getFirst());
      ref.put("source", "anomalies");
      out.add(ref);
    }
    return out;
  }

  public void checkRepairAttachment(long aid, String fid) {
    var a = raw(aid, false);
    check(
        canView(a)
            || scope("anomaly", PermissionAction.REPORT, eq(id(a.get("equipment_id"))), id(a.get("discovered_by"))),
        "来源异常不可访问");
    check(
        rows(decode(json, a.get("attachments"))).stream().anyMatch(f -> fid.equals(text(f, "id"))),
        "来源附件不属于异常");
  }

  @Transactional
  public Anomaly create(CreateAnomaly form) {
    long eqId = id(form.equipmentId());
    var e = eq(eqId);
    String kind = Objects.toString(form.sourceKind(), "").trim();
    long taskId = id(form.sourceTaskId());
    String itemId = Objects.toString(form.sourceItemId(), "").trim();
    List<Map<String, Object>> files = List.of();
    if (kind.isBlank() || kind.equals("人工")) {
      kind = "人工";
      check(scope("anomaly", PermissionAction.CREATE, e, auth.userId()), "没有新增异常权限");
      permissions.checkEquipment(e, PermissionAction.VIEW);
      taskId = 0;
      itemId = "";
    } else {
      var s = source(kind, taskId);
      boolean participates = Boolean.TRUE.equals(s.get("canExecute"));
      check(participates || scope("anomaly", PermissionAction.CREATE, e, auth.userId()), "仅任务执行人或有权限者能登记异常");
      var items = rows(s.get("items"));
      final String sourceKey = itemId;
      var item =
          items.stream()
              .filter(i -> text(i, "id").equals(sourceKey))
              .findFirst()
              .orElseThrow(() -> new LocalizedArgumentException("server.experience.message0021"));
      long sourceEq =
          kind.equals("保养")
              ? id(repository.findCaptureEquipment(auth.tenantId(), taskId).get("equipment_id"))
              : id(item.get("equipmentId"));
      check(sourceEq == eqId, "异常设备不属于来源项目");
      var result = (Map<String, Object>) s.getOrDefault("result", Map.of());
      files =
          rows(result.get("items")).stream()
              .filter(i -> text(i, "id").equals(sourceKey))
              .flatMap(i -> rows(i.get("images")).stream())
              .toList();
    }
    var combinedFiles = new ArrayList<Map<String, Object>>(files);
    combinedFiles.addAll(ownFiles(form.attachments()));
    files = combinedFiles;
    String description = required(form.description(), "description", 4000), severity = Objects.toString(form.severity(), "").trim();
    check(severity.length() <= 40, "等级名称过长");
    long aid = IdWorker.getId();
    try {
      repository.insertAnomaly(
          aid,
          auth.tenantId(),
          number("YC"),
          eqId,
          kind,
          taskId == 0 ? null : taskId,
          itemId.isBlank() ? null : itemId,
          description,
          severity,
          encode(json, files),
          auth.userId(),
          auth.user().getDisplayName(),
          LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
      event("anomaly", aid, "登记异常", Map.of("source", kind));
    } catch (DuplicateKeyException duplicate) {
      var old = repository.findAnomalyBySource(auth.tenantId(), kind, taskId, eqId, itemId);
      return detail(id(old.get("id")));
    }
    return detail(aid);
  }

  @Transactional
  public Anomaly action(long aid, ChangeAnomaly form) {
    var r = raw(aid, true);
    String action = required(form.action(), "action", 30);
    // 请求动作受控解析，但权限范围和业务状态校验仍由现有流程独立决定。
    var operation = AnomalyAction.parse(action);
    PermissionAction grant =
        switch (operation) {
          case RESOLVE -> PermissionAction.RESOLVE_ANOMALY;
          case REPORT, LINK -> PermissionAction.REPORT;
          case VOID -> PermissionAction.VOID;
          default -> throw new LocalizedArgumentException("server.experience.message0022");
        };
    checkAction(r, grant);
    if (id(r.get("row_version")) != id(form.rowVersion())) conflict();
    check(
        !Set.of(AnomalyStatus.RESOLVED.code(), AnomalyStatus.VOIDED.code())
            .contains(r.get("status")),
        "异常已结束");
    check(r.get("repair_id") == null && r.get("plan_id") == null, "异常已有处理安排，请先在关联单据处理");
    if (operation == AnomalyAction.RESOLVE || operation == AnomalyAction.VOID) {
      String reason = required(form.reason(), "reason", 4000);
      var evidence = new ArrayList<>(rows(decode(json, r.get("attachments"))));
      evidence.addAll(ownFiles(form.attachments()));
      repository.updateEvidence(encode(json, evidence), auth.tenantId(), aid);
      repository.resolveAnomaly(
          operation == AnomalyAction.RESOLVE
              ? AnomalyStatus.RESOLVED.code()
              : AnomalyStatus.VOIDED.code(),
          reason,
          LocalDateTime.now(ZoneId.of("Asia/Shanghai")),
          auth.tenantId(),
          aid);
      event(
          "anomaly",
          aid,
          operation == AnomalyAction.RESOLVE ? "直接消除" : "作废异常",
          Map.of("reason", reason));
    } else {
      long repair;
      if (operation == AnomalyAction.LINK) {
        repair = id(form.repairId());
        var order = workflow.require(repair);
        workflow.viewAllowed(order);
        // 已建立设备关联的工单即使改过编号，也必须按设备ID复核。
        long equipmentId = id(r.get("equipment_id"));
        boolean sameEquipment = order.getEquipmentId() != null
            ? order.getEquipmentId() == equipmentId
            : Objects.equals(order.getEquipmentCode(), eq(equipmentId).getEquipmentCode());
        check(
            sameEquipment
                && !Set.of("已完成", "已撤销").contains(order.getStatus()),
            "只能关联同设备的有效维修工单");
      } else {
        repair = createRepair(r, form.faultTypeId(), form.severity());
      }
      repository.linkRepair(repair, auth.tenantId(), aid);
      event(
          "anomaly",
          aid,
          operation == AnomalyAction.LINK ? "关联维修工单" : "发起维修",
          Map.of("repairId", Long.toString(repair)));
    }
    return detail(aid);
  }

  long createRepair(Map<String, Object> r, Long faultTypeId, String severity) {
    var e = eq(id(r.get("equipment_id")));
    var result =
        repairs.create(
            new RepairForm(
                e.getEquipmentCode(),
                e.getName(),
                e.getDepartment(),
                references
                    .required(
                        auth.tenantId(), faultTypeId, "FAULT_TYPE", "faultTypeId", "故障类型")
                    .getId(),
                required(severity, "severity", 40),
                text(r, "description"),
                auth.user().getDisplayName(),
                null,
                null,
                null,
                json.valueToTree(
                    r.containsKey("source_kind")
                        ? viewAnomaly(r).get("attachments")
                        : repository.listPlanAnomalies(auth.tenantId(), r.get("id")).stream()
                            .flatMap(a -> rows(viewAnomaly(a).get("attachments")).stream())
                            .toList()),
                json.createObjectNode(),
                businessConfig.current("repair_report", false).getPublishedVersion(),
                "故障"));
    return Long.parseLong(result.id());
  }

  @EventListener
  @Transactional
  public void repairChanged(ExperienceEvents.RepairState ev) {
    String status =
        ev.status().equals("已完成")
            ? AnomalyStatus.RESOLVED.code()
            : ev.status().equals("已撤销")
                ? AnomalyStatus.PENDING.code()
                : Set.of("处理中", "挂起", "待验收").contains(ev.status())
                    ? AnomalyStatus.IN_PROGRESS.code()
                    : AnomalyStatus.ARRANGED.code();
    var rows = repository.lockRepairAnomalies(auth.tenantId(), ev.repairId());
    for (var r : rows) {
      repository.updateRepairAnomaly(
          status,
          status.equals(AnomalyStatus.RESOLVED.code())
              ? LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
              : null,
          status.equals(AnomalyStatus.PENDING.code()) ? null : ev.repairId(),
          status,
          status,
          auth.tenantId(),
          id(r.get("id")));
      event(
          "anomaly",
          id(r.get("id")),
          "维修状态同步",
          Map.of("repairId", Long.toString(ev.repairId()), "repairStatus", ev.status()));
    }
  }

  @EventListener
  @Transactional
  public void taskResults(ExperienceEvents.TaskResult ev) {
    capture(ev.kind(), ev.taskId());
  }

  public void capture(String kind, long task) {
    capture(kind, task, false);
  }

  public void capture(String kind, long task, boolean historical) {
    var s = source(kind, task);
    var sourceEvents =
        repository.findSourceActor(
            auth.tenantId(), task, kind.equals("保养") ? "提交保养" : "提交检查结果", kind);
    if (historical && sourceEvents.isEmpty()) return;
    long discoveredBy =
        sourceEvents.isEmpty() ? auth.userId() : id(sourceEvents.getFirst().get("actor_id"));
    String discoveredName =
        sourceEvents.isEmpty()
            ? auth.user().getDisplayName()
            : text(sourceEvents.getFirst(), "actor_name");
    Object discoveredAt =
        sourceEvents.isEmpty()
            ? LocalDateTime.now(ZoneId.of("Asia/Shanghai"))
            : sourceEvents.getFirst().get("created_at");
    var result = (Map<String, Object>) s.getOrDefault("result", Map.of());
    var skippedEquipmentIds = new java.util.HashSet<String>();
    Object skippedValue = result.get("skippedEquipmentIds");
    if (skippedValue instanceof Iterable<?> skippedIds)
      for (Object skippedId : skippedIds)
        skippedEquipmentIds.add(Objects.toString(skippedId, ""));
    var itemsById = new HashMap<String, Map<String, Object>>();
    for (var item : rows(s.get("items"))) itemsById.putIfAbsent(text(item, "id"), item);
    for (var answer : rows(result.get("items"))) {
      if (!Boolean.TRUE.equals(answer.get("abnormal"))
          || Boolean.TRUE.equals(answer.get("skipped"))) continue;
      String key = text(answer, "id");
      var item = itemsById.get(key);
      if (item == null || skippedEquipmentIds.contains(text(item, "equipmentId"))) continue;
      long eid =
          kind.equals("保养")
              ? id(repository.findBackfillEquipment(auth.tenantId(), task).get("equipment_id"))
              : id(item.get("equipmentId"));
      long aid = IdWorker.getId();
      int inserted =
          repository.insertCapturedAnomaly(
              aid,
              auth.tenantId(),
              number("YC"),
              eid,
              kind,
              task,
              key,
              text(item, "name") + "：" + text(answer, "value"),
              encode(json, rows(answer.get("images"))),
              discoveredBy,
              discoveredName,
              discoveredAt,
              Boolean.TRUE.equals(answer.get("resolved"))
                  ? AnomalyStatus.RESOLVED.code()
                  : AnomalyStatus.PENDING.code(),
              text(answer, "measure"),
              Boolean.TRUE.equals(answer.get("resolved")) ? discoveredAt : null);
      if (inserted == 1)
        event("anomaly", aid, "发现异常", Map.of("taskId", Long.toString(task), "itemId", key));
    }
  }

  @Transactional
  public Object backfill() {
    permissions.require("anomaly", PermissionAction.CREATE);
    for (var t : maintenance.tasks()) capture("保养", id(t.get("id")), true);
    for (var t : inspectionLists.tasks()) capture("点巡检", id(t.get("id")), true);
    return Map.of("success", true);
  }

  Map<String, Object> planRaw(long id, boolean lock) {
    var r = repository.loadPlan(auth.tenantId(), id, lock);
    check(r.size() == 1, "维修计划不存在");
    return r.getFirst();
  }

  void planAccess(Map<String, Object> r, PermissionAction action) {
    check(
        action == PermissionAction.VIEW
                && (id(r.get("owner_id")) == auth.userId()
                    || id(r.get("creator_id")) == auth.userId())
            || scope("repairPlan", action, eq(id(r.get("equipment_id"))), id(r.get("creator_id"))),
        "没有该维修计划权限");
  }

  public Object planList(String q, int page, int size) {
    return planList(q, page, size, "");
  }

  public Object planList(String q, int page, int size, String rawFilters) {
    var condition =
        filters(
            json,
            rawFilters,
            Set.of(
                "code",
                "equipmentCode",
                "equipmentName",
                "description",
                "status",
                "planned_at",
                "severity"));

    if (!permissions.allowed("repairPlan", PermissionAction.VIEW))
      check(
          repository.countPersonalPlans(auth.tenantId(), auth.userId(), auth.userId()) > 0,
          "没有查看维修计划权限");
    var values =
        repository.listPlans(auth.tenantId()).stream()
            .filter(
                r ->
                    id(r.get("owner_id")) == auth.userId()
                        || id(r.get("creator_id")) == auth.userId()
                        || scope(
                            "repairPlan",
                            PermissionAction.VIEW,
                            eq(id(r.get("equipment_id"))),
                            id(r.get("creator_id"))))
            .map(this::planView)
            .filter(condition)
            .filter(
                r ->
                    q.isBlank()
                        || text(r, "code").contains(q)
                        || text(r, "equipmentName").contains(q)
                        || text(r, "description").contains(q))
            .toList();
    return Map.of(
        "data",
        values.stream()
            .skip((long) (Math.max(1, page) - 1) * Math.min(100, Math.max(1, size)))
            .limit(Math.min(100, Math.max(1, size)))
            .toList(),
        "total",
        values.size());
  }

  Map<String, Object> planView(Map<String, Object> r) {
    var v = view(r);
    var e = eq(id(r.get("equipment_id")));
    v.put("equipmentCode", e.getEquipmentCode());
    v.put("equipmentName", e.getName());
    v.put("rowVersion", r.get("row_version"));
    v.put(
        "anomalyIds",
        repository.listPlanAnomalyIds(auth.tenantId(), id(r.get("id"))).stream()
            .map(x -> x.get("id"))
            .toList());
    return v;
  }

  public RepairPlan planDetail(long id) {
    var r = planRaw(id, false);
    planAccess(r, PermissionAction.VIEW);
    var v = planView(r);
    v.put("events", events("repairPlan", id));
    return json.convertValue(v, RepairPlan.class);
  }

  @Transactional
  public void generationFailed(long tenant, long plan, String message) {
    var records = repository.lockGenerationFailure(tenant, plan);
    if (records.isEmpty()) return;
    var row = records.getFirst();
    if (message.equals(text(row, "generation_error"))) return;
    repository.storeGenerationError(message, tenant, plan);
    repository.insertFailureEvent(
        IdWorker.getId(), tenant, plan, encode(json, Map.of("reason", message)));
    repository.insertFailureNotice(
        IdWorker.getId(),
        tenant,
        plan,
        row.get("owner_id"),
        "维修计划生成失败：" + message.substring(0, Math.min(200, message.length())));
  }

  @Transactional
  public RepairPlan savePlan(Long pid, SaveRepairPlan form) {
    long eqId = id(form.equipmentId());
    check(scope("repairPlan", pid == null ? PermissionAction.CREATE : PermissionAction.EDIT, eq(eqId), auth.userId()), "没有维护维修计划权限");
    String description = required(form.description(), "description", 4000),
        fault =
            references
                .required(
                    auth.tenantId(), form.faultTypeId(), "FAULT_TYPE", "faultTypeId", "故障类型")
                .getName(),
        severity = required(form.severity(), "severity", 40);
    var planned = LocalDateTime.parse(required(form.plannedAt(), "plannedAt", 30));
    long owner = id(form.ownerId());
    check(repository.countActiveUser(auth.tenantId(), owner) == 1, "请选择有效的计划负责人");
    if (pid == null) {
      pid = IdWorker.getId();
      repository.insertPlan(
          pid,
          auth.tenantId(),
          number("JX"),
          eqId,
          description,
          planned,
          owner,
          auth.userId(),
          fault,
          severity);
    } else {
      var r = planRaw(pid, true);
      planAccess(r, PermissionAction.EDIT);
      check(Set.of("草稿", "待生成").contains(r.get("status")), "已生成或取消计划不能编辑");
      check(id(r.get("equipment_id")) == eqId, "编辑不能更换设备");
      if (id(r.get("row_version")) != id(form.rowVersion())) conflict();
      repository.updatePlan(description, planned, owner, fault, severity, auth.tenantId(), pid);
    }
    var ids = form.anomalyIds() == null ? List.<Long>of() : form.anomalyIds();
    var target = pid;
    var retained = ids.stream().map(ExperienceSupport::id).collect(Collectors.toSet());
    for (var previous : repository.lockPlanAnomalyIds(auth.tenantId(), pid)) {
      long aid = id(previous.get("id"));
      if (retained.contains(aid)) continue;
      var anomaly = raw(aid, true);
      checkAction(anomaly, PermissionAction.SCHEDULE_REPAIR);
      repository.detachPlanAnomaly(auth.tenantId(), aid);
      event("anomaly", aid, "取消计划关联", Map.of("planId", pid.toString(), "reason", "维修计划调整"));
    }
    for (long aid : ids.stream().map(ExperienceSupport::id).sorted().toList()) {
      var a = raw(aid, true);
      checkAction(a, PermissionAction.SCHEDULE_REPAIR);
      check(id(a.get("equipment_id")) == eqId, "只能安排同设备异常");
      check(
          a.get("repair_id") == null
              && (a.get("plan_id") == null || id(a.get("plan_id")) == pid)
              && !Set.of(AnomalyStatus.RESOLVED.code(), AnomalyStatus.VOIDED.code())
                  .contains(a.get("status")),
          "异常已有安排或已结束");
      repository.attachPlanAnomaly(pid, auth.tenantId(), aid);
      event("anomaly", aid, "安排维修计划", Map.of("planId", pid.toString()));
    }
    repository.setPlanFaultTypeId(
        auth.tenantId(), pid, form.faultTypeId());
    event("repairPlan", pid, "保存维修计划", Map.of("plannedAt", planned.toString()));
    var r = planRaw(pid, false);
    if (r.get("status").equals("待生成")
        && !planned.isAfter(LocalDateTime.now(ZoneId.of("Asia/Shanghai")))) generate(pid);
    return planDetail(target);
  }

  @Transactional
  public RepairPlan planAction(long pid, ChangeRepairPlan form) {
    var r = planRaw(pid, true);
    if (id(r.get("row_version")) != id(form.rowVersion())) conflict();
    String action = required(form.action(), "action", 30);
    planAccess(r, action.equals("cancel") ? PermissionAction.CANCEL : action.equals("generate") ? PermissionAction.GENERATE_REPAIR_ORDER : PermissionAction.ENABLE);
    check(Set.of("草稿", "待生成").contains(r.get("status")), "计划状态不允许操作");
    if (action.equals("cancel")) {
      String reason = required(form.reason(), "reason", 1000);
      repository.cancelPlan(auth.tenantId(), pid);
      var affected = repository.lockCancelledAnomalies(auth.tenantId(), pid);
      for (var a : affected) {
        repository.detachCancelledAnomaly(auth.tenantId(), a.get("id"));
        event("anomaly", id(a.get("id")), "取消维修安排", Map.of("reason", reason));
      }
      event("repairPlan", pid, "取消计划", Map.of("reason", reason));
    } else {
      check(Set.of("enable", "generate").contains(action), "未知计划操作");
      repository.reopenPlan(auth.tenantId(), pid);
      event("repairPlan", pid, "启用计划", Map.of());
      if (action.equals("generate")
          || !LocalDateTime.parse(Objects.toString(r.get("planned_at")).replace(' ', 'T'))
              .isAfter(LocalDateTime.now(ZoneId.of("Asia/Shanghai")))) generate(pid);
    }
    return planDetail(pid);
  }

  @Transactional
  public void generate(long pid) {
    var r = planRaw(pid, true);
    check(r.get("status").equals("待生成"), "计划不在待生成状态");
    planAccess(r, PermissionAction.ENABLE);
    Long faultTypeId = r.get("fault_type_id") instanceof Number type ? type.longValue() : null;
    long repair = createRepair(r, faultTypeId, text(r, "severity"));
    repository.finishGeneration(repair, auth.tenantId(), pid);
    var affected = repository.lockPendingAnomalies(auth.tenantId(), pid);
    for (var a : affected) {
      repository.linkGeneratedRepair(repair, auth.tenantId(), a.get("id"));
      event("anomaly", id(a.get("id")), "计划生成维修工单", Map.of("repairId", Long.toString(repair)));
    }
    event("repairPlan", pid, "生成维修工单", Map.of("repairId", Long.toString(repair)));
  }

  public Object ownerChoices() {
    var action = permissions.allowed("repairPlan", PermissionAction.CREATE) ? PermissionAction.CREATE : PermissionAction.EDIT;
    var scope = permissions.scope("repairPlan", action);
    var choices =
        repository.listOwnerChoices(auth.tenantId()).stream()
            .filter(
                u ->
                    scope.matches(
                        permissions.companyOfOrganization(
                            u.get("orgId") == null ? null : ExperienceSupport.id(u.get("orgId"))),
                        u.get("orgId") == null ? null : ExperienceSupport.id(u.get("orgId")),
                        ExperienceSupport.id(u.get("id")),
                        auth.userId()))
            .peek(u -> u.remove("orgId"))
            .toList();
    return Map.of("data", choices);
  }
}
