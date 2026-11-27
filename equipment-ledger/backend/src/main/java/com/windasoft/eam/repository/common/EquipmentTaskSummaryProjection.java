package com.windasoft.eam.repository.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.dto.experience.EquipmentTaskSummary;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/** 档案只取列表所需标签；人员仍来自覆盖过历史快照的关系视图。 */
public final class EquipmentTaskSummaryProjection {
  private EquipmentTaskSummaryProjection() {}

  public static final String COLUMNS = """
      t.id,t.code,t.status,t.created_at,t.owner_id,
      JSON_OBJECT('planName',JSON_EXTRACT(t.snapshot,'$.planName'),
                  'name',JSON_EXTRACT(t.snapshot,'$.name'),
                  'equipmentName',JSON_EXTRACT(t.snapshot,'$.equipmentName'),
                  'owners',JSON_EXTRACT(t.snapshot,'$.owners')) AS archive_labels
      """;

  public static EquipmentTaskSummary row(
      ResultSet row, ObjectMapper json, String kind, String createdAt, String deadline)
      throws SQLException {
    try {
      return new EquipmentTaskSummary(
          row.getLong("id"), row.getString("code"), kind, row.getString("status"), createdAt,
          Objects.toString(deadline, ""), row.getObject("owner_id", Long.class),
          json.readValue(row.getString("archive_labels"), EquipmentTaskSummary.Labels.class));
    } catch (JsonProcessingException invalid) {
      throw new SQLException("设备档案的任务标签格式无效", invalid);
    }
  }
}
