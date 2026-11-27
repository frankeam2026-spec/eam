package com.windasoft.eam.controller.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.windasoft.eam.dto.common.SuccessResponse;
import com.windasoft.eam.dto.knowledge.KnowledgeConversationViews.Conversations;
import com.windasoft.eam.dto.knowledge.KnowledgeConversationViews.Created;
import com.windasoft.eam.dto.knowledge.KnowledgeConversationViews.History;
import com.windasoft.eam.service.knowledge.KnowledgeAnswerExecution;
import com.windasoft.eam.service.knowledge.KnowledgeAnswerService;
import com.windasoft.eam.service.knowledge.KnowledgeConversationService;
import java.util.Set;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/v1/knowledge/assistant")
public class KnowledgeAssistantController {
  private static final Set<Integer> PAGE_SIZES = Set.of(20, 50, 100);
  private final KnowledgeAnswerExecution execution;
  private final KnowledgeAnswerService answers;
  private final KnowledgeConversationService conversations;

  public KnowledgeAssistantController(
      KnowledgeAnswerService answers, KnowledgeConversationService conversations,
      KnowledgeAnswerExecution execution) {
    this.answers = answers;
    this.conversations = conversations;
    this.execution = execution;
  }

  public record Question(String question) {}

  @PostMapping
  public Object ask(@RequestBody Question body) throws Exception {
    return answers.ask(body.question());
  }

  @PostMapping("/conversations")
  public Created create() {
    return conversations.create();
  }

  @GetMapping("/conversations")
  public Conversations list(
      @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
    checkPage(page, size);
    return conversations.list(page, size);
  }

  @GetMapping("/conversations/{id}")
  public History history(
      @PathVariable long id, @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "50") int size) {
    checkPage(page, size);
    return conversations.history(id, page, size);
  }

  @DeleteMapping("/conversations/{id}")
  public SuccessResponse delete(@PathVariable long id) {
    conversations.delete(id);
    return new SuccessResponse(true);
  }

  public record Turn(String question, String requestKey, JsonNode queryContext) {}

  public record Equipment(long equipmentId) {}

  @PutMapping("/conversations/{id}/equipment")
  public SuccessResponse equipment(@PathVariable long id, @RequestBody Equipment body) {
    conversations.bind(id, body.equipmentId());
    return new SuccessResponse(true);
  }

  @PostMapping("/conversations/{id}")
  public Object turn(@PathVariable long id, @RequestBody Turn body) throws Exception {
    return conversations.ask(id, body.requestKey(), body.question(), body.queryContext());
  }

  @PostMapping(value = "/conversations/{id}/stream", produces = "text/event-stream")
  public SseEmitter stream(@PathVariable long id, @RequestBody Turn body) {
    return execution.start(id, body.requestKey(), body.question(), body.queryContext());
  }

  private static void checkPage(int page, int size) {
    if (page < 1 || !PAGE_SIZES.contains(size)) throw new IllegalArgumentException("分页参数无效");
  }
}
