package com.windasoft.eam.repository.inspection;

import static com.windasoft.eam.repository.common.SqlListFilters.Kind.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.dto.common.*;
import com.windasoft.eam.dto.experience.EquipmentTaskSummary;
import com.windasoft.eam.dto.inspection.InspectionStandardCandidate;
import com.windasoft.eam.dto.system.PermissionScope;
import com.windasoft.eam.domain.inspection.InspectionTaskStatus;
import com.windasoft.eam.repository.common.*;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.stereotype.Repository;

@Repository
public class InspectionListRepository {
  private final JdbcListRepository lists;
  private final ObjectMapper json;

  public InspectionListRepository(JdbcListRepository lists, ObjectMapper json) {
    this.lists = lists;
    this.json = json;
  }

  public record Selection(String kind, String from, SqlPredicate predicate, String order) {}

  public AssistantReadSource assistantSource(Selection selected){
    String select="CAST(t.id AS CHAR) id,t.code,COALESCE(o.name,'') department,CAST(t.department_id AS CHAR) departmentId,t.created_at createdAt";
    if(selected.kind().endsWith("tasks")){
      select="CAST(t.id AS CHAR) id,t.code,(SELECT p.name FROM eam_org_unit p WHERE p.tenant_id=t.tenant_id AND p.id="+taskPlanDepartment()+") department,CAST("+taskPlanDepartment()+" AS CHAR) departmentId,t.created_at createdAt";
      for(String key:List.of("equipmentName","planName","ownerName","shiftName","dueAt","expiresAt","startedAt","finishedAt","abnormal","checked","missing","expected"))select+=","+fields(selected.kind()).get(key).expression()+" `"+(key.equals("ownerName")?"owner":key)+"`";
      select+=",t.status,CAST(t.plan_id AS CHAR) planId,CAST(t.equipment_id AS CHAR) equipmentId,CAST(t.owner_id AS CHAR) ownerId,CAST(t.company_id AS CHAR) companyId,(SELECT c.name FROM eam_org_unit c WHERE c.tenant_id=t.tenant_id AND c.id=t.company_id) company";
    }else select+=",t.name,"+fields(selected.kind()).get("enabled").expression()+" status";
    return AssistantReadSource.selected(select,selected.from(),selected.predicate());
  }

  static String taskPlanDepartment() {
    return "COALESCE(dp.department_id,pp.department_id,t.department_id)";
  }

  static String j(String source, String key) {
    return "JSON_UNQUOTE(JSON_EXTRACT(t." + source + ",'$." + key + "'))";
  }

  static String names(String key) {
    return "(SELECT GROUP_CONCAT(u.display_name ORDER BY selected.ord SEPARATOR '、') FROM"
        + " JSON_TABLE(COALESCE(JSON_EXTRACT(t.snapshot,'$."
        + key
        + "'),JSON_ARRAY()),'$[*]' COLUMNS(ord FOR ORDINALITY,uid BIGINT PATH '$')) selected JOIN"
        + " eam_sys_user u ON u.id=selected.uid AND u.tenant_id=t.tenant_id)";
  }

  static SqlListFilters.Field f(String expression, SqlListFilters.Kind kind) {
    return new SqlListFilters.Field(expression, kind);
  }

  public static Map<String, SqlListFilters.Field> fields(String kind) {
    boolean task = kind.endsWith("tasks");
    String source = task ? "snapshot" : "payload";
    var fields = new LinkedHashMap<String, SqlListFilters.Field>();
    fields.put("code", f("t.code", TEXT));
    fields.put("createdAt", f("t.created_at", DATETIME));
    fields.put("departmentName", f("COALESCE(o.name,'')", TEXT));
    if (task) {
      for (String key : List.of("planName", "equipmentName", "typeName", "shiftName", "reviewMode"))
        fields.put(key, f(j(source, key), TEXT));
      fields.put("shiftDate", f("CAST(" + j(source, "shiftDate") + " AS DATE)", DATE));
      fields.put("status", f("t.status", CHOICE));
      fields.put("dueAt", f("t.due_at", DATETIME));
      fields.put("expiresAt", f("t.expires_at", DATETIME));
      fields.put("ownerNames", f(names("owners"), TEXT));
      fields.put("reviewerNames", f(names("reviewers"), TEXT));
      fields.put("ownerName", f("COALESCE(u.display_name,'')", TEXT));
      fields.put("reviewer", f(j("result", "review.reviewer"), TEXT));
      fields.put(
          "reviewedAt",
          f(
              "CAST(REPLACE(" + j("result", "review.reviewedAt") + ",'T',' ') AS DATETIME)",
              DATETIME));
      for (String key : List.of("startedAt", "finishedAt"))
        fields.put(key, f("CAST(REPLACE(" + j("result", key) + ",'T',' ') AS DATETIME)", DATETIME));
      fields.put("arrangementName", f("t.arrangement_name", TEXT));
      fields.put("businessDate", f("t.business_date", DATE));
      fields.put("equipmentCount", f("COALESCE(JSON_LENGTH(t.snapshot,'$.equipment'),0)", NUMBER));
      fields.put("expected", f("COALESCE(JSON_LENGTH(t.snapshot,'$.items'),0)", NUMBER));
      String checked =
          "(SELECT COUNT(*) FROM"
              + " JSON_TABLE(COALESCE(JSON_EXTRACT(t.result,'$.items'),JSON_ARRAY()),'$[*]'"
              + " COLUMNS(answer JSON PATH '$')) a WHERE"
              + " COALESCE(JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.skipped')),'false')<>'true' AND"
              + " (COALESCE(TRIM(JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.value'))),'')<>'' OR"
              + " JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.implicitNormal'))='true'))";
      fields.put("checked", f(checked, NUMBER));
      fields.put(
          "abnormal",
          f(
              "(SELECT COUNT(*) FROM"
                  + " JSON_TABLE(COALESCE(JSON_EXTRACT(t.result,'$.items'),JSON_ARRAY()),'$[*]'"
                  + " COLUMNS(answer JSON PATH '$')) a WHERE"
                  + " JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.abnormal'))='true' AND"
                  + " COALESCE(JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.skipped')),'false')<>'true')",
              NUMBER));
      fields.put("skipped", f("COALESCE(JSON_LENGTH(t.result,'$.skippedEquipmentIds'),0)", NUMBER));
      fields.put(
          "missing",
          f(
              "(SELECT COUNT(*) FROM"
                  + " JSON_TABLE(COALESCE(JSON_EXTRACT(t.snapshot,'$.items'),JSON_ARRAY()),'$[*]'"
                  + " COLUMNS(item JSON PATH '$')) i WHERE NOT EXISTS(SELECT 1 FROM"
                  + " JSON_TABLE(COALESCE(JSON_EXTRACT(t.result,'$.skippedEquipmentIds'),JSON_ARRAY()),'$[*]'"
                  + " COLUMNS(eid VARCHAR(30) PATH '$')) skipped WHERE"
                  + " skipped.eid=JSON_UNQUOTE(JSON_EXTRACT(i.item,'$.equipmentId'))) AND NOT"
                  + " EXISTS(SELECT 1 FROM"
                  + " JSON_TABLE(COALESCE(JSON_EXTRACT(t.result,'$.items'),JSON_ARRAY()),'$[*]'"
                  + " COLUMNS(answer JSON PATH '$')) a WHERE"
                  + " JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.id'))=JSON_UNQUOTE(JSON_EXTRACT(i.item,'$.id'))"
                  + " AND (COALESCE(TRIM(JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.value'))),'')<>'' OR"
                  + " JSON_UNQUOTE(JSON_EXTRACT(a.answer,'$.implicitNormal'))='true')))",
              NUMBER));
      String now = "CONVERT_TZ(UTC_TIMESTAMP(),'+00:00','+08:00')",
          finish = "COALESCE(NULLIF(" + j("result", "finishedAt") + ",'')," + now + ")";
      fields.put(
          "delayDays",
          f("GREATEST(0,CEIL(TIMESTAMPDIFF(SECOND,t.expires_at," + finish + ")/86400))", NUMBER));
      fields.put(
          "workSeconds",
          f(
              "CASE WHEN COALESCE("
                  + j("result", "startedAt")
                  + ",'')='' THEN 0 ELSE GREATEST(0,TIMESTAMPDIFF(SECOND,REPLACE("
                  + j("result", "startedAt")
                  + ",'T',' '),REPLACE("
                  + finish
                  + ",'T',' '))) END",
              NUMBER));
    } else {
      fields.put("name", f("t.name", TEXT));
      fields.put(
          "enabled",
          f(SqlListFilters.activationLabel("JSON_EXTRACT(t.payload,'$.enabled')=TRUE"), CHOICE));
      for (String key : List.of("typeName", "personMode", "remark"))
        fields.put(key, f(j(source, key), TEXT));
      for (String key : List.of("startDate", "endDate"))
        fields.put(key, kind.equals("periodic-plans")
            ? f("CAST(" + j(source, key) + " AS DATETIME)", DATETIME)
            : f("CAST(" + j(source, key) + " AS DATE)", DATE));
      fields.put("itemCount", f("COALESCE(JSON_LENGTH(t.payload,'$.items'),0)", NUMBER));
      fields.put("equipmentCount", f("COALESCE(JSON_LENGTH(t.payload,'$.details'),0)", NUMBER));
      if (kind.equals("daily-plans"))
        fields.put(
            "arrangementCount",
            f(
                "(SELECT COUNT(*) FROM eam_inspection_daily_arrangement a WHERE"
                    + " a.tenant_id=t.tenant_id AND a.plan_id=t.id)",
                NUMBER));
      fields.put("shiftCount", f("COALESCE(JSON_LENGTH(t.payload,'$.shifts'),0)", NUMBER));
      fields.put(
          "periodLabel",
          f("CONCAT(" + j(source, "period") + ",' '," + j(source, "unit") + ")", TEXT));
      fields.put(
          "nextAt",
          f(
              "(SELECT s.next_at FROM eam_inspection_schedule s WHERE s.tenant_id=t.tenant_id AND"
                  + " s.plan_id=t.id LIMIT 1)",
              DATETIME));
    }
    return fields;
  }

  public Selection select(
      long tenant,
      long user,
      String kind,
      PermissionScope scope,
      PermissionScope reviewScope,
      boolean export,
      Set<Long> organizationIds,
      ListQuery query,
      SqlPredicate custom,
      String customOrder) {
    if (!Set.of("standards", "daily-plans", "periodic-plans", "daily-tasks", "periodic-tasks")
        .contains(kind))
      throw new com.windasoft.eam.common.LocalizedArgumentException(
          "server.inspection.message0006");
    boolean task = kind.endsWith("tasks");
    String taskKind = kind.startsWith("daily") ? "daily" : "periodic";
    String from =
        "FROM "
            + (task ? "v_inspection_task" : "v_inspection_definition")
            + " t LEFT JOIN eam_org_unit o ON o.id=t.department_id AND o.tenant_id=t.tenant_id"
            + (task
                ? " LEFT JOIN eam_sys_user u ON u.id=t.owner_id AND u.tenant_id=t.tenant_id"
                    + " LEFT JOIN eam_inspection_daily_plan dp ON t.kind='daily' AND dp.tenant_id=t.tenant_id AND dp.id=t.plan_id"
                    + " LEFT JOIN eam_inspection_periodic_plan pp ON t.kind='periodic' AND pp.tenant_id=t.tenant_id AND pp.id=t.plan_id"
                : "");
    var predicate = SqlPredicate.of("t.tenant_id=? AND t.kind=?", tenant, task ? taskKind : kind);
    if (task) predicate = predicate.and(SqlPredicate.of("t.deleted=0"));
    var access =
        SqlScopes.scope(
            scope,
            task ? "t.company_id" : null,
            "t.department_id",
            task ? "t.owner_id" : "t.creator_id",
            user);
    var owner =
        task
            ? SqlPredicate.of(
                "EXISTS(SELECT 1 FROM eam_inspection_task_person p WHERE p.tenant_id=t.tenant_id"
                    + " AND p.task_id=t.id AND p.role_code='owner' AND p.user_id=?)",
                user)
            : SqlPredicate.of("1=0");
    var reviewers =
        task
            ? SqlPredicate.of(
                "EXISTS(SELECT 1 FROM eam_inspection_task_person p WHERE p.tenant_id=t.tenant_id"
                    + " AND p.task_id=t.id AND p.role_code='reviewer' AND p.user_id=?)",
                user)
            : SqlPredicate.of("1=0");
    var anyone =
        task
            ? SqlPredicate.of("t.person_mode='任何人可点检'")
                .or(
                    SqlPredicate.of("t.person_mode='现场直接点检'")
                        .and(
                            SqlScopes.scope(
                                scope, "t.company_id", "t.department_id", "t.owner_id", user)))
            : SqlPredicate.of("1=0");
    if (task && !export)
      access =
          access
              .or(owner)
              .or(reviewers)
              .or(anyone)
              .or(SqlPredicate.of("t.owner_id=? OR t.follow_up_user_id=?", user, user));
    predicate = predicate.and(access);
    if (organizationIds != null)
      predicate = predicate.and(SqlScopes.in(task ? taskPlanDepartment() : "t.department_id", organizationIds));
    if (task && !Set.of("全部", "all", "").contains(query.queue())) {
      if (query.queue().equals("我的待执行"))
        predicate =
            predicate
                .and(owner.or(anyone))
                .and(
                    SqlPredicate.of(
                        "(t.owner_id IS NULL OR t.owner_id=?) AND t.status IN (?,?,?,?,?)",
                        user,
                        InspectionTaskStatus.NOT_STARTED.code(),
                        InspectionTaskStatus.PENDING.code(),
                        InspectionTaskStatus.IN_PROGRESS.code(),
                        InspectionTaskStatus.EXPIRED.code(),
                        InspectionTaskStatus.REVIEW_REJECTED.code()));
      else if (query.queue().equals("我的待审核"))
        predicate =
            predicate
                .and(
                    reviewers.or(
                        SqlScopes.scope(
                            reviewScope, "t.company_id", "t.department_id", "t.owner_id", user)))
                .and(SqlPredicate.of("t.status=?", InspectionTaskStatus.PENDING_REVIEW.code()));
      else predicate = predicate.and(SqlPredicate.of("t.status=?", query.queue()));
    }
    var fields = fields(kind);
    predicate = predicate.and(SqlListFilters.apply(json, query, fields)).and(custom);
    if (!query.keyword().isBlank()) {
      var search = SqlPredicate.of("1=0");
      for (var field : fields.values())
        search = search.or(SqlListFilters.contains(field.expression(), query.keyword()));
      predicate = predicate.and(search);
    }
    String order =
        customOrder == null
            ? SqlListFilters.order(
                query, fields, task ? "t.due_at DESC,t.id DESC" : "t.created_at DESC,t.id DESC")
            : customOrder + " " + query.direction() + ",t.id " + query.direction();
    return new Selection(kind, from, predicate, order);
  }

  public Selection restrict(Selection selection, SqlPredicate extra) {
    return new Selection(
        selection.kind(), selection.from(), selection.predicate().and(extra), selection.order());
  }

  public boolean referencesFile(Selection selection, String id) {
    boolean task = selection.kind().endsWith("tasks");
    String source = task ? "snapshot" : "payload";
    var match =
        com.windasoft.eam.repository.common.SqlListFilters.contains(
            "CAST(t." + source + " AS CHAR)", id);
    if (task)
      match =
          match.or(
              com.windasoft.eam.repository.common.SqlListFilters.contains(
                  "CAST(t.result AS CHAR)", id));
    return !lists
        .rows(
            "t.id",
            selection.from(),
            selection.predicate().and(match),
            "t.id",
            com.windasoft.eam.dto.common.ListQuery.from(Map.of("size", "1")))
        .isEmpty();
  }

  public long count(Selection selection) {
    return lists.count(selection.from(), selection.predicate());
  }

  /** 周期任务可能关联多台设备，按关系表筛选，沿用列表的查看及任务参与人权限。 */
  public List<EquipmentTaskSummary> equipmentTaskSummaries(
      long tenant, long user, long equipmentId, String taskKind, PermissionScope read) {
    var selected = select(tenant, user, taskKind + "-tasks", read, read, false, null,
        ListQuery.from(Map.of()),
        SqlPredicate.of("""
            EXISTS (SELECT 1 FROM eam_inspection_task_equipment device
                    WHERE device.tenant_id=t.tenant_id AND device.task_id=t.id
                      AND device.equipment_id=?)
            """, equipmentId), null);
    return lists.project(
        EquipmentTaskSummaryProjection.COLUMNS + ",t.kind,t.expires_at",
        selected.from(), selected.predicate(),
        (row, index) -> EquipmentTaskSummaryProjection.row(row, json, row.getString("kind"),
            Objects.toString(row.getObject("created_at")).replace('T', ' '),
            Objects.toString(row.getObject("expires_at", LocalDateTime.class), "")));
  }

  public List<Map<String, Object>> page(Selection selection, ListQuery query) {
    var extras = new ArrayList<String>();
    for (var entry : fields(selection.kind()).entrySet())
      if (!Set.of("code", "createdAt", "status").contains(entry.getKey()))
        extras.add(entry.getValue().expression() + " AS `query_" + entry.getKey() + "`");
    return lists.rows(
        "t.*," + String.join(",", extras),
        selection.from(),
        selection.predicate(),
        selection.order(),
        query);
  }

  /** 标准从既有关系视图读取项目与附件，沿用同一授权筛选及排序，不再经过通用定义Map装配。 */
  public List<InspectionStandardCandidate> standardRows(Selection selection, ListQuery query) {
    return page(selection, query).stream().map(this::standardRow).toList();
  }

  private InspectionStandardCandidate standardRow(Map<String, Object> row) {
    try {
      var content =
          json.readValue(
              Objects.toString(row.get("payload")), InspectionStandardCandidate.Content.class);
      return new InspectionStandardCandidate(
          row.get("id").toString(),
          (String) row.get("code"),
          (String) row.get("name"),
          Objects.toString(row.get("department_id"), ""),
          ((Number) row.get("row_version")).intValue(),
          Objects.toString(row.get("created_at")).replace('T', ' '),
          content,
          (String) row.get("query_departmentName"),
          (String) row.get("query_typeName"),
          (String) row.get("query_personMode"),
          row.get("query_startDate") instanceof Date date ? date.toLocalDate() : null,
          row.get("query_endDate") instanceof Date date ? date.toLocalDate() : null,
          ((Number) row.get("query_itemCount")).longValue(),
          ((Number) row.get("query_equipmentCount")).longValue(),
          ((Number) row.get("query_shiftCount")).longValue(),
          (String) row.get("query_periodLabel"),
          row.get("query_nextAt") instanceof Timestamp time
              ? time.toLocalDateTime()
              : (LocalDateTime) row.get("query_nextAt"));
    } catch (JsonProcessingException invalid) {
      throw new LocalizedArgumentException("server.inspection.message0012");
    }
  }

  public Set<Long> taskOrganizationIds(Selection selection) {
    var ids = new HashSet<Long>();
    for (var row :
        lists.distinct(
            taskPlanDepartment() + " AS plan_department_id",
            selection.from(),
            selection.predicate()))
      for (Object value : row.values()) if (value instanceof Number n) ids.add(n.longValue());
    return ids;
  }

  public SqlPredicate deviceMatch(String equipmentId, String code) {
    var device =
        equipmentId.isBlank()
            ? SqlPredicate.of(
                "EXISTS(SELECT 1 FROM eam_equipment de WHERE de.tenant_id=t.tenant_id AND"
                    + " de.id=t.equipment_id AND de.deleted=0 AND de.equipment_code=?)",
                code)
            : SqlPredicate.of("t.equipment_id=?", equipmentId);
    return device.and(
        SqlPredicate.of(
            "t.due_at<=NOW() AND t.status NOT IN (?,?,?) AND (t.expires_at>=NOW() OR"
                + " t.status IN (?,?,?,?,?))",
            InspectionTaskStatus.CANCELLED.code(),
            InspectionTaskStatus.EXPIRED_CANCELLED.code(),
            InspectionTaskStatus.EXEMPT.code(),
            InspectionTaskStatus.PENDING.code(),
            InspectionTaskStatus.IN_PROGRESS.code(),
            InspectionTaskStatus.SUSPENDED.code(),
            InspectionTaskStatus.EXPIRED.code(),
            InspectionTaskStatus.REVIEW_REJECTED.code()));
  }
}
