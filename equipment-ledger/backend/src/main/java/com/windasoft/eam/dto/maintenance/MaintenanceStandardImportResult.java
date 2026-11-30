package com.windasoft.eam.dto.maintenance;

/** Excel整批提交成功后的计数；任一标准失败均不会返回部分成功。 */
public record MaintenanceStandardImportResult(int standardCount, int itemCount) {}
