package com.windasoft.eam.dto.experience;

import com.windasoft.eam.dto.equipment.EquipmentInstalledSpareView;
import java.util.List;

public final class EquipmentExperienceViews {
  private EquipmentExperienceViews() {}

  public record Overview(
      List<EquipmentAttentionItem> tasks,
      List<EquipmentAttentionItem> anomalies,
      List<EquipmentInstalledSpareView> installed,
      int installedTotal,
      Counts counts,
      Access access,
      String state,
      String owner) {}

  public record AttentionPage(List<EquipmentAttentionItem> data, int total, boolean accessible) {}

  public record Counts(int repair, int maintenance, int inspection, int anomaly) {}

  public record Access(boolean repair, boolean maintenance, boolean inspection, boolean anomaly) {}
}
