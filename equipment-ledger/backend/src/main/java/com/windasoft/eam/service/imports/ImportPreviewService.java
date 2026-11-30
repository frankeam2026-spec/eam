package com.windasoft.eam.service.imports;

import com.windasoft.eam.dto.common.ListQuery;
import com.windasoft.eam.dto.common.PageResult;
import com.windasoft.eam.dto.imports.ImportIssue;
import com.windasoft.eam.dto.imports.ImportPreview;
import com.windasoft.eam.repository.imports.ImportBatchRepository;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 调用方先验证批次所有权，公共预览只读取当页原始单元格及错误，不依赖设备暂存表。 */
@Service
@RequiredArgsConstructor
public class ImportPreviewService {
  private final ImportBatchRepository batches;

  public ImportPreview preview(String id, ListQuery query, boolean errorsOnly, long total) {
    var numbers = batches.rowNumbers(id, errorsOnly, query.page(), query.size());
    var values = new HashMap<Integer, Map<String, String>>();
    for (var cell : batches.cells(id, numbers))
      values
          .computeIfAbsent(cell.rowNo(), row -> new LinkedHashMap<>())
          .put(cell.fieldKey(), cell.rawValue());
    var issues =
        batches.issues(id, numbers).stream().collect(Collectors.groupingBy(ImportIssue::row));
    return new ImportPreview(
        numbers.stream()
            .map(
                row ->
                    new ImportPreview.Row(
                        row,
                        values.getOrDefault(row, Map.of()),
                        issues.getOrDefault(row, List.of())))
            .toList(),
        batches.columns(id),
        new PageResult.Page(query.page(), query.size(), total));
  }
}
