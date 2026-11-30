package com.windasoft.eam.service.equipment;

import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.domain.repair.RepairOrderStatus;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.dto.common.PageResult.Page;
import com.windasoft.eam.dto.equipment.EquipmentHistoryView;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Period;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Range;
import com.windasoft.eam.dto.equipment.EquipmentView;
import com.windasoft.eam.dto.system.PermissionScope;
import com.windasoft.eam.entity.equipment.Equipment;
import com.windasoft.eam.entity.equipment.EquipmentHistory;
import com.windasoft.eam.repository.equipment.EquipmentHistoryRepository;
import com.windasoft.eam.repository.repair.RepairQueryRepository;
import com.windasoft.eam.repository.repair.RepairQueryRepository.EquipmentArchiveScope;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 设备履历用例：聚合历史事件、维修和已安装备件等数据，不改变业务记录。 */
@Service
public class EquipmentHistoryQueryService {
  private final RepairQueryRepository repairs;
  private final EquipmentHistoryRepository history;
  private final EquipmentInstalledSpareService installedSpares;
  private final AuthContext auth;
  private final PermissionService permissions;

  public EquipmentHistoryQueryService(
      RepairQueryRepository repairs,
      EquipmentHistoryRepository history,
      EquipmentInstalledSpareService installedSpares,
      AuthContext auth,
      PermissionService permissions) {
    this.repairs = repairs;
    this.history = history;
    this.installedSpares = installedSpares;
    this.auth = auth;
    this.permissions = permissions;
  }

  @Transactional(readOnly = true)
  public EquipmentHistoryView history(Equipment equipment, EquipmentView equipmentView) {
    return history(equipment, equipmentView, true);
  }

  /** 旧调用方默认获取完整维修履历，设备档案页面在打开维修页签时独立查询。 */
  @Transactional(readOnly = true)
  public EquipmentHistoryView history(Equipment equipment, EquipmentView equipmentView, boolean includeRepairs) {
    var repairHistory =
        includeRepairs ? repairs.historyByEquipment(
                auth.tenantId(), equipment.getId(), equipment.getEquipmentCode())
            .stream()
            .filter(
                row -> {
                  try {
                    permissions.checkRepair(row, PermissionAction.VIEW);
                    return true;
                  } catch (ResponseStatusException denied) {
                    return false;
                  }
                })
            .map(
                row ->
                    Map.<String, Object>ofEntries(
                        Map.entry("number", safe(row.getOrderNo())),
                        Map.entry(
                            "time",
                            row.getReportedAt() == null ? "" : row.getReportedAt().toString()),
                        Map.entry("description", safe(row.getDescription())),
                        Map.entry("person", safe(row.getAssignee())),
                        Map.entry("status", safe(row.getStatus())),
                        Map.entry("result", safe(row.getRepairAction()))))
            .toList() : List.<Map<String, Object>>of();

    var records =
        history.list(auth.tenantId(), equipment.getId()).stream()
            .map(EquipmentHistoryQueryService::historyRow)
            .toList();

    return new EquipmentHistoryView(
        installedSpares.list(auth.tenantId(), equipment.getId()),
        equipmentView,
        repairHistory,
        records.stream().filter(row -> "MAINTENANCE".equals(row.get("type"))).toList(),
        records.stream().filter(row -> "INSPECTION".equals(row.get("type"))).toList(),
        records.stream().filter(row -> "SPARE_CHANGE".equals(row.get("type"))).toList());
  }

  /** 同一报修日期范围用于明细和两份分布，授权范围先于统计和分页应用。 */
  @Transactional(readOnly = true)
  public EquipmentRepairHistory repairHistory(
      Equipment equipment, Range range, LocalDate start, LocalDate end, int page, int size) {
    if (page < 1 || size < 1 || size > 100) {
      throw new LocalizedArgumentException("server.common.message0003");
    }
    LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
    var period = switch (range) {
      case RECENT -> new Period(range, today.minusMonths(12), today, "reportedAt");
      case ALL -> new Period(range, null, null, "reportedAt");
      case CUSTOM -> {
        if (start == null || end == null || end.isBefore(start) || end.isAfter(today)) {
          throw new LocalizedArgumentException("server.experience.message0010");
        }
        yield new Period(range, start, end, "reportedAt");
      }
    };
    PermissionScope read;
    try {
      read = permissions.repair(PermissionAction.VIEW.code());
    } catch (ResponseStatusException denied) {
      if (denied.getStatusCode() != HttpStatus.FORBIDDEN) {
        throw denied;
      }
      // 与原履历相同：无维修查看授权时，已接单人员仍能查看自己的工单。
      read = new PermissionScope(false, null, Set.of(), false);
    }
    var scope = new EquipmentArchiveScope(auth.tenantId(), auth.userId(), equipment.getId(),
        equipment.getEquipmentCode(), read, period);
    var rows = repairs.equipmentArchivePage(scope, page, size);
    var data = rows.getRecords().stream().map(row -> new EquipmentRepairHistory.Row(
        row.getId().toString(), safe(row.getOrderNo()),
        row.getReportedAt() == null ? "" : row.getReportedAt().toString(),
        safe(row.getDescription()), safe(row.getAssignee()), safe(row.getStatus()),
        safe(row.getRepairAction()), safe(row.getReporter()), resolvedAt(row))).toList();
    var totals = repairs.equipmentReliability(scope);
    var reliability = new EquipmentRepairHistory.Reliability(
        averageHours(totals.repairSeconds(), totals.repairSamples()), totals.repairSamples(),
        averageHours(totals.intervalSeconds(), totals.intervalSamples()), totals.intervalSamples());
    return new EquipmentRepairHistory(period, data, new Page(page, size, rows.getTotal()),
        repairs.equipmentFaultDistribution(scope, false), repairs.equipmentFaultDistribution(scope, true), reliability);
  }

  /** 与维修指标口径一致：打回后遗留的结束时间不代表当前已解决；历史缺失或倒置时点不补造。 */
  private static String resolvedAt(RepairOrder row) {
    if (!(RepairOrderStatus.PENDING_ACCEPTANCE.code().equals(row.getStatus())
        || RepairOrderStatus.COMPLETED.code().equals(row.getStatus()))
        || row.getCompletedAt() == null || row.getReportedAt() == null
        || row.getCompletedAt().isBefore(row.getReportedAt())) return null;
    return row.getCompletedAt().toString();
  }

  /** 报修至已解决及恢复至下次报修均按秒聚合后求平均，最后换算小时，避免逐单舍入误差。 */
  private static String averageHours(BigDecimal seconds, long samples) {
    if (samples == 0) return null;
    return seconds.divide(BigDecimal.valueOf(samples).multiply(BigDecimal.valueOf(3600)),
        2, RoundingMode.HALF_UP).toPlainString();
  }

  private static Map<String, Object> historyRow(EquipmentHistory event) {
    // 保留历史 API 已发布的字段与时间戳类型，避免存储重构改变响应契约。
    var row = new LinkedHashMap<String, Object>();
    row.put("type", event.getRecordType());
    row.put("number", event.getRecordNo());
    row.put("time", event.getOccurredAt());
    row.put("description", event.getDescription());
    row.put("person", event.getOperatorName());
    row.put("status", event.getStatus());
    row.put("result", event.getResult());
    return row;
  }

  private static String safe(String value) {
    return value == null ? "" : value;
  }
}
