package com.windasoft.eam.controller.maintenance;

import com.windasoft.eam.dto.common.DataResponse;
import com.windasoft.eam.dto.common.ListQuery;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardImportResult;
import com.windasoft.eam.service.maintenance.MaintenanceStandardExcelService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** Excel下载与上传协议；列表CSV旧入口保持兼容。 */
@RestController
@RequestMapping("/api/v1/maintenance/standards")
public class MaintenanceStandardExcelController {
  private final MaintenanceStandardExcelService service;

  public MaintenanceStandardExcelController(MaintenanceStandardExcelService service) {
    this.service = service;
  }

  @GetMapping("/import-template")
  public ResponseEntity<byte[]> template() throws IOException {
    var output = new ByteArrayOutputStream();
    service.template(output);
    return download("maintenance-standard-template.xlsx", output);
  }

  @GetMapping("/export.xlsx")
  public ResponseEntity<byte[]> export(@RequestParam Map<String, String> parameters)
      throws IOException {
    var output = new ByteArrayOutputStream();
    service.export(ListQuery.from(parameters), output);
    return download("maintenance-standards.xlsx", output);
  }

  @PostMapping(value = "/imports", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public DataResponse<MaintenanceStandardImportResult> upload(
      @RequestPart("file") MultipartFile file) throws IOException {
    return new DataResponse<>(service.upload(file));
  }

  private ResponseEntity<byte[]> download(String name, ByteArrayOutputStream output) {
    return ResponseEntity.ok()
        .contentType(
            MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + name)
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(output.toByteArray());
  }
}
