package com.windasoft.eam.service.repair;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.common.MessageContext;
import com.windasoft.eam.domain.repair.RepairQueue;
import com.windasoft.eam.domain.repair.RepairOrderStatus;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.knowledge.AiBusinessPlan;
import com.windasoft.eam.dto.repair.RepairAssistantRequest;
import com.windasoft.eam.dto.repair.RepairListRow;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.repository.repair.RepairAssistantRepository;
import com.windasoft.eam.repository.repair.RepairQueryRepository;
import com.windasoft.eam.service.business.BusinessQueryService;
import com.windasoft.eam.service.business.BusinessValueService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.io.PrintWriter;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 维修列表、统计与导出查询编排：共用可见范围，分页后批量装配业务扩展数据。 */
@Service
public class RepairQueryService {
  @Autowired private BusinessValueService custom;

  @Autowired private BusinessQueryService customQueries;

  private static final List<String> QUEUES =
      Arrays.stream(RepairQueue.values()).map(RepairQueue::code).toList();
  private static final List<String> EXPORT_FIELDS =
      List.of(
          "orderNo",
          "equipmentCode",
          "equipmentName",
          "description",
          "department",
          "reporter",
          "assignee",
          "severity",
          "status",
          "reportedAt");
  private static final List<String> EXPORT_LABELS =
      List.of("工单编号", "设备编号", "设备名称", "故障描述", "所属部门", "报修人", "维修人", "紧急程度", "工单状态", "报修时间");
  private final RepairQueryRepository repository;
  private final RepairAssistantRepository assistant;
  private final AuthContext auth;
  private final PermissionService permissions;
  private final ObjectMapper json;

  public RepairQueryService(
      RepairQueryRepository repository,
      AuthContext auth,
      PermissionService permissions,
      ObjectMapper json,
      RepairAssistantRepository assistant) {
    this.assistant = assistant;
    this.repository = repository;
    this.auth = auth;
    this.permissions = permissions;
    this.json = json;
  }

  private void hydrate(List<? extends RepairOrder> rows) {
    // 空页无需查询自定义字段；复用一次构造的工单 ID 列表。
    if (rows.isEmpty()) return;
    var ids = rows.stream().map(RepairOrder::getId).toList();
    var categories = custom.repairCategories(ids);
    var values = custom.batch("repair_report", ids);
    var processing = custom.batch("repair_process", ids);
    for (var row : rows) {
      row.setEquipmentCategoryId(categories.get(row.getId()));
      var v = values.get(row.getId());
      var fieldValues = new LinkedHashMap<>(v.customFields());
      fieldValues.putAll(processing.get(row.getId()).customFields());
      var labels = new LinkedHashMap<>(v.customFieldLabels());
      labels.putAll(processing.get(row.getId()).customFieldLabels());
      row.setCustomFields(fieldValues);
      row.setCustomFieldLabels(labels);
      row.setCustomSchemaVersion(v.customSchemaVersion());
    }
  }

  private String label(String key) {
    if (key.startsWith("custom:"))
      return customQueries
          .combinedFields("repair_report", "repair_process")
          .get(key.substring(7))
          .path("name")
          .asText();
    return MessageContext.text("output.repair.field." + key);
  }

  public void requireExport() {
    permissions.require("repair", PermissionAction.EXPORT);
  }

  public record Result(Page<RepairListRow> page, Map<String, Long> counts) {}

  /** 与维修列表共用授权过滤；模型计划重新校验，不能借内部调用绕过字段白名单。 */
  @Transactional(readOnly = true)
  public Map<String, Object> queryAssistant(RepairAssistantRequest request) {
    permissions.require("repair", PermissionAction.VIEW);
    var plan = AiBusinessPlan.parse(json.valueToTree(request.plan()));
    var verified =
        new RepairAssistantRequest(
            plan,
            request.equipmentId(),
            request.page(),
            request.size(),
            request.evaluatedAt(),
            request.start(),
            request.end());
    return assistant.execute(
        query(Map.of(), Map.of(), "all", false), verified, auth.tenantId(), auth.userId());
  }

  /** 使用维修列表的授权和参与关系；助手只需要一页，不装配扩展字段或统计各队列。 */
  @Transactional(readOnly = true)
  public Page<RepairOrder> pageForAssistant(
      LocalDate from, LocalDate to, String relation, boolean completed,
      Long equipmentId, String equipmentCode, int page, int size) {
    permissions.require("repair", PermissionAction.VIEW);
    var query = ordered(Map.of("relation", relation), Map.of(), false);
    SFunction<RepairOrder, LocalDateTime> time = completed ? RepairOrder::getCompletedAt : RepairOrder::getReportedAt;
    query.rows().ge(time, from.atStartOfDay()).lt(time, to.plusDays(1).atStartOfDay());
    if (completed) {
      query.rows().eq(RepairOrder::getStatus, RepairOrderStatus.COMPLETED.code());
    }
    if (equipmentId != null) {
      repository.restrictEquipment(query.rows(), equipmentId, equipmentCode);
    }
    return repository.page(query, page, size, true);
  }

  @Transactional(readOnly = true)
  public Result list(Map<String, String> params) {
    var filters = filters(params);
    long page = number(params.getOrDefault("page", "1"), 1, 10_000_000);
    long size = number(params.getOrDefault("size", "10"), 1, 200);
    var result = repository.listPage(ordered(params, filters, false), page, size, auth.userId());
    hydrate(result.getRecords());
    Map<String, Long> counts = new LinkedHashMap<>();
    for (String queue : QUEUES)
      counts.put(queue, repository.count(query(params, filters, queue, false)));
    return new Result(result, counts);
  }

  @Transactional(readOnly = true)
  public void export(Map<String, String> params, PrintWriter writer) {
    permissions.require("repair", PermissionAction.EXPORT);
    var filters = filters(params);
    var query = ordered(params, filters, true);
    List<String> columns = exportColumns(params);
    writer.print('\ufeff');
    writer.println(String.join(",", columns.stream().map(key -> csv(label(key))).toList()));
    long page = 1;
    while (true) {
      var result = repository.page(query, page++, 500, false);
      hydrate(result.getRecords());
      for (var row : result.getRecords())
        writer.println(
            String.join(
                ",",
                columns.stream()
                    .map(
                        key -> {
                          Object value =
                              key.startsWith("custom:")
                                  ? row.getCustomFieldLabels().get(key.substring(7))
                                  : repository.value(row, key);
                          return csv(
                              value instanceof LocalDateTime d
                                  ? date(d)
                                  : value == null ? "" : String.valueOf(value));
                        })
                    .toList()));
      if (writer.checkError()) throw new IllegalStateException("导出连接已断开");
      if (result.getRecords().size() < 500) break;
    }
  }

  public void validateExport(Map<String, String> params) {
    permissions.require("repair", PermissionAction.EXPORT);
    ordered(params, filters(params), true);
    exportColumns(params);
  }

  private List<String> exportColumns(Map<String, String> params) {
    List<String> columns =
        params.containsKey("columns")
            ? Arrays.asList(params.get("columns").split(",", -1))
            : EXPORT_FIELDS;
    var allowed = new HashSet<>(repository.fields());
    customQueries
        .combinedFields("repair_report", "repair_process")
        .forEach(
            (id, f) -> {
              if (f.path("exportable").asBoolean()) allowed.add("custom:" + id);
            });
    if (columns.isEmpty()
        || columns.size() > allowed.size()
        || new HashSet<>(columns).size() != columns.size()
        || !allowed.containsAll(columns))
      throw new LocalizedArgumentException("server.equipment.message0028");
    return columns;
  }

  private Map<String, String> filters(Map<String, String> params) {
    String raw = params.getOrDefault("filters", "{}");
    if (raw.length() > 5000) throw new LocalizedArgumentException("server.business.message0007");
    try {
      Map<String, String> result = json.readValue(raw, new TypeReference<Map<String, String>>() {});
      if (result == null || !repository.fields().containsAll(result.keySet()))
        throw new LocalizedArgumentException("server.inventory.message0005");
      result.values().forEach(RepairQueryService::text);
      return result;
    } catch (IllegalArgumentException e) {
      throw e;
    } catch (Exception e) {
      throw new LocalizedArgumentException("server.common.message0014");
    }
  }

  private static long number(String raw, long min, long max) {
    try {
      long value = Long.parseLong(raw);
      if (value < min || value > max)
        throw new LocalizedArgumentException("server.common.message0004");
      return value;
    } catch (NumberFormatException e) {
      throw new LocalizedArgumentException("server.common.message0004");
    }
  }

  private static String text(String value) {
    String result = value == null ? "" : value.trim();
    if (result.length() > 200) throw new LocalizedArgumentException("server.repair.message0009");
    return result;
  }

  static String csv(String value) {
    String text = value == null ? "" : value;
    String trimmed = text.stripLeading();
    if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0
        || text.startsWith("\t")
        || text.startsWith("\r")) text = "'" + text;
    return "\"" + text.replace("\"", "\"\"") + "\"";
  }

  private static String date(LocalDateTime value) {
    return value == null ? "" : value.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
  }

  private RepairQueryRepository.Query ordered(
      Map<String, String> params, Map<String, String> filters, boolean export) {
    var prepared = new HashMap<>(params);
    prepared.put("advanced", customQueries.standard(params.get("advanced")));
    var result =
        repository.ordered(
            prepared,
            filters,
            export,
            auth.tenantId(),
            auth.userId(),
            this::scope,
            permissions::filterRepairAcceptance);
    applyRelation(result.rows(), params.getOrDefault("relation", ""));
    customQueries.applyAcross(
        result.rows(), params.get("advanced"), "repair_report", "repair_process");
    customQueries.sortAcross(
        result.rows(),
        params.getOrDefault("sortBy", "reportedAt"),
        params.getOrDefault("direction", "desc"),
        "repair_report",
        "repair_process");
    return result;
  }

  private RepairQueryRepository.Query query(
      Map<String, String> params, Map<String, String> filters, String queue, boolean export) {
    var prepared = new HashMap<>(params);
    prepared.put("advanced", customQueries.standard(params.get("advanced")));
    var result =
        repository.query(
            prepared,
            filters,
            queue,
            export,
            auth.tenantId(),
            auth.userId(),
            this::scope,
            permissions::filterRepairAcceptance);
    applyRelation(result.rows(), params.getOrDefault("relation", ""));
    customQueries.applyAcross(
        result.rows(), params.get("advanced"), "repair_report", "repair_process");
    return result;
  }

  private void applyRelation(LambdaQueryWrapper<RepairOrder> query, String raw) {
    if (raw.isBlank()) return;
    var values = new HashSet<>(Arrays.asList(raw.split(",", -1)));
    if (!Set.of("owned", "created").containsAll(values))
      throw new LocalizedArgumentException("server.repair.message0040");
    query.and(
        group -> {
          if (values.contains("owned")) group.eq(RepairOrder::getAssigneeUserId, auth.userId());
          if (values.contains("owned") && values.contains("created")) group.or();
          if (values.contains("created")) group.eq(RepairOrder::getReporterUserId, auth.userId());
        });
  }

  /** 查询按用户数据范围过滤；导出需要叠加独立的导出权限范围。 */
  private void scope(LambdaQueryWrapper<RepairOrder> query, Boolean export) {
    permissions.filterRepair(query);
    if (export) permissions.filterRepair(query, PermissionAction.EXPORT.code());
  }

  /** 单条业务返回前完成查询装配；转换器不执行数据库访问，null分类也代表已读取。 */
  public RepairOrder prepareDetail(RepairOrder row) {
    var v = custom.read("repair_report", row.getId());
    row.setCustomFields(v.customFields());
    row.setCustomFieldLabels(v.customFieldLabels());
    row.setCustomSchemaVersion(v.customSchemaVersion());
    row.setEquipmentCategoryId(custom.repairCategories(List.of(row.getId())).get(row.getId()));
    return row;
  }
}
