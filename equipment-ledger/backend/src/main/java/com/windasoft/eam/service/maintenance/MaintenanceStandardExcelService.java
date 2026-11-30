package com.windasoft.eam.service.maintenance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.windasoft.eam.common.ExactLongDeserializer;
import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.common.MessageContext;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.common.ListQuery;
import com.windasoft.eam.dto.imports.ImportColumn;
import com.windasoft.eam.dto.imports.ImportIssue;
import com.windasoft.eam.dto.imports.ImportWorkbook;
import com.windasoft.eam.dto.maintenance.MaintenanceFileReference;
import com.windasoft.eam.dto.maintenance.MaintenanceSpareRequirement;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardImportResult;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardItemRequest;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardRequest;
import com.windasoft.eam.entity.system.OrgUnit;
import com.windasoft.eam.repository.common.DefinitionNumberRepository;
import com.windasoft.eam.repository.equipment.EquipmentQueryRepository;
import com.windasoft.eam.repository.maintenance.MaintenanceTypeRepository;
import com.windasoft.eam.repository.system.OrgUnitRepository;
import com.windasoft.eam.service.imports.ImportWorkbookService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import jakarta.validation.Validator;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** 保养标准Excel用例：协议复用公共工作簿，授权/原子提交复用标准保存，不维护第二套写入规则。 */
@Service
@RequiredArgsConstructor
public class MaintenanceStandardExcelService {
  private static final String PROTOCOL = "eam-maintenance-standard-v1";
  private static final String MENU = "maintenanceStandard";
  private static final int MAX_ITEMS = 1000;
  private static final int MAX_STANDARDS = 100;
  private final ImportWorkbookService workbooks;
  private final MaintenanceStandardService standards;
  private final MaintenanceTypeRepository types;
  private final OrgUnitRepository organizations;
  private final EquipmentQueryRepository equipment;
  private final DefinitionNumberRepository numbers;
  private final PermissionService permissions;
  private final AuthContext auth;
  private final ObjectMapper json;
  private final Validator validator;

  /** 文件中的兼容关联是固定结构；原分类/人员以及项目附件/备件必须保留，禁止静默丢弃。 */
  public record Links(
      @JsonDeserialize(contentUsing = ExactLongDeserializer.class) List<Long> categoryIds,
      List<String> legacyCategoryNames,
      @JsonDeserialize(contentUsing = ExactLongDeserializer.class) List<Long> owners,
      @JsonDeserialize(contentUsing = ExactLongDeserializer.class) List<Long> reviewers) {}

  private record Header(
      String code,
      String name,
      Long departmentId,
      boolean enabled,
      String remark,
      List<Long> equipmentIds,
      Links links) {
    MaintenanceStandardRequest request(List<MaintenanceStandardItemRequest> items) {
      return new MaintenanceStandardRequest(
          code,
          name,
          departmentId,
          enabled,
          remark,
          null,
          items,
          equipmentIds,
          links.categoryIds(),
          List.of(),
          links.legacyCategoryNames(),
          links.owners(),
          links.reviewers());
    }
  }

  private record Group(int row, Header header, List<MaintenanceStandardItemRequest> items) {}

  private ImportColumn column(String key, boolean required) {
    return new ImportColumn(
        key,
        MessageContext.text("maintenance.excel.column." + key),
        required,
        MessageContext.text("maintenance.excel.help." + key));
  }

  private List<ImportColumn> columns() {
    var required =
        Set.of("code", "name", "department", "itemName", "typeCode", "content", "valueType");
    return List.of(
            "code",
            "name",
            "department",
            "enabled",
            "remark",
            "equipmentCodes",
            "module",
            "itemCode",
            "itemName",
            "typeCode",
            "content",
            "valueType",
            "options",
            "normalOptions",
            "lower",
            "upper",
            "required",
            "photoRequired",
            "itemRemark",
            "references",
            "spares",
            "links")
        .stream()
        .map(key -> column(key, required.contains(key)))
        .toList();
  }

  private ImportWorkbookService.Text presentation() {
    return new ImportWorkbookService.Text(
        MessageContext.text("maintenance.excel.sheet"),
        MessageContext.text("maintenance.excel.instructions")
            + " "
            + MessageContext.text("maintenance.excel.limitHint"),
        MessageContext.text("maintenance.excel.example"),
        Set.of("references", "spares", "links"));
  }

  @Transactional(readOnly = true)
  public void template(OutputStream output) throws IOException {
    permissions.require(MENU, PermissionAction.CREATE);
    var orgs = organizations.organizations(auth.tenantId());
    var index = orgs.stream().collect(Collectors.toMap(OrgUnit::getId, Function.identity()));
    var createScope = permissions.maintenance("standards", PermissionAction.CREATE);
    var departments =
        orgs.stream()
            .filter(org -> createScope.matches(null, org.getId(), auth.userId(), auth.userId()))
            .map(org -> path(org.getId(), index))
            .distinct()
            .sorted()
            .toList();
    var choices = new LinkedHashMap<String, List<String>>();
    choices.put("department", departments);
    choices.put(
        "typeCode",
        types.list(auth.tenantId()).stream()
            .filter(type -> Boolean.TRUE.equals(type.getEnabled()))
            .map(type -> type.getCode())
            .toList());
    choices.put("valueType", List.of("选项", "数值", "文本"));
    for (String key : List.of("enabled", "required", "photoRequired"))
      choices.put(key, List.of("是", "否"));
    workbooks.write(output, PROTOCOL, 1, columns(), choices, List.of(), List.of(), presentation());
  }

  /** 沿用列表的查看与导出范围交集、过滤和稳定排序；上限与导入相同，超过时要求缩小筛选。 */
  @Transactional(readOnly = true)
  public void export(ListQuery query, OutputStream output) throws IOException {
    permissions.require(MENU, PermissionAction.EXPORT);
    permissions.require(MENU, PermissionAction.VIEW);
    var first = standards.query(query.at(1, 100), true);
    if (first.page().total() > MAX_STANDARDS) throw error("limit");
    var orgs =
        organizations.organizations(auth.tenantId()).stream()
            .collect(Collectors.toMap(OrgUnit::getId, Function.identity()));
    var typeIndex =
        types.list(auth.tenantId()).stream()
            .collect(
                Collectors.toMap(type -> String.valueOf(type.getId()), type -> type.getCode()));
    var rows = new ArrayList<ImportWorkbook.InputRow>();
    for (var row : first.data()) {
      var detail = standards.get(Long.parseLong(row.id()));
      var devices = equipment.findFacts(auth.tenantId(), longs(detail.equipmentIds()));
      var byId =
          devices.stream()
              .collect(
                  Collectors.toMap(
                      device -> String.valueOf(device.getId()),
                      device -> device.getEquipmentCode()));
      var codes =
          detail.equipmentIds().stream()
              .map(
                  id -> {
                    if (!byId.containsKey(id)) throw error("reference");
                    return byId.get(id);
                  })
              .toList();
      for (var item : detail.items()) {
        if (rows.size() >= MAX_ITEMS) throw error("limit");
        var cells = new LinkedHashMap<String, String>();
        cells.put("code", detail.code());
        cells.put("name", detail.name());
        cells.put("department", path(Long.parseLong(detail.departmentId()), orgs));
        cells.put("enabled", yes(detail.enabled()));
        cells.put("remark", detail.remark());
        cells.put("equipmentCodes", formatValues(codes));
        cells.put("module", item.module());
        cells.put("itemCode", item.code());
        cells.put("itemName", item.name());
        String typeCode = typeIndex.get(item.typeId());
        if (typeCode == null) throw error("reference");
        cells.put("typeCode", typeCode);
        cells.put("content", item.content());
        cells.put("valueType", item.valueType());
        cells.put("options", formatValues(item.options()));
        cells.put("normalOptions", formatValues(item.normalOptions()));
        cells.put("lower", item.lower());
        cells.put("upper", item.upper());
        cells.put("required", yes(item.required()));
        cells.put("photoRequired", yes(item.photoRequired()));
        cells.put("itemRemark", item.remark());
        cells.put("references", encode(item.references()));
        cells.put("spares", encode(item.spareRequirements()));
        cells.put(
            "links",
            encode(
                new Links(
                    longs(detail.categoryIds()),
                    detail.legacyCategoryNames(),
                    longs(detail.owners()),
                    longs(detail.reviewers()))));
        cells.replaceAll((key, value) -> Objects.toString(value, ""));
        rows.add(new ImportWorkbook.InputRow(rows.size() + 3, cells, Set.of()));
      }
    }
    workbooks.write(output, PROTOCOL, 1, columns(), Map.of(), rows, List.of(), presentation());
  }

  /** 新增模式不覆盖已有编号；导入沿用新增权限及数据范围，逐标准复核保存规则，任一错误回滚整个事务（包括此前已保存标准）。 */
  @Transactional(rollbackFor = Exception.class)
  public MaintenanceStandardImportResult upload(MultipartFile file) throws IOException {
    permissions.require(MENU, PermissionAction.CREATE);
    if (file.isEmpty()
        || file.getSize() > 10L * 1024 * 1024
        || !Objects.toString(file.getOriginalFilename(), "")
            .toLowerCase(java.util.Locale.ROOT)
            .endsWith(".xlsx")) {
      throw error("file");
    }
    ImportWorkbook workbook;
    var temporary = Files.createTempFile("maintenance-standard-", ".xlsx");
    try {
      file.transferTo(temporary);
      try {
        workbook = workbooks.read(temporary, PROTOCOL);
      } catch (IllegalArgumentException exception) {
        throw error("template");
      }
    } finally {
      Files.deleteIfExists(temporary);
    }
    return commitWorkbook(workbook);
  }

  private record Prepared(List<Group> groups, List<ImportIssue> issues) {}

  private Prepared prepare(ImportWorkbook workbook) {
    if (workbook.schemaVersion() != 1) throw error("template");
    var expected = columns().stream().map(ImportColumn::key).collect(Collectors.toSet());
    if (!expected.equals(
        workbook.columns().stream().map(ImportColumn::key).collect(Collectors.toSet())))
      throw error("template");
    if (workbook.rows().size() > MAX_ITEMS) throw error("limit");
    var orgs = organizations.organizations(auth.tenantId());
    var orgIndex = orgs.stream().collect(Collectors.toMap(OrgUnit::getId, Function.identity()));
    var typeIndex =
        types.list(auth.tenantId()).stream().collect(Collectors.groupingBy(type -> type.getCode()));
    var deviceIds = new java.util.HashMap<String, Long>();
    var groups = new LinkedHashMap<String, Group>();
    var parseIssues = new ArrayList<ImportIssue>();
    for (var row : workbook.rows()) {
      try {
        if (!row.formulas().isEmpty()) throw error("formula");
        var cells = row.values();
        String department = text(cells, "department");
        var matches =
            orgs.stream()
                .filter(
                    org ->
                        departmentPathKey(department)
                                .equals(departmentPathKey(path(org.getId(), orgIndex)))
                            || department.equals(org.getName()))
                .toList();
        if (matches.size() != 1) throw error("department");
        var ids = new ArrayList<Long>();
        for (String code : strings(text(cells, "equipmentCodes"))) {
          Long deviceId = deviceIds.get(code);
          if (deviceId == null) {
            var device = equipment.findByCode(auth.tenantId(), code);
            if (device == null) throw error("reference");
            deviceId = device.getId();
            deviceIds.put(code, deviceId);
          }
          ids.add(deviceId);
        }
        var links =
            text(cells, "links").isEmpty()
                ? new Links(List.of(), List.of(), List.of(), List.of())
                : decode(text(cells, "links"), new TypeReference<Links>() {});
        if (links == null
            || links.categoryIds() == null
            || links.legacyCategoryNames() == null
            || links.owners() == null
            || links.reviewers() == null) throw error("value");
        for (var values : List.of(links.categoryIds(), links.owners(), links.reviewers())) {
          if (values.stream().anyMatch(id -> id == null || id <= 0)) throw error("value");
        }
        if (links.legacyCategoryNames().stream().anyMatch(Objects::isNull)) throw error("value");
        var header =
            new Header(
                required(cells, "code"),
                required(cells, "name"),
                matches.getFirst().getId(),
                bool(cells, "enabled", true),
                text(cells, "remark"),
                ids,
                links);
        var group = groups.get(header.code());
        if (group == null) {
          if (groups.size() >= MAX_STANDARDS) throw error("limit");
          group = new Group(row.row(), header, new ArrayList<>());
          groups.put(header.code(), group);
        } else if (!group.header().equals(header)) throw error("inconsistent");
        var type = typeIndex.get(required(cells, "typeCode"));
        if (type == null || type.size() != 1 || !Boolean.TRUE.equals(type.getFirst().getEnabled()))
          throw error("type");
        var item =
            new MaintenanceStandardItemRequest(
                "",
                text(cells, "itemCode"),
                text(cells, "module"),
                required(cells, "itemName"),
                required(cells, "content"),
                type.getFirst().getId(),
                required(cells, "valueType"),
                text(cells, "lower"),
                text(cells, "upper"),
                bool(cells, "required", false),
                bool(cells, "photoRequired", false),
                text(cells, "itemRemark"),
                strings(text(cells, "options")),
                strings(text(cells, "normalOptions")),
                array(
                    text(cells, "references"),
                    new TypeReference<List<MaintenanceFileReference>>() {}),
                array(
                    text(cells, "spares"),
                    new TypeReference<List<MaintenanceSpareRequirement>>() {}));
        // 在每行入组时执行级联校验，保留真正出错项目的Excel行号。
        validate(header.request(List.of(item)));
        group.items().add(item);
      } catch (IllegalArgumentException exception) {
        parseIssues.add(issue(row.row(), exception.getMessage()));
      }
    }
    return new Prepared(new ArrayList<>(groups.values()), parseIssues);
  }

  /** 上传预检不写正式业务表；按标准分组报告错误，并在确认时再次执行同一检查。 */
  @Transactional
  public Check checkWorkbook(ImportWorkbook workbook) {
    permissions.require(MENU, PermissionAction.CREATE);
    var issues = new ArrayList<ImportIssue>();
    var prepared = prepare(workbook);
    issues.addAll(prepared.issues());
    var invalidCodes =
        workbook.rows().stream()
            .filter(row -> issues.stream().anyMatch(issue -> issue.row() == row.row()))
            .map(row -> text(row.values(), "code"))
            .collect(Collectors.toSet());
    for (var row : workbook.rows())
      if (invalidCodes.contains(text(row.values(), "code"))
          && issues.stream().noneMatch(issue -> issue.row() == row.row()))
        issues.add(issue(row.row(), MessageContext.text("maintenance.excel.error.inconsistent")));
    var groups = prepared.groups();
    for (var group : groups) {
      if (invalidCodes.contains(group.header().code())) continue;
      try {
        if (numbers.exists(auth.tenantId(), "MS", group.header().code())) throw error("duplicate");
        standards.validateCreate(group.header().request(group.items()));
      } catch (IllegalArgumentException | ResponseStatusException exception) {
        for (var row : workbook.rows())
          if (text(row.values(), "code").equals(group.header().code()))
            issues.add(issue(row.row(), exception.getMessage()));
      }
    }
    return new Check(
        (int)
            workbook.rows().stream()
                .map(row -> text(row.values(), "code"))
                .filter(code -> !code.isBlank())
                .distinct()
                .count(),
        issues);
  }

  public record Check(int records, List<ImportIssue> issues) {}

  private ImportIssue issue(int row, String reason) {
    return new ImportIssue(
        row,
        "code",
        MessageContext.text("maintenance.excel.column.code"),
        "",
        reason,
        MessageContext.text("maintenance.excel.error.value"));
  }

  public ImportWorkbook read(Path path) {
    try {
      return workbooks.read(path, PROTOCOL);
    } catch (IllegalArgumentException exception) {
      throw error("template");
    }
  }

  public void report(ImportWorkbook book, List<ImportIssue> issues, OutputStream output)
      throws IOException {
    workbooks.write(output, PROTOCOL, 1, columns(), Map.of(), book.rows(), issues, presentation());
  }

  @Transactional
  public MaintenanceStandardImportResult commitWorkbook(ImportWorkbook workbook) {
    permissions.require(MENU, PermissionAction.CREATE);
    var prepared = prepare(workbook);
    if (!prepared.issues().isEmpty()) {
      var issue = prepared.issues().getFirst();
      throw rowError(issue.row(), issue.reason());
    }
    var groups = prepared.groups();
    var scope = permissions.maintenance("standards", PermissionAction.CREATE);
    for (var group : groups) {
      try {
        var header = group.header();
        if (!scope.matches(null, header.departmentId(), auth.userId(), auth.userId())) {
          throw error("scope");
        }
        for (Long id : header.equipmentIds()) {
          var device = equipment.findFacts(auth.tenantId(), id);
          if (device == null
              || !scope.matches(
                  device.getCompanyOrgId(),
                  device.getDepartmentOrgId(),
                  device.getOwnerUserId(),
                  auth.userId())) throw error("scope");
        }
        if (numbers.exists(auth.tenantId(), "MS", header.code())) throw error("duplicate");
        standards.save(null, header.request(group.items()));
      } catch (DataIntegrityViolationException exception) {
        // 数据库唯一键负责并发下的最终约束；不向客户端暴露SQL或其他租户数据。
        throw groupError(group.row(), MessageContext.text("maintenance.excel.error.conflict"));
      } catch (ResponseStatusException exception) {
        throw rowError(
            group.row(),
            Objects.toString(
                exception.getReason(), MessageContext.text("maintenance.excel.error.value")));
      } catch (IllegalArgumentException exception) {
        throw groupError(group.row(), exception.getMessage());
      }
    }
    return new MaintenanceStandardImportResult(groups.size(), workbook.rows().size());
  }

  private void validate(MaintenanceStandardRequest request) {
    var failures = validator.validate(request);
    if (!failures.isEmpty()) throw error("value");
  }

  private <T> String encode(T value) {
    try {
      return json.writeValueAsString(value);
    } catch (IOException exception) {
      throw error("value");
    }
  }

  private <T> T decode(String text, TypeReference<T> type) {
    try {
      return json.readValue(text, type);
    } catch (IOException exception) {
      throw error("value");
    }
  }

  private <T> List<T> array(String text, TypeReference<List<T>> type) {
    var result = text.isEmpty() ? List.<T>of() : decode(text, type);
    if (result == null || result.stream().anyMatch(Objects::isNull)) throw error("value");
    return result;
  }

  /** 客户用分号或单元格换行填写多值；旧JSON数组仍能读。双引号只用于保护值本身的分号、换行和引号。 */
  private List<String> strings(String text) {
    if (text.isBlank()) return List.of();
    if (text.startsWith("[")) return array(text, new TypeReference<List<String>>() {});
    var values = new ArrayList<String>();
    int i = 0;
    while (i < text.length()) {
      while (i < text.length()
          && (separator(text.charAt(i)) || Character.isWhitespace(text.charAt(i)))) i++;
      if (i == text.length()) break;
      var value = new StringBuilder();
      boolean quoted = text.charAt(i) == '"';
      if (quoted) {
        i++;
        boolean closed = false;
        while (i < text.length()) {
          char current = text.charAt(i++);
          if (current != '"') value.append(current);
          else if (i < text.length() && text.charAt(i) == '"') {
            value.append('"');
            i++;
          } else {
            closed = true;
            break;
          }
        }
        if (!closed) throw error("listFormat");
        while (i < text.length()
            && !separator(text.charAt(i))
            && Character.isWhitespace(text.charAt(i))) i++;
        if (i < text.length() && !separator(text.charAt(i))) throw error("listFormat");
      } else {
        while (i < text.length() && !separator(text.charAt(i))) value.append(text.charAt(i++));
      }
      String item = quoted ? value.toString() : value.toString().strip();
      if (quoted || !item.isEmpty()) values.add(item);
    }
    return values;
  }

  private static boolean separator(char value) {
    return value == ';' || value == '；' || value == '\n' || value == '\r';
  }

  /** 导出采用客户可读的分号文本；特殊内容按文本引号规则保护，保证再次导入不会拆散原值。 */
  private static String formatValues(List<String> values) {
    return values.stream()
        .map(
            value ->
                value.chars().anyMatch(c -> separator((char) c) || c == '"')
                        || !value.equals(value.strip())
                        || value.startsWith("[")
                    ? "\"" + value.replace("\"", "\"\"") + "\""
                    : value)
        .collect(Collectors.joining("；"));
  }

  private static List<Long> longs(List<String> values) {
    return values.stream().map(Long::valueOf).toList();
  }

  private static String yes(boolean value) {
    return value ? "是" : "否";
  }

  private static String text(Map<String, String> row, String key) {
    return row.getOrDefault(key, "").trim();
  }

  private static String required(Map<String, String> row, String key) {
    String value = text(row, key);
    if (value.isEmpty()) throw error("required");
    return value;
  }

  private static boolean bool(Map<String, String> row, String key, boolean fallback) {
    String value = text(row, key);
    if (value.isEmpty()) return fallback;
    if (value.equals("是")) return true;
    if (value.equals("否")) return false;
    throw error("boolean");
  }

  /** 仅忽略路径分隔符两侧空白，兼容旧模板；部门名称内部空格仍有意义，重名仍按原规则拒绝。 */
  private static String departmentPathKey(String value) {
    return java.util.Arrays.stream(value.split("/", -1))
        .map(String::strip)
        .collect(Collectors.joining("/"));
  }

  private static String path(Long id, Map<Long, OrgUnit> index) {
    var names = new ArrayList<String>();
    var seen = new HashSet<Long>();
    while (id != null && id != 0 && seen.add(id)) {
      var org = index.get(id);
      if (org == null) throw error("department");
      names.addFirst(org.getName());
      id = org.getParentId();
    }
    return String.join("/", names);
  }

  private static LocalizedArgumentException error(String key) {
    return new LocalizedArgumentException("maintenance.excel.error." + key);
  }

  private static LocalizedArgumentException groupError(int row, String reason) {
    return new LocalizedArgumentException("maintenance.excel.error.group", row, reason);
  }

  private static LocalizedArgumentException rowError(int row, String reason) {
    return new LocalizedArgumentException("maintenance.excel.error.row", row, reason);
  }
}
