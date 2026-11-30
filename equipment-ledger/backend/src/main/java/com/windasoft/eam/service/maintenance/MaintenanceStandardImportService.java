package com.windasoft.eam.service.maintenance;

import com.windasoft.eam.common.LocalizedArgumentException;
import com.windasoft.eam.common.LocalizedStatusException;
import com.windasoft.eam.domain.system.PermissionAction;
import com.windasoft.eam.dto.common.ListQuery;
import com.windasoft.eam.dto.imports.ImportBatchView;
import com.windasoft.eam.dto.imports.ImportColumn;
import com.windasoft.eam.dto.imports.ImportPreview;
import com.windasoft.eam.dto.imports.ImportWorkbook;
import com.windasoft.eam.entity.imports.ImportBatch;
import com.windasoft.eam.repository.imports.ImportBatchRepository;
import com.windasoft.eam.service.imports.ImportPreviewService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/** 标准导入适配：批次、原始输入和预览复用公共仓储；正式标准始终由标准Service原子保存。 */
@Service
@RequiredArgsConstructor
public class MaintenanceStandardImportService {
  private static final String OBJECT = "maintenance-standard";
  private final ImportBatchRepository batches;
  private final ImportPreviewService previews;
  private final MaintenanceStandardExcelService excel;
  private final PermissionService permissions;
  private final AuthContext auth;
  private final PlatformTransactionManager transactions;

  private ImportBatch owned(String id, boolean lock) {
    permissions.require("maintenanceStandard", PermissionAction.CREATE);
    UUID.fromString(id);
    return batches.owned(id, OBJECT, auth.tenantId(), auth.userId(), lock);
  }

  private void available(ImportBatch batch) {
    if (batch.getPurgedAt() != null || !batch.getExpiresAt().isAfter(LocalDateTime.now()))
      throw new LocalizedArgumentException("server.imports.message0007");
  }

  @Transactional(readOnly = true)
  public ImportBatchView state(String id) {
    var batch = owned(id, false);
    if (!batch.getExpiresAt().isAfter(LocalDateTime.now())
        && !"SUCCEEDED".equals(batch.getState())) {
      batch.setState("EXPIRED");
      batch.setPurgedAt(LocalDateTime.now());
    }
    return ImportBatchView.of(batch);
  }

  public void template(OutputStream output) throws IOException {
    excel.template(output);
  }

  /** 文件先转换为原始输入；校验只读业务事实，未确认时不会调用正式保存或分配业务编号。 */
  @Transactional(rollbackFor = Exception.class)
  public ImportBatchView upload(MultipartFile file) throws IOException {
    permissions.require("maintenanceStandard", PermissionAction.CREATE);
    String name = Objects.toString(file.getOriginalFilename(), "");
    if (file.isEmpty()
        || file.getSize() > 10L * 1024 * 1024
        || name.length() > 255
        || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx"))
      throw new LocalizedArgumentException("maintenance.excel.error.file");
    var path = Files.createTempFile("standard-import-", ".xlsx");
    ImportWorkbook book;
    byte[] bytes = file.getBytes();
    try {
      Files.write(path, bytes);
      book = excel.read(path);
    } finally {
      Files.deleteIfExists(path);
    }
    var batch = new ImportBatch();
    batch.setId(UUID.randomUUID().toString());
    batch.setTenantId(auth.tenantId());
    batch.setActorId(auth.userId());
    batch.setObjectKey(OBJECT);
    batch.setFileName(name);
    batch.setFileSize((long) bytes.length);
    try {
      batch.setFileSha256(
          HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    } catch (java.security.NoSuchAlgorithmException exception) {
      throw new IllegalStateException(exception);
    }
    batch.setCreatedAt(LocalDateTime.now());
    batch.setUpdatedAt(batch.getCreatedAt());
    batch.setExpiresAt(batch.getCreatedAt().plusDays(7));
    batch.setRowVersion(0);
    batch.setSchemaVersion(book.schemaVersion());
    batch.setTotalRows(book.rows().size());
    batch.setAutoNumberRows(0);
    batch.setSuccessRows(0);
    var checked = excel.checkWorkbook(book);
    applyCheck(batch, checked);
    batches.insert(batch);
    batches.columns(batch.getId(), book.columns());
    batches.saveCells(batch.getId(), book.rows());
    batches.saveIssues(batch.getId(), checked.issues());
    return ImportBatchView.of(batch);
  }

  private void applyCheck(ImportBatch batch, MaintenanceStandardExcelService.Check checked) {
    batch.setRecordCount(checked.records());
    batch.setErrorCount(checked.issues().size());
    batch.setErrorRows(
        (int) checked.issues().stream().map(issue -> issue.row()).distinct().count());
    batch.setState(checked.issues().isEmpty() ? "READY" : "INVALID");
    batch.setMessage("");
  }

  private ImportWorkbook book(ImportBatch batch) {
    return new ImportWorkbook(
        batch.getSchemaVersion(),
        batches.columns(batch.getId()).stream()
            .map(column -> new ImportColumn(column.key(), column.label(), false, ""))
            .toList(),
        batches.inputs(batch.getId()));
  }

  /** 行锁串行化同批次确认；成功结果与正式业务在一个事务内提交，相同键/原版本重试返回原结果。 */
  public ImportBatchView confirm(String id, int version, String key) {
    UUID.fromString(key);
    try {
      return new TransactionTemplate(transactions)
          .execute(
              status -> {
                var batch = owned(id, true);
                available(batch);
                if ("SUCCEEDED".equals(batch.getState())) {
                  if (!key.equals(batch.getConfirmKey())
                      || !Objects.equals(version, batch.getConfirmVersion())) throw conflict();
                  return ImportBatchView.of(batch);
                }
                if (!"READY".equals(batch.getState()) || batch.getRowVersion() != version)
                  throw conflict();
                var workbook = book(batch);
                var checked = excel.checkWorkbook(workbook);
                applyCheck(batch, checked);
                batches.clearIssues(id);
                batches.saveIssues(id, checked.issues());
                batch.setRowVersion(batch.getRowVersion() + 1);
                if (checked.issues().isEmpty()) {
                  var result = excel.commitWorkbook(workbook);
                  batch.setState("SUCCEEDED");
                  batch.setSuccessRows(result.standardCount());
                  batch.setConfirmKey(key);
                  batch.setConfirmVersion(version);
                }
                batch.setUpdatedAt(LocalDateTime.now());
                batches.update(batch);
                return ImportBatchView.of(batch);
              });
    } catch (org.springframework.dao.DataIntegrityViolationException exception) {
      // 唯一编号在并发写入下仍由数据库兜底；整个正式保存事务已经回滚，不返回部分成功。
      throw new LocalizedStatusException(HttpStatus.CONFLICT, "maintenance.excel.error.conflict");
    }
  }

  private LocalizedStatusException conflict() {
    return new LocalizedStatusException(HttpStatus.CONFLICT, "server.imports.message0008");
  }

  @Transactional(readOnly = true)
  public ImportPreview preview(String id, ListQuery query, boolean errorsOnly) {
    var batch = owned(id, false);
    available(batch);
    return previews.preview(
        id, query, errorsOnly, errorsOnly ? batch.getErrorRows() : batch.getTotalRows());
  }

  @Transactional(readOnly = true)
  public void report(String id, OutputStream output) throws IOException {
    var batch = owned(id, false);
    available(batch);
    excel.report(book(batch), batches.allIssues(id), output);
  }

  /** 标准批次是同步原子提交，不会留下已提交的处理中状态；过期清理按对象隔离并逐批加锁。 */
  @Scheduled(
      fixedDelayString = "${eam.import.cleanup-delay-ms:3600000}",
      initialDelayString = "${eam.import.cleanup-initial-ms:60000}")
  public void cleanup() {
    for (var expired : batches.expiredBatches(OBJECT))
      new TransactionTemplate(transactions)
          .executeWithoutResult(
              status -> {
                var batch =
                    batches.owned(
                        expired.getId(), OBJECT, expired.getTenantId(), expired.getActorId(), true);
                if (batch.getPurgedAt() != null
                    || batch.getExpiresAt().isAfter(LocalDateTime.now())) return;
                batches.purgeInputs(batch.getId());
                batch.setPurgedAt(LocalDateTime.now());
                if (!"SUCCEEDED".equals(batch.getState())) batch.setState("EXPIRED");
                batch.setRowVersion(batch.getRowVersion() + 1);
                batch.setUpdatedAt(LocalDateTime.now());
                batches.update(batch);
              });
  }
}
