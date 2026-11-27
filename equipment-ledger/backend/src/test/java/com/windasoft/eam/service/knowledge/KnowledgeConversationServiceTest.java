package com.windasoft.eam.service.knowledge;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.knowledge.KnowledgeConversationViews.Exchange;
import com.windasoft.eam.dto.knowledge.KnowledgeViews.Citation;
import com.windasoft.eam.repository.knowledge.KnowledgeConversationRepository.ExchangeRow;
import com.windasoft.eam.dto.system.PermissionScope;
import com.windasoft.eam.repository.knowledge.*;
import com.windasoft.eam.service.system.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.*;

class KnowledgeConversationServiceTest {
  final KnowledgeConversationRepository repo=mock(KnowledgeConversationRepository.class);
  final KnowledgeSearchRepository sources=mock(KnowledgeSearchRepository.class);
  final KnowledgeAnswerService answers=mock(KnowledgeAnswerService.class);
  final AuthContext auth=mock(AuthContext.class);
  final PermissionService permissions=mock(PermissionService.class);
  final TransactionTemplate tx=mock(TransactionTemplate.class);
  final String key="00000000-0000-0000-0000-000000000001";
  KnowledgeConversationService service(){
    when(repo.equipment(anyLong(),anyLong(),anyLong())).thenReturn(null);
    when(repo.existing(anyLong(),anyLong(),anyString())).thenReturn(null);
    when(auth.tenantId()).thenReturn(10L);when(auth.userId()).thenReturn(20L);
    when(permissions.scope("knowledge",PermissionAction.VIEW)).thenReturn(new PermissionScope(true,null,Set.of(),false));
    when(tx.execute(any())).thenAnswer(i->((TransactionCallback<?>)i.getArgument(0)).doInTransaction(mock(TransactionStatus.class)));
    return new KnowledgeConversationService(repo,sources,answers,auth,permissions,tx);
  }
  @Test void foreignUserCannotReadHistory(){
    var service=service();assertThrows(org.springframework.web.server.ResponseStatusException.class,()->service.history(30));
    verify(repo,never()).exchanges(anyLong(),anyLong(),anyInt(),anyInt());
  }
  @Test void duplicateSuccessfulRequestDoesNotCallModelAgain() throws Exception {
    var service=service();when(repo.owner(10,20,30,true)).thenReturn(true);
    when(repo.existing(10,30,key)).thenReturn(new ExchangeRow(40,"question","answer","SUCCEEDED"));
    assertEquals("answer",((Exchange)service.ask(30,key,"question")).answer());verifyNoInteractions(answers);
  }
  @Test void duplicateKeyWithDifferentQuestionIsRejected(){
    var service=service();when(repo.owner(10,20,30,true)).thenReturn(true);
    when(repo.existing(10,30,key)).thenReturn(new ExchangeRow(40,"original","answer","SUCCEEDED"));
    assertThrows(org.springframework.web.server.ResponseStatusException.class,()->service.ask(30,key,"other"));verifyNoInteractions(answers);
  }
  @Test
  void historyHidesDerivedAnswerAfterSourceRevocation() {
    var service = service();
    when(repo.owner(10, 20, 30, false)).thenReturn(true);
    when(repo.exchanges(10, 30, 1, 50))
        .thenReturn(List.of(new ExchangeRow(40, "question", "sensitive answer", "SUCCEEDED")));
    when(repo.citations(10, List.of(40L))).thenReturn(Map.of(40L, List.of(99L)));
    var turn = service.history(30).data().getFirst();
    assertTrue(turn.restricted());
    assertFalse(turn.answer().contains("sensitive"));
  }

  @Test
  void historyLoadsVisibleChunksOnceAndKeepsEachAnswerInSourceOrder() {
    var service = service();
    when(repo.owner(10, 20, 30, false)).thenReturn(true);
    when(repo.exchanges(10, 30, 1, 50))
        .thenReturn(
            List.of(
                new ExchangeRow(41, "newer", "hidden", "SUCCEEDED"),
                new ExchangeRow(40, "older", "visible", "SUCCEEDED")));
    when(repo.citations(10, List.of(40L, 41L)))
        .thenReturn(Map.of(40L, List.of(102L, 101L), 41L, List.of(102L, 103L)));
    when(sources.chunks(
            eq(10L), any(), argThat(ids -> Set.copyOf(ids).equals(Set.of(101L, 102L, 103L)))))
        .thenReturn(List.of(citation("101"), citation("102")));

    var turns = service.history(30).data();

    assertEquals(
        List.of("102", "101"), turns.getFirst().citations().stream().map(Citation::chunkId).toList());
    assertTrue(turns.getLast().restricted());
    assertTrue(turns.getLast().citations().isEmpty());
    verify(sources, times(1)).chunks(eq(10L), any(), anyList());
  }

  @Test
  void followUpBatchesCitationChecksAndUsesThreeMostRecentVisibleQuestions() throws Exception {
    var service = service();
    when(repo.owner(10, 20, 30, true)).thenReturn(true);
    when(repo.exchanges(10, 30, 1, 50)).thenReturn(List.of(
        new ExchangeRow(46, "revoked", "hidden", "SUCCEEDED"),
        new ExchangeRow(45, "recent", "ok", "SUCCEEDED"),
        new ExchangeRow(44, "failed", "", "FAILED"),
        new ExchangeRow(43, "middle", "ok", "SUCCEEDED"),
        new ExchangeRow(42, "long".repeat(101), "ok", "SUCCEEDED"),
        new ExchangeRow(41, "older", "ok", "SUCCEEDED"),
        new ExchangeRow(40, "oldest", "ok", "SUCCEEDED")));
    when(repo.citations(10, List.of(46L, 45L, 43L, 41L, 40L)))
        .thenReturn(Map.of(46L, List.of(106L), 45L, List.of(105L), 43L, List.of(103L)));
    when(sources.chunks(eq(10L), any(), anyList())).thenReturn(List.of(citation("103"), citation("105")));
    when(answers.ask(eq("question"), anyList(), isNull()))
        .thenReturn(Map.of("answer", "ok", "citations", List.of()));

    service.ask(30, key, "question");

    verify(repo).citations(10, List.of(46L, 45L, 43L, 41L, 40L));
    verify(sources).chunks(eq(10L), any(), anyList());
    verify(answers).ask("question", List.of("older", "middle", "recent"), null);
  }

  private static Citation citation(String id) {
    return new Citation(id, "8", "9", "Manual", 1, "excerpt", true, null);
  }

  @Test void failedTurnIsMarkedAndNewRequestCanRetry() throws Exception {
    var service=service();when(repo.owner(10,20,30,true)).thenReturn(true);
    when(answers.ask(eq("question"),anyList(),isNull())).thenThrow(new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"小卓尚未启用"));
    var failure=assertThrows(KnowledgeConversationService.TurnFailed.class,()->service.ask(30,key,"question"));
    verify(repo).fail(eq(10L),anyLong());
    var event=KnowledgeAnswerExecution.failure(failure);assertEquals("AI_TURN_FAILED",event.get("code"));assertEquals(503,event.get("status"));assertEquals("小卓尚未启用",event.get("message"));
    when(answers.ask(eq("question"),anyList(),isNull())).thenReturn(Map.of("answer","answer","citations",List.of()));
    assertEquals("answer",((Map<?,?>)service.ask(30,"00000000-0000-0000-0000-000000000002","question")).get("answer"));
  }
  @Test void transportFailureDoesNotAuthorizeANewBillableRequest(){
    var event=KnowledgeAnswerExecution.failure(new java.io.IOException("network unavailable"));
    assertEquals("REQUEST_ERROR",event.get("code"));
  }
  @Test void businessHistoryDoesNotPersistFiguresOutsideTheirOriginalDataScope() throws Exception {
    var service=service();when(repo.owner(10,20,30,true)).thenReturn(true);
    doAnswer(i->{((java.util.function.Consumer<TransactionStatus>)i.getArgument(0)).accept(mock(TransactionStatus.class));return null;}).when(tx).executeWithoutResult(any());
    when(answers.ask(eq("question"),anyList(),isNull())).thenReturn(Map.of("answer","设备数量987654","citations",List.of(),"businessQueries",List.of()));
    var result=(Map<?,?>)service.ask(30,key,"question");assertTrue(result.get("answer").toString().contains("987654"));
    verify(repo).finish(eq(10L),anyLong(),argThat(text->!text.contains("987654")&&text.contains("当前权限")),eq(List.of()));
  }

}
