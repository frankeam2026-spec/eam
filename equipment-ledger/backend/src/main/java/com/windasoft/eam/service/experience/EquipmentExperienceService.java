package com.windasoft.eam.service.experience;

import static com.windasoft.eam.common.experience.ExperienceSupport.*;

import com.windasoft.eam.common.experience.ExperienceSupport;
import com.windasoft.eam.domain.experience.AnomalyStatus;
import com.windasoft.eam.domain.inspection.InspectionTaskStatus;
import com.windasoft.eam.domain.repair.RepairOrderStatus;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.equipment.EquipmentInstalledSpareView;
import com.windasoft.eam.dto.experience.EquipmentAttentionItem;
import com.windasoft.eam.dto.experience.EquipmentExperienceViews.Access;
import com.windasoft.eam.dto.experience.EquipmentExperienceViews.AttentionPage;
import com.windasoft.eam.dto.experience.EquipmentExperienceViews.Counts;
import com.windasoft.eam.dto.experience.EquipmentExperienceViews.Overview;
import com.windasoft.eam.dto.experience.EquipmentTaskSummary;
import com.windasoft.eam.entity.equipment.Equipment;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.repository.equipment.EquipmentQueryRepository;
import com.windasoft.eam.repository.experience.EquipmentExperienceRepository;
import com.windasoft.eam.repository.repair.RepairQueryRepository;
import com.windasoft.eam.service.equipment.EquipmentInstalledSpareService;
import com.windasoft.eam.service.inspection.InspectionListService;
import com.windasoft.eam.service.maintenance.MaintenanceListService;
import com.windasoft.eam.service.repair.RepairWorkflowService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class EquipmentExperienceService {
  private final EquipmentExperienceRepository repository;
  private final EquipmentQueryRepository equipmentFacts;
  private final RepairQueryRepository repairHistory;
  final AuthContext auth;
  final PermissionService permissions;
  final RepairWorkflowService workflow;
  final MaintenanceListService maintenance;
  final InspectionListService inspectionLists;
  final AnomalyService anomalies;
  final EquipmentInstalledSpareService installedSpares;

  public EquipmentExperienceService(
      EquipmentExperienceRepository repository,
      EquipmentQueryRepository equipmentFacts,
      RepairQueryRepository repairHistory,
      AuthContext auth,
      PermissionService permissions,
      RepairWorkflowService workflow,
      MaintenanceListService maintenance,
      InspectionListService inspectionLists,
      AnomalyService anomalies,
      EquipmentInstalledSpareService installedSpares) {
    this.repository = repository;
    this.equipmentFacts = equipmentFacts;
    this.repairHistory = repairHistory;
    this.auth = auth;
    this.permissions = permissions;
    this.workflow = workflow;
    this.maintenance = maintenance;
    this.inspectionLists = inspectionLists;
    this.anomalies = anomalies;
    this.installedSpares = installedSpares;
  }

  Equipment equipment(long id) {
    var e = equipmentFacts.findFacts(auth.tenantId(), id);
    check(
        e != null
            && Objects.equals(e.getTenantId(), auth.tenantId())
            && !Integer.valueOf(1).equals(e.getDeleted()),
        "设备不存在");
    permissions.checkEquipment(e, PermissionAction.VIEW);
    return e;
  }

  List<Map<String, Object>> equipmentAnomalies(long equipmentId) {
    var all = new ArrayList<Map<String, Object>>();
    int page = 1;
    while (true) {
      var response = anomalies.list("", equipmentId, page++, 100, false);
      var batch = rows(response.get("data"));
      all.addAll(batch);
      if (batch.isEmpty() || all.size() >= id(response.get("total"))) return all;
    }
  }

  List<RepairOrder> repairRows(Equipment e) {
    // 已关联的维修以设备ID为准，设备改编号后仍可追溯，复用编号也不会串单。
    return repairHistory
        .historyByEquipment(auth.tenantId(), e.getId(), e.getEquipmentCode())
        .stream()
        .filter(
            r -> {
              try {
                workflow.viewAllowed(r);
                return true;
              } catch (ResponseStatusException denied) {
                if (denied.getStatusCode().value() != 403) throw denied;
                return false;
              }
            })
        .toList();
  }

  private static final Set<String> CLOSED_TASKS = Set.of(
      InspectionTaskStatus.COMPLETED.code(), InspectionTaskStatus.REVIEWED.code(),
      InspectionTaskStatus.CANCELLED.code(), InspectionTaskStatus.EXEMPT.code(),
      InspectionTaskStatus.EXPIRED_CANCELLED.code(), "已取消");
  private static final Set<String> CLOSED_REPAIRS =
      Set.of(RepairOrderStatus.COMPLETED.code(), RepairOrderStatus.CANCELLED.code());
  private static final Set<String> CLOSED_ANOMALIES =
      Set.of(AnomalyStatus.RESOLVED.code(), AnomalyStatus.VOIDED.code());

  record AttentionData(
      List<EquipmentAttentionItem> tasks,
      List<EquipmentAttentionItem> issues,
      Access access) {}

  /** 用设备范围内的只读摘要构建待关注事项，权限范围仍包含可见的已完成任务参与人。 */
  private AttentionData attentionData(Equipment e) {
    long equipmentId = e.getId();
    var repairs = repairRows(e);
    var pm = maintenance.equipmentTaskSummaries(equipmentId);
    var inspections = inspectionLists.equipmentTaskSummaries(equipmentId);
    var allIssues = equipmentAnomalies(equipmentId);
    var openTasks = Stream.concat(pm.stream(), inspections.stream())
        .filter(task -> !CLOSED_TASKS.contains(task.status())).toList();
    var ownerIds = openTasks.stream().flatMap(task -> task.ownerIds().stream()).collect(Collectors.toSet());
    var names = repository.userNames(auth.tenantId(), ownerIds);
    var now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
    var tasks = new ArrayList<EquipmentAttentionItem>();
    for (var r : repairs)
      if (!CLOSED_REPAIRS.contains(r.getStatus()))
        tasks.add(
            new EquipmentAttentionItem(
                r.getId().toString(),
                "repair",
                r.getOrderNo(),
                Objects.toString(r.getDescription(), ""),
                r.getStatus(),
                Objects.toString(r.getAssignee(), ""),
                Objects.toString(r.getReportedAt(), ""),
                "",
                false,
                "维修",
                "/repairs/" + r.getId()));
    for (EquipmentTaskSummary task : openTasks) {
      boolean maintenanceTask = task.kind().equals("maintenance");
      String kind = maintenanceTask ? "maintenance" : "inspection";
      String source = maintenanceTask ? "保养" : task.kind().equals("daily") ? "日常点检" : "周期巡检";
      String owner = task.ownerIds().stream().map(id -> names.getOrDefault(id, ""))
          .filter(name -> !name.isBlank()).distinct().collect(Collectors.joining("、"));
      tasks.add(new EquipmentAttentionItem(Long.toString(task.id()), kind, task.code(), task.title(),
          task.status(), owner, task.createdAt(), task.deadline(), overdue(task.deadline(), now),
          source, "/" + kind + "/task/" + task.id()));
    }
    tasks.sort(attentionOrder());
    var issues =
        allIssues.stream()
            .filter(a -> !CLOSED_ANOMALIES.contains(text(a, "status")))
            .map(
                a ->
                    new EquipmentAttentionItem(
                        text(a, "id"),
                        "anomaly",
                        text(a, "code"),
                        text(a, "description"),
                        text(a, "status"),
                        text(a, "discovered_name"),
                        text(a, "discovered_at"),
                        "",
                        false,
                        text(a, "source_kind"),
                        text(a, "url")))
            .sorted(attentionOrder())
            .toList();
    var access =
        new Access(
            !repairs.isEmpty() || permissions.allowed("repair", PermissionAction.VIEW),
            !pm.isEmpty() || permissions.allowed("maintenanceTask", PermissionAction.VIEW),
            !inspections.isEmpty() ||
                permissions.allowed("inspectionDailyTask", PermissionAction.VIEW)
                    || permissions.allowed("inspectionPeriodicTask", PermissionAction.VIEW),
            !allIssues.isEmpty() || permissions.allowed("anomaly", PermissionAction.VIEW));
    return new AttentionData(tasks, issues, access);
  }

  static boolean overdue(String deadline, LocalDateTime now) {
    if (deadline.isBlank()) return false;
    try {
      if (deadline.length() == 10) return LocalDate.parse(deadline).isBefore(now.toLocalDate());
      return LocalDateTime.parse(deadline.replace(' ', 'T')).isBefore(now);
    } catch (DateTimeParseException invalid) {
      return false;
    }
  }

  static Comparator<EquipmentAttentionItem> attentionOrder() {
    return Comparator.comparing(EquipmentAttentionItem::overdue)
        .reversed()
        .thenComparing(t -> t.createdAt().replace('T', ' '), Comparator.reverseOrder())
        .thenComparing(EquipmentAttentionItem::kind)
        .thenComparing(EquipmentAttentionItem::id);
  }

  public Overview overview(long id) {
    var e = equipment(id);
    var data = attentionData(e);
    var taskCounts = data.tasks().stream()
        .collect(Collectors.groupingBy(EquipmentAttentionItem::kind, Collectors.summingInt(task -> 1)));
    var counts = new Counts(taskCounts.getOrDefault("repair", 0),
        taskCounts.getOrDefault("maintenance", 0), taskCounts.getOrDefault("inspection", 0),
        data.issues().size());
    var installed =
        installedSpares.list(auth.tenantId(), id).stream()
            .sorted(
                Comparator.comparing(
                        (EquipmentInstalledSpareView spare) ->
                            Objects.toString(spare.getInstalledAt(), ""))
                    .reversed()
                    .thenComparing(
                        spare -> Objects.toString(spare.getId(), ""), Comparator.reverseOrder()))
            .toList();
    return new Overview(
        data.tasks().stream().limit(5).toList(),
        data.issues().stream().limit(5).toList(),
        installed.stream().limit(5).toList(),
        installed.size(),
        counts,
        data.access(),
        Objects.toString(e.getEquipmentStatus(), ""),
        Objects.toString(e.getOwnerName(), ""));
  }

  public AttentionPage attention(long id, String kind, int page, int size) {
    check(Set.of("all", "repair", "maintenance", "inspection", "anomaly").contains(kind), "事项类型无效");
    var data = attentionData(equipment(id));
    var selected =
        kind.equals("anomaly")
            ? data.issues()
            : data.tasks().stream()
                .filter(t -> kind.equals("all") || kind.equals(t.kind()))
                .toList();
    int limit = Math.min(100, Math.max(1, size));
    var access = data.access();
    boolean accessible = switch (kind) {
      case "repair" -> access.repair();
      case "maintenance" -> access.maintenance();
      case "inspection" -> access.inspection();
      case "anomaly" -> access.anomaly();
      default -> access.repair() || access.maintenance() || access.inspection();
    };
    return new AttentionPage(
        selected.stream().skip((long) (Math.max(1, page) - 1) * limit).limit(limit).toList(),
        selected.size(),
        accessible);
  }

  public Object events(long id, String kind, int page, int size) {
    return events(id, kind, page, size, "asc");
  }

  public Object events(long id, String kind, int page, int size, String sort) {
    check(
        Set.of("", "repair", "maintenance", "inspection", "anomaly", "spare").contains(kind),
        "事件类型无效");
    check(Set.of("asc", "desc").contains(sort), "事件排序无效");
    var e = equipment(id);
    var out = new ArrayList<Map<String, Object>>();
    // 各事件来源独立授权。指定类型时只查询该来源，避免无关单据触发逐项读取。
    if (kind.isBlank() || kind.equals("repair")) {
      for (var r : repairRows(e)) {
        append(out, "repair", r.getId(), r.getOrderNo(), "/repairs/" + r.getId());
      }
    }
    if (kind.isBlank() || kind.equals("maintenance")) {
      for (var t : maintenance.equipmentTaskSummaries(id)) {
        append(
            out,
            "maintenance",
            t.id(),
            t.code(),
            "/maintenance/task/" + t.id());
      }
    }
    if (kind.isBlank() || kind.equals("inspection")) {
      for (var t : inspectionLists.equipmentTaskSummaries(id)) {
        append(
            out,
            "inspection",
            t.id(),
            t.code(),
            "/inspection/task/" + t.id());
      }
    }
    if (kind.isBlank() || kind.equals("anomaly")) {
      for (var a : equipmentAnomalies(id)) {
        for (var event : repository.listAnomalyEvents(auth.tenantId(), a.get("id"))) {
          event.put("kind", "anomaly");
          event.put("code", a.get("code"));
          event.put("url", "/anomalies/" + a.get("id"));
          out.add(event);
        }
      }
    }
    if (kind.isBlank() || kind.equals("spare")) {
      out.addAll(repository.listSpareEvents(auth.tenantId(), id));
    }
    Comparator<Map<String, Object>> order =
        Comparator.comparing((Map<String, Object> r) -> text(r, "time").replace('T', ' '))
            .thenComparing(r -> text(r, "kind"))
            .thenComparing(r -> text(r, "id"));
    if (sort.equals("desc")) order = order.reversed();
    var selected =
        out.stream()
            .filter(r -> kind.isBlank() || kind.equals(r.get("kind")))
            .sorted(order)
            .toList();
    return Map.of(
        "data",
        selected.stream()
            .skip((long) (Math.max(1, page) - 1) * Math.min(100, Math.max(1, size)))
            .limit(Math.min(100, Math.max(1, size)))
            .map(ExperienceSupport::view)
            .toList(),
        "total",
        selected.size());
  }

  void append(List<Map<String, Object>> out, String kind, long task, String code, String url) {
    String table =
        switch (kind) {
          case "repair" -> "eam_repair_event";
          case "maintenance" -> "eam_maintenance_event";
          default -> "eam_inspection_event";
        };
    String key = kind.equals("repair") ? "order_id" : "task_id";
    for (var e : repository.listTaskEvents(auth.tenantId(), task, table, key)) {
      e.put("kind", kind);
      e.put("code", code);
      e.put("url", url);
      out.add(e);
    }
  }
}
