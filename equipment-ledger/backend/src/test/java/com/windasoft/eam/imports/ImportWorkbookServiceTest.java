package com.windasoft.eam.imports;

import static org.junit.jupiter.api.Assertions.*;

import com.windasoft.eam.dto.imports.*;
import com.windasoft.eam.service.imports.ImportWorkbookService;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class ImportWorkbookServiceTest {
  @TempDir Path temp;
  final ImportWorkbookService service = new ImportWorkbookService();

  @Test
  void editedWorkbookKeepsTheNewValue() throws Exception {
    var file = temp.resolve("edited.xlsx");
    try (var out = Files.newOutputStream(file)) {
      service.write(out, 1, List.of(new ImportColumn("code", "编号", true, "")), Map.of(),
          List.of(new ImportWorkbook.InputRow(3, Map.of("code", "OLD"), Set.of())), List.of());
    }
    byte[] edited;
    try (var workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook(file.toFile())) {
      var row = workbook.getSheetAt(0).getRow(2);
      row.removeCell(row.getCell(0)); row.createCell(0).setCellValue("NEW");
      var output = new ByteArrayOutputStream(); workbook.write(output); edited = output.toByteArray();
    }
    Files.write(file, edited);
    assertEquals("NEW", service.read(file).rows().getFirst().values().get("code"));
  }

  @Test
  void businessProtocolsRoundTripAndRejectOtherTemplates() throws Exception {
    var file = temp.resolve("standards.xlsx");
    try (var out = Files.newOutputStream(file)) {
      service.write(out, "eam-maintenance-standard-v1", 1,
          List.of(new ImportColumn("code", "标准编号", true, "")), Map.of(),
          List.of(new ImportWorkbook.InputRow(3, Map.of("code", "000012"), Set.of())), List.of());
    }
    assertEquals("000012", service.read(file, "eam-maintenance-standard-v1").rows().getFirst().values().get("code"));
    assertThrows(IllegalArgumentException.class, () -> service.read(file));
    assertThrows(IllegalArgumentException.class, () -> service.read(file, "another-business"));
  }

  @Test
  void roundTripKeepsIdentityRowNumbersAndLeadingZeroes() throws Exception {
    var file = temp.resolve("report.xlsx");
    var cols =
        List.of(
            new ImportColumn("code", "设备编号", false, ""),
            new ImportColumn("name", "设备名称", true, ""));
    try (var out = Files.newOutputStream(file)) {
      service.write(
          out,
          7,
          cols,
          Map.of(),
          List.of(new ImportWorkbook.InputRow(8, Map.of("code", "00012", "name", "空压机"), Set.of())),
          List.of(new ImportIssue(8, "code", "设备编号", "00012", "编号已存在", "更换编号")));
    }
    var data = service.read(file);
    assertEquals(7, data.schemaVersion());
    assertEquals(8, data.rows().getFirst().row());
    assertEquals("00012", data.rows().getFirst().values().get("code"));
    assertEquals(2, data.columns().size());
  }

  @Test
  void emptyTemplateAndCorruptPackageAreExplicit() throws Exception {
    var empty = temp.resolve("empty.xlsx");
    try (var out = Files.newOutputStream(empty)) {
      service.write(
          out,
          0,
          List.of(new ImportColumn("code", "设备编号", false, "")),
          Map.of(),
          List.of(),
          List.of());
    }
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> service.read(empty))
            .getMessage()
            .contains("没有设备数据"));
    var bad = temp.resolve("bad.xlsx");
    Files.writeString(bad, "not an excel workbook");
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> service.read(bad))
            .getMessage()
            .contains("无法读取"));
  }

  @Test
  void formulaCellsAreReportedWithoutEvaluation() throws Exception {
    var file = temp.resolve("formula.xlsx");
    try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook()) {
      var sheet = wb.createSheet("设备数据");
      sheet.createRow(0).createCell(0).setCellValue("eam-equipment-v1|0|code");
      sheet.createRow(1).createCell(0).setCellValue("编号");
      sheet.createRow(2).createCell(0).setCellFormula("1+2");
      try (var out = Files.newOutputStream(file)) {
        wb.write(out);
      }
    }
    var row = service.read(file).rows().getFirst();
    assertTrue(row.formulas().contains("code"));
    assertNotEquals("3", row.values().get("code"));
  }
}
