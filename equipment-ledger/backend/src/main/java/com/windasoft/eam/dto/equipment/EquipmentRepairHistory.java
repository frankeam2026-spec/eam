package com.windasoft.eam.dto.equipment;

import com.windasoft.eam.dto.common.PageResult.Page;
import java.time.LocalDate;
import java.util.List;

/** 设备维修页共用的报修日期范围、故障分布及有权查看的工单明细。 */
public record EquipmentRepairHistory(
    Period period, List<Row> data, Page page, List<Bucket> faultTypes, List<Bucket> faultCauses, Reliability reliability) {
  /** 时长统一为十进制小时；null表示无有效样本，不能解释为零。 */
  public record Reliability(String mttrHours, long mttrSamples, String mtbfHours, long mtbfSamples) {}

  public enum Range { RECENT, ALL, CUSTOM }

  public record Period(Range range, LocalDate start, LocalDate end, String timeField) {}

  public record Row(
      String id, String number, String time, String description, String person, String status,
      String result, String reporter, String resolvedAt) {}

  public record Bucket(String key, String label, long count) {}
}
