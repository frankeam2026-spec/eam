package com.windasoft.eam.controller.equipment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.dto.common.DataResponse;
import com.windasoft.eam.dto.equipment.EquipmentHistoryView;
import com.windasoft.eam.dto.equipment.EquipmentNavigationNode;
import com.windasoft.eam.dto.equipment.EquipmentOptions;
import com.windasoft.eam.dto.equipment.EquipmentPage;
import com.windasoft.eam.dto.equipment.EquipmentQueryParameters;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory;
import com.windasoft.eam.dto.equipment.EquipmentRepairHistory.Range;
import com.windasoft.eam.dto.equipment.EquipmentView;
import com.windasoft.eam.service.equipment.EquipmentQueryService;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/equipment")
/**
 * 设备台账读操作接口：提供列表、详情、履历、导航和导出等查询入口，数据可见范围由查询服务及权限服务共同约束。
 */
public class EquipmentQueryController {
  private final EquipmentQueryService service;
  private final ObjectMapper json;

  public EquipmentQueryController(EquipmentQueryService service, ObjectMapper json) {
    this.service = service;
    this.json = json;
  }

  @GetMapping
  public EquipmentPage list(@RequestParam Map<String, String> parameters) {
    return service.list(EquipmentQueryParameters.read(parameters, json));
  }

  @GetMapping("/export")
  public void export(
      @RequestParam Map<String, String> p, jakarta.servlet.http.HttpServletResponse response)
      throws java.io.IOException {
    var query = EquipmentQueryParameters.export(p, json);
    response.setContentType("text/csv;charset=UTF-8");
    response.setHeader("Content-Disposition", "attachment; filename=equipment.csv");
    service.export(
        query,
        Arrays.asList(p.getOrDefault("columns", "code,name").split(",", -1)),
        response.getWriter());
  }

  @GetMapping("/{id}")
  public DataResponse<EquipmentView> get(@PathVariable Long id) {
    return new DataResponse<>(service.get(id));
  }

  @GetMapping(value = "/{id}/qrcode", produces = "image/png")
  public org.springframework.http.ResponseEntity<byte[]> qrCode(@PathVariable Long id)
      throws Exception {
    return org.springframework.http.ResponseEntity.ok()
        .header("Cache-Control", "private, no-store")
        .header("X-Content-Type-Options", "nosniff")
        .body(service.qrCode(id));
  }

  @GetMapping("/navigation-tree")
  public DataResponse<java.util.List<EquipmentNavigationNode>> navigationTree() {
    return new DataResponse<>(service.navigationTree());
  }

  @GetMapping("/owner-candidates")
  public com.windasoft.eam.dto.common.PageResult<EquipmentOptions.Employee> ownerCandidates(
      @RequestParam(required = false) String action,
      @RequestParam Map<String, String> parameters) {
    return service.ownerCandidates(action, com.windasoft.eam.dto.common.ListQuery.from(parameters));
  }

  @GetMapping("/batch-options")
  public EquipmentOptions batchOptions(@RequestParam(required = false) String action) {
    return service.batchOptions(action);
  }

  @GetMapping("/{id}/history")
  public EquipmentHistoryView history(@PathVariable Long id,
      @RequestParam(defaultValue = "true") boolean includeRepairs) {
    return includeRepairs ? service.history(id) : service.historyWithoutRepairs(id);
  }

  @GetMapping("/{id}/repair-history")
  public EquipmentRepairHistory repairHistory(@PathVariable long id,
      @RequestParam(defaultValue = "RECENT") Range range,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate end,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "20") int size) {
    return service.repairHistory(id, range, start, end, page, size);
  }
}
