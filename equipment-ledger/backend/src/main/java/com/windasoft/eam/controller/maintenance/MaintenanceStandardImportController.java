package com.windasoft.eam.controller.maintenance;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.windasoft.eam.common.RowVersionDeserializer;
import com.windasoft.eam.dto.common.ListQuery;
import com.windasoft.eam.dto.imports.ImportBatchView;
import com.windasoft.eam.dto.imports.ImportPreview;
import com.windasoft.eam.service.maintenance.MaintenanceStandardImportService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/maintenance/standards/import-batches")
public class MaintenanceStandardImportController {
  private final MaintenanceStandardImportService service;

  public MaintenanceStandardImportController(MaintenanceStandardImportService service) {
    this.service = service;
  }

  @GetMapping("/template")
  public ResponseEntity<byte[]> template() throws IOException {
    var output = new ByteArrayOutputStream();
    service.template(output);
    return file(output, "maintenance-standard-template.xlsx");
  }

  @PostMapping(consumes = "multipart/form-data")
  public ImportBatchView upload(@RequestPart("file") MultipartFile file) throws IOException {
    return service.upload(file);
  }

  @GetMapping("/{id}")
  public ImportBatchView state(@PathVariable String id) {
    return service.state(id);
  }

  @GetMapping("/{id}/preview")
  public ImportPreview preview(
      @PathVariable String id,
      @RequestParam Map<String, String> parameters,
      @RequestParam(defaultValue = "false") boolean errorsOnly) {
    return service.preview(id, ListQuery.from(parameters), errorsOnly);
  }

  public record Confirm(
      @NotNull @Min(0) @JsonDeserialize(using = RowVersionDeserializer.class) Integer rowVersion,
      @NotBlank String idempotencyKey) {}

  @PostMapping("/{id}/confirm")
  public ImportBatchView confirm(@PathVariable String id, @Valid @RequestBody Confirm request) {
    return service.confirm(id, request.rowVersion(), request.idempotencyKey());
  }

  @GetMapping("/{id}/report")
  public ResponseEntity<byte[]> report(@PathVariable String id) throws IOException {
    var output = new ByteArrayOutputStream();
    service.report(id, output);
    return file(output, "maintenance-standard-validation.xlsx");
  }

  private ResponseEntity<byte[]> file(ByteArrayOutputStream output, String name) {
    return ResponseEntity.ok()
        .header("Content-Type", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        .header("Cache-Control", "no-store")
        .header("Content-Disposition", "attachment; filename=" + name)
        .body(output.toByteArray());
  }
}
