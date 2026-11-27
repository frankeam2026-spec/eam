package com.windasoft.eam.repository.knowledge;

import com.windasoft.eam.dto.knowledge.KnowledgeConversationViews.Conversation;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class KnowledgeConversationRepository {
  public record ExchangeRow(long id, String question, String answer, String status) {}

  private static final RowMapper<ExchangeRow> EXCHANGE =
      (rs, row) -> new ExchangeRow(
          rs.getLong("id"), rs.getString("question"), rs.getString("answer"), rs.getString("status"));

  private final JdbcTemplate db;
  public KnowledgeConversationRepository(JdbcTemplate db){this.db=db;}
  public void create(long tenant,long user,long id){db.update("INSERT INTO eam_ai_conversation(id,tenant_id,user_id,title) VALUES(?,?,?,'新对话')",id,tenant,user);}
  public List<Conversation> list(long tenant, long user, int page, int size) {
    return db.query("""
        SELECT id, title, updated_at FROM eam_ai_conversation
        WHERE tenant_id=? AND user_id=? AND deleted=FALSE
        ORDER BY updated_at DESC, id DESC LIMIT ? OFFSET ?
        """, (rs, row) -> new Conversation(
            rs.getString("id"), rs.getString("title"), rs.getObject("updated_at", LocalDateTime.class)),
        tenant, user, size, (page - 1L) * size);
  }
  public long count(long tenant,long user){return db.queryForObject("SELECT COUNT(*) FROM eam_ai_conversation WHERE tenant_id=? AND user_id=? AND deleted=FALSE",Long.class,tenant,user);}
  public boolean owner(long tenant,long user,long id,boolean lock){
    return !db.queryForList("SELECT id FROM eam_ai_conversation WHERE tenant_id=? AND user_id=? AND id=? AND deleted=FALSE"+(lock?" FOR UPDATE":""),tenant,user,id).isEmpty();
  }
  public void delete(long tenant,long user,long id){db.update("UPDATE eam_ai_conversation SET deleted=TRUE WHERE tenant_id=? AND user_id=? AND id=?",tenant,user,id);}
  public Long equipment(long tenant,long user,long id){return db.queryForObject("SELECT equipment_id FROM eam_ai_conversation WHERE tenant_id=? AND user_id=? AND id=? AND deleted=FALSE",Long.class,tenant,user,id);}
  public void equipment(long tenant,long user,long id,long equipment){
    if(db.queryForObject("SELECT COUNT(*) FROM eam_ai_exchange WHERE tenant_id=? AND conversation_id=?",Integer.class,tenant,id)>0)throw new IllegalArgumentException("切换设备请新建对话");
    db.update("UPDATE eam_ai_conversation SET equipment_id=? WHERE tenant_id=? AND user_id=? AND id=? AND deleted=FALSE",equipment,tenant,user,id);
  }
  public List<ExchangeRow> exchanges(long tenant, long conversation, int page, int size) {
    return db.query("""
        SELECT id, question, answer, status FROM eam_ai_exchange
        WHERE tenant_id=? AND conversation_id=? ORDER BY id DESC LIMIT ? OFFSET ?
        """, EXCHANGE, tenant, conversation, size, (page - 1L) * size);
  }
  public long exchangeCount(long tenant,long conversation){return db.queryForObject("SELECT COUNT(*) FROM eam_ai_exchange WHERE tenant_id=? AND conversation_id=?",Long.class,tenant,conversation);}
  /** 历史页仅传入已验证归属的问答ID；保留每条回答原有的引用顺序。 */
  public Map<Long, List<Long>> citations(long tenant, List<Long> exchanges) {
    if (exchanges.isEmpty()) {
      return Map.of();
    }
    var arguments = new ArrayList<Object>();
    arguments.add(tenant);
    arguments.addAll(exchanges);
    var result = new HashMap<Long, List<Long>>();
    db.query(
        "SELECT exchange_id,chunk_id FROM eam_ai_exchange_citation WHERE tenant_id=? AND exchange_id IN ("
            + String.join(",", Collections.nCopies(exchanges.size(), "?"))
            + ") ORDER BY exchange_id,sort_no",
        row -> {
          result
              .computeIfAbsent(row.getLong("exchange_id"), ignored -> new ArrayList<>())
              .add(row.getLong("chunk_id"));
        },
        arguments.toArray());
    return result;
  }

  public ExchangeRow existing(long tenant, long conversation, String key) {
    var rows = db.query("""
        SELECT id, question, answer, status FROM eam_ai_exchange
        WHERE tenant_id=? AND conversation_id=? AND request_key=?
        """, EXCHANGE, tenant, conversation, key);
    return rows.isEmpty()?null:rows.getFirst();
  }
  public void start(long tenant,long conversation,long id,String key,String question){
    db.update("UPDATE eam_ai_exchange SET status='FAILED',completed_at=CURRENT_TIMESTAMP(6) WHERE tenant_id=? AND conversation_id=? AND status='RUNNING' AND lease_until<CURRENT_TIMESTAMP(6)",tenant,conversation);
    if(db.queryForObject("SELECT COUNT(*) FROM eam_ai_exchange WHERE tenant_id=? AND conversation_id=? AND status='RUNNING'",Integer.class,tenant,conversation)>0)
      throw new IllegalStateException("此对话正在回答，请稍后刷新");
    db.update("INSERT INTO eam_ai_exchange(id,tenant_id,conversation_id,request_key,question,status,lease_until) VALUES(?,?,?,?,?,'RUNNING',DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 3 MINUTE))",id,tenant,conversation,key,question);
    String title=question.substring(0,question.offsetByCodePoints(0,Math.min(100,question.codePointCount(0,question.length()))));
    db.update("UPDATE eam_ai_conversation SET title=CASE WHEN title='新对话' THEN ? ELSE title END,updated_at=CURRENT_TIMESTAMP(6) WHERE tenant_id=? AND id=?",title,tenant,conversation);
  }
  public void finish(long tenant,long exchange,String answer,List<Long> citations){
    if(db.update("UPDATE eam_ai_exchange SET answer=?,status='SUCCEEDED',completed_at=CURRENT_TIMESTAMP(6) WHERE tenant_id=? AND id=? AND status='RUNNING' AND lease_until>CURRENT_TIMESTAMP(6)",answer,tenant,exchange)!=1)throw new IllegalStateException("问答已超时，请刷新会话");
    for(int i=0;i<citations.size();i++)db.update("INSERT INTO eam_ai_exchange_citation(tenant_id,exchange_id,chunk_id,sort_no) VALUES(?,?,?,?)",tenant,exchange,citations.get(i),i);
  }
  public void fail(long tenant,long exchange){db.update("UPDATE eam_ai_exchange SET status='FAILED',completed_at=CURRENT_TIMESTAMP(6) WHERE tenant_id=? AND id=? AND status='RUNNING'",tenant,exchange);}
}
