package com.windasoft.eam.service.equipment;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.common.MessageContext;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.common.ListQuery;
import com.windasoft.eam.dto.common.PageResult;
import com.windasoft.eam.dto.equipment.EquipmentAssistantQuery;
import com.windasoft.eam.dto.equipment.EquipmentAssistantResult;
import com.windasoft.eam.dto.equipment.EquipmentHistoryView;
import com.windasoft.eam.dto.equipment.EquipmentListQuery;
import com.windasoft.eam.dto.equipment.EquipmentNavigationNode;
import com.windasoft.eam.dto.equipment.EquipmentOptions;
import com.windasoft.eam.dto.equipment.EquipmentOwnerView;
import com.windasoft.eam.dto.equipment.EquipmentPage;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Range;
import com.windasoft.eam.dto.equipment.EquipmentView;
import com.windasoft.eam.entity.basedata.BaseItem;
import com.windasoft.eam.entity.equipment.Equipment;
import com.windasoft.eam.entity.equipment.EquipmentOwner;
import com.windasoft.eam.entity.system.OrgUnit;
import com.windasoft.eam.repository.basedata.BaseItemRepository;
import com.windasoft.eam.repository.common.SqlPredicate;
import com.windasoft.eam.repository.equipment.EquipmentOwnerRepository;
import com.windasoft.eam.repository.equipment.EquipmentQueryRepository;
import com.windasoft.eam.repository.system.OrgUnitRepository;
import com.windasoft.eam.repository.system.SystemUserRepository;
import com.windasoft.eam.service.business.BusinessQueryService;
import com.windasoft.eam.service.business.BusinessValueService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 设备台账读取用例入口：组织筛选、数据范围、分页以及关联资料组装；不承担台账状态修改。 */
@Service
public class EquipmentQueryService {
  private final BusinessValueService custom;
  private final BusinessQueryService customQueries;

  private final EquipmentRelationsService relations;
  private final EquipmentQueryRepository repository;
  private final EquipmentOwnerRepository ownerRepository;
  private final EquipmentHistoryQueryService historyQueries;
  private final EquipmentAssistantQueryService assistantQueries;
  private final BaseItemRepository baseItems;
  private final OrgUnitRepository organizations;
  private final SystemUserRepository users;
  private final AuthContext auth;
  private final PermissionService permissions;
  private final ObjectMapper objectMapper;

  public EquipmentQueryService(
      EquipmentQueryRepository repository,
      EquipmentRelationsService relations,
      AuthContext auth,
      PermissionService permissions,
      ObjectMapper objectMapper,
      EquipmentHistoryQueryService historyQueries,
      EquipmentAssistantQueryService assistantQueries,
      EquipmentOwnerRepository ownerRepository,
      BaseItemRepository baseItems,
      OrgUnitRepository organizations,
      SystemUserRepository users,
      BusinessValueService custom,
      BusinessQueryService customQueries) {
    this.repository = repository;
    this.relations = relations;
    this.ownerRepository = ownerRepository;
    this.historyQueries = historyQueries;
    this.assistantQueries = assistantQueries;
    this.baseItems = baseItems;
    this.organizations = organizations;
    this.users = users;
    this.custom = custom;
    this.customQueries = customQueries;
    this.auth = auth;
    this.permissions = permissions;
    this.objectMapper = objectMapper;
  }

  public EquipmentPage list(EquipmentListQuery request) {
    return list(request, false);
  }

  @Transactional(readOnly = true)
  public EquipmentAssistantResult queryAssistant(EquipmentAssistantQuery query) {
    return assistantQueries.query(query);
  }

  private record PreparedQuery(SqlPredicate extensions, String order) {}

  private PreparedQuery prepare(EquipmentListQuery request) {
    var extensions =
        request.conditions().stream().filter(c -> c.field().startsWith("custom:")).toList();
    var predicate =
        extensions.isEmpty()
            ? SqlPredicate.of("1=1")
            : customQueries.predicate(
                "equipment", objectMapper.valueToTree(extensions), "eam_equipment");
    return new PreparedQuery(
        predicate,
        customQueries.orderExpression("equipment", request.sort().field(), "eam_equipment"));
  }

  private EquipmentPage list(EquipmentListQuery request, boolean exporting) {
    return load(request, exporting, prepare(request));
  }

  private EquipmentPage load(
      EquipmentListQuery request, boolean exporting, PreparedQuery prepared) {
    var result =
        repository.list(
            auth.tenantId(),
            request,
            q -> {
              permissions.filterEquipment(q);
              if (exporting) permissions.filterEquipment(q, PermissionAction.EXPORT.code());
            },
            prepared.extensions(),
            prepared.order());
    var extra =
        custom.batch("equipment", result.getRecords().stream().map(Equipment::getId).toList());
    result
        .getRecords()
        .forEach(
            e -> {
              var v = extra.get(e.getId());
              e.setCustomFields(v.customFields());
              e.setCustomFieldLabels(v.customFieldLabels());
              e.setCustomSchemaVersion(v.customSchemaVersion());
            });
    var pageRelations = relations.pageRelations(result.getRecords());
    var ownersByEquipment =
        ownerRepository
            .listByEquipmentIds(
                auth.tenantId(), result.getRecords().stream().map(Equipment::getId).toList())
            .stream()
            .collect(Collectors.groupingBy(EquipmentOwner::getEquipmentId));
    return new EquipmentPage(
        result.getRecords().stream()
            .map(row -> view(row, pageRelations, ownersByEquipment))
            .toList(),
        new EquipmentPage.PageInfo(result.getCurrent(), result.getSize(), result.getTotal()));
  }

  private static final Map<String, String> EXPORT_FIELDS =
      Map.ofEntries(
          Map.entry("code", "设备编号"),
          Map.entry("name", "设备名称"),
          Map.entry("state", "设备状态"),
          Map.entry("useState", "使用状态"),
          Map.entry("assetNo", "资产编号"),
          Map.entry("category", "设备分类"),
          Map.entry("department", "所属部门"),
          Map.entry("functionLocation", "位置"),
          Map.entry("model", "规格型号"),
          Map.entry("serial", "出厂编号"),
          Map.entry("owner", "负责人"),
          Map.entry("brand", "品牌"),
          Map.entry("source", "设备来源"),
          Map.entry("unit", "单位"),
          Map.entry("supplier", "供应商"),
          Map.entry("acquiredAt", "购置日期"),
          Map.entry("amount", "采购金额（元）"),
          Map.entry("warranty", "保修期至"));

  @Transactional(readOnly = true)
  public void export(EquipmentListQuery request, List<String> columns, PrintWriter writer) {
    permissions.require("equipment", PermissionAction.EXPORT);
    var fields = customQueries.fields("equipment");
    var labels = new HashMap<>(EXPORT_FIELDS);
    EXPORT_FIELDS
        .keySet()
        .forEach(k -> labels.put(k, MessageContext.text("output.equipment.field." + k)));
    fields.forEach(
        (id, f) -> {
          if (f.path("exportable").asBoolean()) labels.put("custom:" + id, f.path("name").asText());
        });
    if (columns.isEmpty()
        || columns.size() > labels.size()
        || !labels.keySet().containsAll(columns)
        || new HashSet<>(columns).size() != columns.size())
      throw new LocalizedArgumentException("server.equipment.message0028");
    // 首次写出响应前完成整份查询的校验，避免响应头提交后再报错。
    var prepared = prepare(request);
    var first = load(request.at(1, 500), true, prepared);
    writer.print('\ufeff');
    writer.println(columns.stream().map(k -> csv(labels.get(k))).collect(Collectors.joining(",")));
    for (int page = 1; ; page++) {
      var result = page == 1 ? first : load(request.at(page, 500), true, prepared);
      for (var row : result.data()) {
        Map<String, Object> view = objectMapper.convertValue(row, new TypeReference<>() {});
        writer.println(
            columns.stream()
                .map(
                    k ->
                        csv(
                            k.startsWith("custom:")
                                ? row.customFieldLabels().get(k.substring(7))
                                : Objects.toString(view.get(k), "")))
                .collect(Collectors.joining(",")));
      }
      if (result.data().size() < 500) break;
      if (writer.checkError()) throw new IllegalStateException("导出连接已断开");
    }
  }

  private static String csv(String value) {
    String text = Objects.toString(value, "");
    if (!text.isBlank() && "=+-@".indexOf(text.stripLeading().charAt(0)) >= 0
        || text.startsWith("\t")
        || text.startsWith("\r")) text = "'" + text;
    return "\"" + text.replace("\"", "\"\"") + "\"";
  }

  public EquipmentView get(long id) {
    var e = require(id);
    permissions.checkEquipment(e, PermissionAction.VIEW);
    return view(e);
  }

  public byte[] qrCode(long id) throws Exception {
    var equipment = require(id);
    permissions.checkEquipment(equipment, PermissionAction.VIEW);
    var matrix =
        new MultiFormatWriter()
            .encode(
                equipment.getEquipmentCode(),
                BarcodeFormat.QR_CODE,
                240,
                240,
                Map.of(EncodeHintType.CHARACTER_SET, "UTF-8", EncodeHintType.MARGIN, 2));
    var bytes = new ByteArrayOutputStream();
    MatrixToImageWriter.writeToStream(matrix, "PNG", bytes);
    return bytes.toByteArray();
  }

  public List<EquipmentNavigationNode> navigationTree() {
    permissions.require("equipment", PermissionAction.VIEW);
    var visible = new HashSet<Long>();
    for (var e : repository.visibleOrganizations(auth.tenantId(), permissions::filterEquipment)) {
      if (e.getCompanyOrgId() != null) visible.add(e.getCompanyOrgId());
      if (e.getDepartmentOrgId() != null) visible.add(e.getDepartmentOrgId());
    }
    var all = organizations.organizations(auth.tenantId(), false);
    boolean changed;
    do {
      changed = false;
      for (var o : all)
        if (visible.contains(o.getId()) && o.getParentId() != null)
          changed |= visible.add(o.getParentId());
    } while (changed);
    return all.stream()
        .filter(o -> visible.contains(o.getId()))
        .map(
            o ->
                new EquipmentNavigationNode(
                    String.valueOf(o.getId()),
                    o.getName(),
                    o.getParentId() == null ? "" : String.valueOf(o.getParentId()),
                    o.getOrgType()))
        .toList();
  }

  /** 两个编辑选择器沿用原 HTTP 默认值，并只接受新增、编辑两个动作。 */
  private static PermissionAction equipmentEditAction(String code) {
    if (code == null || code.isEmpty()) return PermissionAction.EDIT;
    return PermissionAction.findByCode(code)
        .filter(action -> action == PermissionAction.CREATE || action == PermissionAction.EDIT)
        .orElseThrow(() -> new LocalizedArgumentException("server.equipment.message0029"));
  }

  public PageResult<EquipmentOptions.Employee> ownerCandidates(String action, ListQuery query) {
    var permission = equipmentEditAction(action);
    permissions.require("equipment", permission);
    var page = users.ownerCandidates(auth.tenantId(), query);
    return new PageResult<>(
        page.getRecords().stream()
            .map(
                u ->
                    new EquipmentOptions.Employee(
                        String.valueOf(u.getId()), u.getDisplayName(), u.getAccount()))
            .toList(),
        query.page(),
        query.size(),
        page.getTotal());
  }

  public EquipmentOptions batchOptions(String action) {
    var permission = equipmentEditAction(action);
    permissions.require("equipment", permission);
    var allOrgs = organizations.organizations(auth.tenantId(), true);
    var selectable =
        allOrgs.stream()
            .filter(
                o ->
                    "部门".equals(o.getOrgType())
                        && permissions.equipmentDepartmentAllowed(o.getId(), permission.code()))
            .map(OrgUnit::getId)
            .collect(Collectors.toSet());
    var visible = new HashSet<Long>(selectable);
    var orgMap = allOrgs.stream().collect(Collectors.toMap(OrgUnit::getId, o -> o));
    for (Long id : selectable) {
      var node = orgMap.get(id);
      var visited = new HashSet<Long>();
      while (node != null && visited.add(node.getId())) {
        visible.add(node.getId());
        node = orgMap.get(node.getParentId());
      }
    }
    var departments =
        allOrgs.stream()
            .filter(o -> visible.contains(o.getId()))
            .map(
                o ->
                    new EquipmentOptions.Department(
                        !selectable.contains(o.getId()),
                        String.valueOf(o.getId()),
                        o.getName(),
                        o.getDisplayType() == null ? o.getOrgType() : o.getDisplayType(),
                        o.getParentId() == null ? "" : String.valueOf(o.getParentId())))
            .toList();
    var employees =
        users.employees(auth.tenantId()).stream()
            .map(
                u ->
                    new EquipmentOptions.Employee(
                        String.valueOf(u.getId()), u.getDisplayName(), u.getAccount()))
            .toList();
    return new EquipmentOptions(departments, employees);
  }

  @Transactional(readOnly = true)
  public EquipmentHistoryView history(long id) {
    var equipment = require(id);
    permissions.checkEquipment(equipment, PermissionAction.VIEW);
    return historyQueries.history(equipment, view(equipment));
  }

  @Transactional(readOnly = true)
  public EquipmentHistoryView historyWithoutRepairs(long id) {
    var equipment = require(id);
    permissions.checkEquipment(equipment, PermissionAction.VIEW);
    return historyQueries.history(equipment, view(equipment), false);
  }

  /** 只有可查看设备的人才能读取其维修分析，工单范围由维修履历用例再次约束。 */
  @Transactional(readOnly = true)
  public EquipmentRepairHistory repairHistory(
      long id, Range range, LocalDate start, LocalDate end, int page, int size) {
    var equipment = require(id);
    permissions.checkEquipment(equipment, PermissionAction.VIEW);
    return historyQueries.repairHistory(equipment, range, start, end, page, size);
  }

  private Equipment require(long id) {
    var e = repository.find(auth.tenantId(), id);
    if (e == null) throw new LocalizedArgumentException("server.common.message0064");
    return e;
  }

  private String locationPath(
      Long id, Long company, boolean required, EquipmentRelationsService.PageRelations context) {
    if (id == null) {
      if (required) throw new LocalizedArgumentException("ui.equipment.text0109");
      return null;
    }
    var parts = new ArrayList<String>();
    var visited = new HashSet<Long>();
    var node = baseItem(id, context);
    if (node == null) {
      if (required) throw new LocalizedArgumentException("server.equipment.message0030");
      return null;
    }
    while (node != null) {
      if (!visited.add(node.getId()))
        throw new LocalizedArgumentException("server.equipment.message0031");
      if (!node.getTenantId().equals(auth.tenantId())
          || !"LOCATION".equals(node.getItemType())
          || !Objects.equals(node.getCompanyOrgId(), company))
        throw new LocalizedArgumentException("server.equipment.message0032");
      if (required && node.getId().equals(id) && !Integer.valueOf(1).equals(node.getStatus()))
        throw new LocalizedArgumentException("server.equipment.message0033");
      parts.addFirst(node.getName());
      node = node.getParentId() == null ? null : baseItem(node.getParentId(), context);
    }
    return String.join(" · ", parts);
  }

  private BaseItem baseItem(Long id, EquipmentRelationsService.PageRelations context) {
    return context == null ? baseItems.findById(id) : context.dictionary().get(id);
  }

  private String currentBaseName(
      Long id, String type, String snapshot, EquipmentRelationsService.PageRelations context) {
    if (id == null) return safe(snapshot);
    var node = baseItem(id, context);
    return node != null
            && Objects.equals(node.getTenantId(), auth.tenantId())
            && type.equals(node.getItemType())
        ? node.getName()
        : safe(snapshot);
  }

  private static String date(LocalDate d) {
    return d == null ? "" : d.toString();
  }

  private JsonNode json(String value) {
    try {
      return value == null ? objectMapper.createArrayNode() : objectMapper.readTree(value);
    } catch (Exception ignored) {
      return objectMapper.createArrayNode();
    }
  }

  private static String safe(String s) {
    return s == null ? "" : s;
  }

  public EquipmentView view(Equipment e) {
    return view(e, null, null);
  }

  private static List<EquipmentOwnerView> ownerViews(List<EquipmentOwner> rows) {
    return rows.stream()
        .map(row -> new EquipmentOwnerView(Long.toString(row.getUserId()), row.getOwnerName()))
        .toList();
  }

  private EquipmentView view(
      Equipment e,
      EquipmentRelationsService.PageRelations context,
      Map<Long, List<EquipmentOwner>> ownersByEquipment) {
    if (e.getCustomFields() == null) {
      var v = custom.read("equipment", e.getId());
      e.setCustomFields(v.customFields());
      e.setCustomFieldLabels(v.customFieldLabels());
      e.setCustomSchemaVersion(v.customSchemaVersion());
    }
    var owners =
        ownerViews(
            ownersByEquipment == null
                ? ownerRepository.list(auth.tenantId(), e.getId())
                : ownersByEquipment.getOrDefault(e.getId(), List.of()));
    return new EquipmentView(
        String.valueOf(e.getId()),
        safe(e.getEquipmentCode()),
        safe(e.getName()),
        currentBaseName(e.getCategoryId(), "CATEGORY", e.getCategory(), context),
        e.getCategoryId() == null ? "" : String.valueOf(e.getCategoryId()),
        e.getUnitId() == null ? "" : String.valueOf(e.getUnitId()),
        e.getUseStatusId() == null ? "" : String.valueOf(e.getUseStatusId()),
        e.getSourceId() == null ? "" : String.valueOf(e.getSourceId()),
        owners,
        owners.stream().map(EquipmentOwnerView::id).toList(),
        e.getOwnerUserId() == null ? "" : String.valueOf(e.getOwnerUserId()),
        safe(e.getDepartmentPath()),
        safe(e.getModel()),
        safe(e.getSerialNo()),
        safe(e.getCompany()),
        e.getCompanyOrgId() == null ? "" : String.valueOf(e.getCompanyOrgId()),
        safe(e.getDepartment()),
        e.getDepartmentOrgId() == null ? "" : e.getDepartmentOrgId().toString(),
        safe(e.getOwnerName()),
        safe(e.getBrand()),
        safe(e.getEquipmentStatus()),
        currentBaseName(e.getUseStatusId(), "USE_STATUS", e.getUseStatus(), context),
        currentBaseName(e.getSourceId(), "SOURCE", e.getSource(), context),
        date(e.getPurchaseDate() != null ? e.getPurchaseDate() : e.getAcquiredAt()),
        e.getAcquiredAmount() == null ? "" : e.getAcquiredAmount().toPlainString(),
        e.getWarrantyUntil() == null ? "" : e.getWarrantyUntil().toString(),
        safe(e.getDescription()),
        e.getRowVersion() == null ? 0 : e.getRowVersion(),
        safe(e.getAssetNo()),
        safe(e.getTagCode()),
        currentBaseName(e.getUnitId(), "UNIT", e.getUnitName(), context),
        safe(e.getSupplier()),
        date(e.getPurchaseDate()),
        date(e.getInServiceDate()),
        date(e.getExpectedRetirementDate()),
        safe(e.getEquipmentLevel()),
        e.getFunctionLocationId() == null ? "" : String.valueOf(e.getFunctionLocationId()),
        safe(
            e.getFunctionLocationId() == null
                ? e.getFunctionLocation()
                : Objects.requireNonNullElse(
                    locationPath(e.getFunctionLocationId(), e.getCompanyOrgId(), false, context),
                    safe(e.getFunctionLocation()))),
        safe(e.getSpecialEquipment()),
        safe(e.getMetrologyEquipment()),
        safe(e.getDepreciationEnabled()),
        safe(e.getTechnicalParams()),
        date(e.getCalibrationDate()),
        date(e.getCalibrationValidUntil()),
        safe(e.getInspectorName()),
        safe(e.getImageName()),
        safe(e.getImageFileId()),
        json(e.getImagesJson()),
        json(e.getDocumentsJson()),
        context == null
            ? relations.children(e.getId())
            : context.children().getOrDefault(e.getId(), List.of()),
        context == null
            ? relations.bom(e.getId())
            : context.bom().getOrDefault(e.getId(), List.of()),
        e.getCustomFields(),
        e.getCustomFieldLabels(),
        e.getCustomSchemaVersion());
  }
}
