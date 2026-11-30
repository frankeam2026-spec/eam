package com.windasoft.eam.repository.repair;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.common.AdvancedFilters;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.domain.repair.RepairCandidateStatus;
import com.windasoft.eam.domain.repair.RepairOrderStatus;
import com.windasoft.eam.domain.repair.RepairQueue;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Bucket;
import com.windasoft.eam.dto.repair.RepairListRow;
import com.windasoft.eam.dto.system.PermissionScope;
import com.windasoft.eam.entity.repair.RepairOrder;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.springframework.stereotype.Repository;

/** 维修数据库查询：负责查询条件、稳定排序与分页，权限范围由上层传入。 */
@Repository
public class RepairQueryRepository {
  private final RepairRelationsRepository collaborators;
  private final RepairOrderMapper mapper;
  private final ObjectMapper json;

  public RepairQueryRepository(
      RepairOrderMapper mapper, ObjectMapper json, RepairRelationsRepository collaborators) {
    this.collaborators = collaborators;
    this.mapper = mapper;
    this.json = json;
  }

  public static final class Query {
    private final LambdaQueryWrapper<RepairOrder> rows;

    public LambdaQueryWrapper<RepairOrder> rows() {
      return rows;
    }

    private Query(LambdaQueryWrapper<RepairOrder> rows) {
      this.rows = rows;
    }
  }

  /** 设备履历按稳定设备身份读取维修记录。仅为历史兼容，equipment_id 为空的旧记录才回退到编号。 */
  public List<RepairOrder> historyByEquipment(long tenant, long equipmentId, String equipmentCode) {
    return mapper.selectList(equipmentHistory(tenant, equipmentId, equipmentCode));
  }

  /** 打印明细只需读到上限外的第一条，用于判断是否超过已有的输出限制。 */
  public List<RepairOrder> historyByEquipment(
      long tenant, long equipmentId, String equipmentCode, int limit) {
    return mapper
        .selectPage(
            new Page<RepairOrder>(1, limit, false),
            equipmentHistory(tenant, equipmentId, equipmentCode))
        .getRecords();
  }

  private LambdaQueryWrapper<RepairOrder> equipmentHistory(
      long tenant, long equipmentId, String equipmentCode) {
    var query = new LambdaQueryWrapper<RepairOrder>().eq(RepairOrder::getTenantId, tenant);
    restrictEquipment(query, equipmentId, equipmentCode);
    return query.orderByDesc(RepairOrder::getReportedAt, RepairOrder::getId);
  }

  /** 旧工单只有编号时可以回退；带设备ID的工单不会随编号复用而改变归属。 */
  public void restrictEquipment(LambdaQueryWrapper<RepairOrder> query, long equipmentId, String equipmentCode) {
    query.and(group -> group.eq(RepairOrder::getEquipmentId, equipmentId)
        .or(legacy -> legacy.isNull(RepairOrder::getEquipmentId)
            .eq(RepairOrder::getEquipmentCode, equipmentCode)));
  }

  public record EquipmentArchiveScope(
      long tenant, long user, long equipmentId, String equipmentCode, PermissionScope repair,
      EquipmentRepairHistory.Period period) {}

  /** 说明与图表复用同一设备和报修日期筛选；维修编号重用时仍按设备ID定位。 */
  public Page<RepairOrder> equipmentArchivePage(EquipmentArchiveScope scope, int page, int size) {
    var rows = equipmentArchive(scope).lambda()
        .select(RepairOrder::getId, RepairOrder::getOrderNo, RepairOrder::getReportedAt,
            RepairOrder::getDescription, RepairOrder::getAssignee, RepairOrder::getStatus,
            RepairOrder::getRepairAction, RepairOrder::getReporter, RepairOrder::getCompletedAt)
        .orderByDesc(RepairOrder::getReportedAt, RepairOrder::getId);
    return mapper.selectPage(new Page<>(page, size), rows);
  }

  /** 用稳定字典ID合并改名记录，缺填与无法归类的历史文本各自成组。 */
  public List<Bucket> equipmentFaultDistribution(EquipmentArchiveScope scope, boolean causes) {
    var query = equipmentArchive(scope);
    // 类型与原因统一按当前已完成、待验收统计；待验收尚无验收时间，不以accepted_at限制样本。
    query.lambda().in(RepairOrder::getStatus,
        RepairOrderStatus.COMPLETED.code(), RepairOrderStatus.PENDING_ACCEPTANCE.code());
    String field = causes ? "fault_cause" : "fault_type";
    String id = field + "_id";
    String key = "COALESCE(CAST(" + id + " AS CHAR), CASE WHEN NULLIF(TRIM("
        + field + "),'') IS NULL THEN '__empty__' ELSE '__unclassified__' END)";
    query.select(key + " AS bucket_key", "MAX(CASE WHEN " + id + " IS NOT NULL THEN NULLIF("
            + field + ",'') END) AS bucket_label",
        "COUNT(*) AS bucket_count").groupBy("bucket_key").orderByDesc("bucket_count")
        .orderByAsc("bucket_key");
    return mapper.selectMaps(query).stream().map(row -> new Bucket(
        row.get("bucket_key").toString(),
        Objects.toString(row.get("bucket_label"), ""),
        ((Number) row.get("bucket_count")).longValue())).toList();
  }

  /** 数据库聚合投影，单位为秒；仅在仓储映射边界内使用。 */
  public record ReliabilityTotals(BigDecimal repairSeconds, long repairSamples,
      BigDecimal intervalSeconds, long intervalSamples) {}

  /**
   * 指标与明细复用租户、设备、权限及报修日期范围；不从当前页拼接统计。
   * 窗口排序要求数据库计算相邻报修，因此采用专用聚合SQL；撤销单不作为故障样本。
   */
  public ReliabilityTotals equipmentReliability(EquipmentArchiveScope scope) {
    var query = equipmentArchive(scope);
    query.lambda().notIn(RepairOrder::getStatus, RepairOrderStatus.CANCELLED.code(), "已取消");
    return mapper.selectEquipmentReliability(query,
        RepairOrderStatus.PENDING_ACCEPTANCE.code(), RepairOrderStatus.COMPLETED.code());
  }

  private QueryWrapper<RepairOrder> equipmentArchive(EquipmentArchiveScope scope) {
    var wrapper = new QueryWrapper<RepairOrder>();
    var rows = wrapper.lambda().eq(RepairOrder::getTenantId, scope.tenant())
        .eq(RepairOrder::getDeleted, 0);
    restrictEquipment(rows, scope.equipmentId(), scope.equipmentCode());
    // 设备履历原本对每条工单用 checkRepair(VIEW)；保持部门、接单人和本人范围的等价条件。
    if (!scope.repair().all()) {
      rows.and(allowed -> {
        allowed.eq(RepairOrder::getAssigneeUserId, scope.user());
        if (!scope.repair().departmentIds().isEmpty()) {
          allowed.or().in(RepairOrder::getDepartmentOrgId, scope.repair().departmentIds());
        }
        if (scope.repair().owner()) {
          allowed.or().eq(RepairOrder::getReporterUserId, scope.user());
        }
      });
    }
    var period = scope.period();
    if (period.start() != null) {
      rows.ge(RepairOrder::getReportedAt, period.start().atStartOfDay())
          .lt(RepairOrder::getReportedAt, period.end().plusDays(1).atStartOfDay());
    }
    return wrapper;
  }

  public Set<String> fields() {
    return FIELDS.keySet();
  }

  public Object value(RepairOrder row, String field) {
    return FIELDS.get(field).apply(row);
  }

  public Query ordered(
      Map<String, String> params,
      Map<String, String> filters,
      boolean export,
      long tenant,
      long user,
      BiConsumer<LambdaQueryWrapper<RepairOrder>, Boolean> scope,
      Consumer<LambdaQueryWrapper<RepairOrder>> acceptance) {
    return new Query(orderedRows(params, filters, export, tenant, user, scope, acceptance));
  }

  public Query query(
      Map<String, String> params,
      Map<String, String> filters,
      String queue,
      boolean export,
      long tenant,
      long user,
      BiConsumer<LambdaQueryWrapper<RepairOrder>, Boolean> scope,
      Consumer<LambdaQueryWrapper<RepairOrder>> acceptance) {
    return new Query(queryRows(params, filters, queue, export, tenant, user, scope, acceptance));
  }

  public Page<RepairOrder> page(Query query, long page, long size, boolean count) {
    var result = mapper.selectPage(new Page<RepairOrder>(page, size, count), query.rows);
    collaborators.hydrate(result.getRecords());
    return result;
  }

  public Page<RepairListRow> listPage(Query query, long page, long size, long userId) {
    var result = mapper.selectListPage(
        new Page<>(page, size), query.rows, userId, RepairOrderStatus.PENDING_CLAIM.code(),
        RepairCandidateStatus.PENDING_CLAIM.code());
    collaborators.hydrate(result.getRecords());
    return result;
  }

  public long count(Query query) {
    return mapper.selectCount(query.rows);
  }

  private static final List<String> QUEUES =
      java.util.Arrays.stream(RepairQueue.values()).map(RepairQueue::code).toList();
  private static final Map<String, SFunction<RepairOrder, ?>> FIELDS =
      Map.ofEntries(
          Map.entry("orderNo", RepairOrder::getOrderNo),
          Map.entry("equipmentCode", RepairOrder::getEquipmentCode),
          Map.entry("equipmentName", RepairOrder::getEquipmentName),
          Map.entry("description", RepairOrder::getDescription),
          Map.entry("department", RepairOrder::getDepartment),
          Map.entry("reporter", RepairOrder::getReporter),
          Map.entry("assignee", RepairOrder::getAssignee),
          Map.entry("severity", RepairOrder::getSeverity),
          Map.entry("status", RepairOrder::getStatus),
          Map.entry("reportedAt", RepairOrder::getReportedAt));
  private static final Map<String, AdvancedFilters.Field<RepairOrder>> ADVANCED_FIELDS =
      advancedFields();

  private static Map<String, AdvancedFilters.Field<RepairOrder>> advancedFields() {
    Map<String, AdvancedFilters.Field<RepairOrder>> result = new HashMap<>();
    FIELDS.forEach(
        (key, column) ->
            result.put(
                key,
                new AdvancedFilters.Field<>(
                    column,
                    "reportedAt".equals(key)
                        ? AdvancedFilters.Kind.DATE
                        : List.of("status", "severity").contains(key)
                            ? AdvancedFilters.Kind.CHOICE
                            : AdvancedFilters.Kind.TEXT)));
    result.put(
        "faultType",
        new AdvancedFilters.Field<>(RepairOrder::getFaultType, AdvancedFilters.Kind.TEXT));
    result.put(
        "repairAction",
        new AdvancedFilters.Field<>(RepairOrder::getRepairAction, AdvancedFilters.Kind.TEXT));
    result.put(
        "acceptanceComment",
        new AdvancedFilters.Field<>(RepairOrder::getAcceptanceComment, AdvancedFilters.Kind.TEXT));
    result.put(
        "completedAt",
        new AdvancedFilters.Field<>(RepairOrder::getCompletedAt, AdvancedFilters.Kind.DATE));
    result.put(
        "downtimeMinutes",
        new AdvancedFilters.Field<>(RepairOrder::getDowntimeMinutes, AdvancedFilters.Kind.NUMBER));
    return Map.copyOf(result);
  }

  private LambdaQueryWrapper<RepairOrder> orderedRows(
      Map<String, String> params,
      Map<String, String> filters,
      boolean export,
      long tenant,
      long user,
      java.util.function.BiConsumer<LambdaQueryWrapper<RepairOrder>, Boolean> scope,
      java.util.function.Consumer<LambdaQueryWrapper<RepairOrder>> acceptance) {
    var query =
        queryRows(
            params,
            filters,
            params.getOrDefault("queue", "all"),
            export,
            tenant,
            user,
            scope,
            acceptance);
    String sort = params.getOrDefault("sortBy", "reportedAt"),
        direction = params.getOrDefault("direction", "desc");
    if (sort.startsWith("custom:")) return query;
    if (!FIELDS.containsKey(sort) || !List.of("asc", "desc").contains(direction))
      throw new LocalizedArgumentException("server.repair.message0007");
    query.orderBy(true, "asc".equals(direction), FIELDS.get(sort)).orderByAsc(RepairOrder::getId);
    return query;
  }

  private LambdaQueryWrapper<RepairOrder> queryRows(
      Map<String, String> params,
      Map<String, String> filters,
      String queue,
      boolean export,
      long tenant,
      long user,
      java.util.function.BiConsumer<LambdaQueryWrapper<RepairOrder>, Boolean> scope,
      java.util.function.Consumer<LambdaQueryWrapper<RepairOrder>> acceptance) {
    if (!QUEUES.contains(queue)) throw new LocalizedArgumentException("server.repair.message0008");
    String keyword = text(params.get("keyword"));
    var q =
        new LambdaQueryWrapper<RepairOrder>()
            .eq(RepairOrder::getTenantId, tenant)
            .eq(RepairOrder::getDeleted, 0);
    if (!keyword.isEmpty())
      q.and(
          w ->
              w.like(RepairOrder::getOrderNo, keyword)
                  .or()
                  .like(RepairOrder::getEquipmentCode, keyword)
                  .or()
                  .like(RepairOrder::getEquipmentName, keyword)
                  .or()
                  .like(RepairOrder::getDescription, keyword)
                  .or()
                  .like(RepairOrder::getDepartment, keyword)
                  .or()
                  .like(RepairOrder::getFaultType, keyword)
                  .or()
                  .like(RepairOrder::getReporter, keyword)
                  .or()
                  .like(RepairOrder::getAssignee, keyword));
    for (String field : List.of("status", "severity", "department")) {
      String value = text(params.get(field));
      if (!value.isEmpty()) q.eq(FIELDS.get(field), value);
    }
    for (var entry : filters.entrySet()) {
      String value = text(entry.getValue());
      if (value.isEmpty()) continue;
      switch (entry.getKey()) {
        case "reportedAt" ->
            q.apply(
                "DATE_FORMAT(reported_at, '%Y-%m-%d %H:%i') LIKE {0}",
                "%" + value.replace('T', ' ') + "%");
        case "status", "severity" -> q.eq(FIELDS.get(entry.getKey()), value);
        default -> q.like(FIELDS.get(entry.getKey()), value);
      }
    }
    AdvancedFilters.apply(q, params.get("advanced"), ADVANCED_FIELDS, json);
    scope.accept(q, export);
    switch (queue) {
      case "owned" -> q.eq(RepairOrder::getAssigneeUserId, user);
      case "mine" ->
          q.eq(RepairOrder::getAssigneeUserId, user)
              .in(
                  RepairOrder::getStatus,
                  List.of(RepairOrderStatus.PROCESSING.code(), RepairOrderStatus.SUSPENDED.code()));
      case "pending" ->
          q.eq(RepairOrder::getStatus, RepairOrderStatus.PENDING_CLAIM.code())
              .apply(
                  "id IN (SELECT order_id FROM eam_repair_candidate WHERE tenant_id={0} AND"
                      + " user_id={1} AND status={2})",
                  tenant, user, RepairCandidateStatus.PENDING_CLAIM.code());
      case "accept" -> {
        q.eq(RepairOrder::getStatus, RepairOrderStatus.PENDING_ACCEPTANCE.code());
        acceptance.accept(q);
      }
      case "created" -> q.eq(RepairOrder::getReporterUserId, user);
      case "dispatch" -> q.eq(RepairOrder::getStatus, RepairOrderStatus.PENDING_DISPATCH.code());
      default -> {}
    }
    return q;
  }

  private static String text(String value) {
    String result = value == null ? "" : value.trim();
    if (result.length() > 200) throw new LocalizedArgumentException("server.repair.message0009");
    return result;
  }
}
