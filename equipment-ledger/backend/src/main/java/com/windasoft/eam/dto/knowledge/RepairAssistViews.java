package com.windasoft.eam.dto.knowledge;

import com.windasoft.eam.dto.knowledge.KnowledgeViews.Citation;
import java.util.List;

public final class RepairAssistViews {
  private RepairAssistViews() {}

  public record Draft(String text, List<String> missingInfo, List<Citation> citations) {}

  public record Transcript(String text) {}
}
