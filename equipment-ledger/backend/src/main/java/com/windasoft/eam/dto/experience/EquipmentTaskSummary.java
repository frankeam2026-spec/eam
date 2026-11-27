package com.windasoft.eam.dto.experience;

import java.util.List;

/** 设备档案使用的任务摘要，保留日期与日期时间各自的截止口径。 */
public record EquipmentTaskSummary(
    long id,
    String code,
    String kind,
    String status,
    String createdAt,
    String deadline,
    Long assigneeId,
    Labels labels) {
  public record Labels(String planName, String name, String equipmentName, List<String> owners) {}

  public String title() {
    if (labels.planName() != null && !labels.planName().isBlank()) {
      return labels.planName();
    }
    if (labels.name() != null && !labels.name().isBlank()) {
      return labels.name();
    }
    return labels.equipmentName() == null ? "" : labels.equipmentName();
  }

  public List<String> ownerIds() {
    if (assigneeId != null) {
      return List.of(assigneeId.toString());
    }
    return labels.owners() == null ? List.of() : labels.owners();
  }
}
