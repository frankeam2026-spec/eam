package com.windasoft.eam.entity.imports;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.LocalDateTime;
import lombok.Data;

/** 批次摘要不是正式业务数据；对象、租户和操作者共同限定访问边界。 */
@Data
@TableName("eam_import_batch")
public class ImportBatch {
  @TableId private String id;
  private Long tenantId;
  private Long actorId;
  private String objectKey;
  private String fileName;
  private Long fileSize;
  private String fileSha256;
  private String state;
  private Integer schemaVersion;
  private Integer rowVersion;
  private Integer totalRows;
  private Integer errorRows;
  private Integer errorCount;
  private Integer autoNumberRows;
  private Integer successRows;
  private Integer recordCount;
  private String message;
  private String confirmKey;
  private Integer confirmVersion;
  private LocalDateTime createdAt;
  private LocalDateTime updatedAt;
  private LocalDateTime expiresAt;
  private LocalDateTime purgedAt;
}
