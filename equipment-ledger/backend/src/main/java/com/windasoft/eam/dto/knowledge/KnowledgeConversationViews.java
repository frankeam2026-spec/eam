package com.windasoft.eam.dto.knowledge;

import com.windasoft.eam.dto.knowledge.KnowledgeViews.Citation;
import java.time.LocalDateTime;
import java.util.List;

public final class KnowledgeConversationViews {
  private KnowledgeConversationViews() {}

  public record Created(String id) {}

  public record Conversation(String id, String title, LocalDateTime updatedAt) {}

  public record Conversations(List<Conversation> data, long total) {}

  public record Exchange(
      String id, String question, String status, String answer,
      List<Citation> citations, boolean restricted) {}

  public record History(List<Exchange> data, long total, String equipmentId) {}
}
