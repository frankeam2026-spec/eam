package com.windasoft.eam.dto.imports;

import com.windasoft.eam.entity.imports.ImportBatch;
import java.util.*;

public record ImportBatchView(
    String id,
    String state,
    int rowVersion,
    int schemaVersion,
    int totalRows,
    int validRows,
    int errorRows,
    int errorCount,
    int autoNumberRows,
    int successRows,
    String message,
    String fileName,
    String createdAt,
    String expiresAt,
    boolean reportAvailable,
    Integer recordCount) {
  public static ImportBatchView of(Map<String, Object> r) {
    int total = n(r, "total_rows"), bad = n(r, "error_rows");
    return new ImportBatchView(
        r.get("id").toString(),
        r.get("state").toString(),
        n(r, "row_version"),
        n(r, "schema_version"),
        total,
        Math.max(0, total - bad),
        bad,
        n(r, "error_count"),
        n(r, "auto_number_rows"),
        n(r, "success_rows"),
        Objects.toString(r.get("message"), ""),
        r.get("file_name").toString(),
        r.get("created_at").toString(),
        r.get("expires_at").toString(),
        total > 0 && r.get("purged_at") == null,
        r.get("record_count") instanceof Number count ? count.intValue() : null);
  }

  public static ImportBatchView of(ImportBatch batch) {
    return new ImportBatchView(
        batch.getId(),
        batch.getState(),
        batch.getRowVersion(),
        batch.getSchemaVersion(),
        batch.getTotalRows(),
        Math.max(0, batch.getTotalRows() - batch.getErrorRows()),
        batch.getErrorRows(),
        batch.getErrorCount(),
        batch.getAutoNumberRows(),
        batch.getSuccessRows(),
        batch.getMessage(),
        batch.getFileName(),
        String.valueOf(batch.getCreatedAt()),
        String.valueOf(batch.getExpiresAt()),
        batch.getTotalRows() > 0 && batch.getPurgedAt() == null,
        batch.getRecordCount());
  }

  private static int n(Map<String, Object> r, String k) {
    return ((Number) r.get(k)).intValue();
  }
}
