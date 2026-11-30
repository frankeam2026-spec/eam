package com.windasoft.eam.controller.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.common.ApiExceptionHandler;
import com.windasoft.eam.dto.maintenance.MaintenanceStandardImportResult;
import com.windasoft.eam.service.maintenance.MaintenanceStandardExcelService;
import com.windasoft.eam.support.ContractTypes;
import java.io.OutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class MaintenanceStandardExcelContractTest {
  @Test
  void downloadsAreFilesAndImportHasExplicitCounts() throws Exception {
    var service = mock(MaintenanceStandardExcelService.class);
    doAnswer(
            call -> {
              ((OutputStream) call.getArgument(0)).write(new byte[] {80, 75});
              return null;
            })
        .when(service)
        .template(any());
    when(service.upload(any())).thenReturn(new MaintenanceStandardImportResult(2, 5));
    var mvc =
        MockMvcBuilders.standaloneSetup(new MaintenanceStandardExcelController(service))
            .setControllerAdvice(new ApiExceptionHandler())
            .build();
    var response =
        mvc.perform(get("/api/v1/maintenance/standards/import-template"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    assertEquals(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        response.getContentType());
    assertTrue(response.getHeader("Content-Disposition").contains(".xlsx"));
    assertEquals("no-store", response.getHeader("Cache-Control"));
    var imported =
        mvc.perform(
                multipart("/api/v1/maintenance/standards/imports")
                    .file(
                        new MockMultipartFile(
                            "file",
                            "standards.xlsx",
                            "application/octet-stream",
                            new byte[] {80, 75})))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse();
    var data = new ObjectMapper().readTree(imported.getContentAsByteArray()).path("data");
    assertEquals(2, data.size());
    assertTrue(data.path("standardCount").isIntegralNumber());
    assertEquals(2, data.path("standardCount").asInt());
    assertEquals(5, data.path("itemCount").asInt());
    ContractTypes.assertExplicit(MaintenanceStandardImportResult.class);
  }
}
