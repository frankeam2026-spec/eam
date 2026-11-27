package com.windasoft.eam.service.repair;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.windasoft.eam.entity.business.BusinessSchema;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.repository.business.BusinessConfigEventRepository;
import com.windasoft.eam.repository.business.BusinessDictionaryRepository;
import com.windasoft.eam.repository.business.BusinessFieldRepository;
import com.windasoft.eam.repository.business.BusinessOptionRepository;
import com.windasoft.eam.repository.business.BusinessQueryRepository;
import com.windasoft.eam.repository.business.BusinessSchemaRepository;
import com.windasoft.eam.repository.business.BusinessSchemaVersionRepository;
import com.windasoft.eam.repository.repair.RepairAssistantRepository;
import com.windasoft.eam.repository.repair.RepairOrderMapper;
import com.windasoft.eam.repository.repair.RepairQueryRepository;
import com.windasoft.eam.repository.system.OrgUnitRepository;
import com.windasoft.eam.service.business.BusinessConfigService;
import com.windasoft.eam.service.business.BusinessQueryService;
import com.windasoft.eam.service.business.BusinessReferenceService;
import com.windasoft.eam.service.business.BusinessValueService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import com.windasoft.eam.support.RelationStubs;
import java.util.Map;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class RepairQueryServiceTest {
  private RepairQueryService service;
  private RepairOrderMapper mapper;
  private PermissionService permissions;

  @BeforeEach
  void setUp() {
    TableInfoHelper.initTableInfo(
        new MapperBuilderAssistant(new MybatisConfiguration(), "query-test"), RepairOrder.class);
    mapper = mock(RepairOrderMapper.class);
    AuthContext auth = mock(AuthContext.class);
    when(auth.tenantId()).thenReturn(10001L);
    when(auth.userId()).thenReturn(10L);
    when(mapper.selectPage(any(Page.class), any())).thenAnswer(call -> call.getArgument(0));
    when(mapper.selectListPage(any(Page.class), any(), anyLong(), anyString(), anyString()))
        .thenAnswer(call -> call.getArgument(0));
    when(mapper.selectCount(any())).thenReturn(0L);
    permissions = mock(PermissionService.class);
    service =
        new RepairQueryService(
            new RepairQueryRepository(mapper, new ObjectMapper(), RelationStubs.repair()),
            auth,
            permissions,
            new ObjectMapper(),
            mock(RepairAssistantRepository.class));
    var schemas = mock(BusinessSchemaRepository.class);
    var schema = new BusinessSchema();
    schema.setPublished("{\"fields\":[]}");
    schema.setPublishedVersion(0);
    when(schemas.find(anyLong(), anyString(), anyBoolean())).thenReturn(schema);
    var config =
        new BusinessConfigService(
            mock(BusinessDictionaryRepository.class),
            mock(BusinessOptionRepository.class),
            schemas,
            mock(BusinessSchemaVersionRepository.class),
            mock(BusinessFieldRepository.class),
            mock(BusinessConfigEventRepository.class),
            new ObjectMapper(),
            auth,
            permissions);
    var query =
        new BusinessQueryService(
            config,
            mock(BusinessReferenceService.class),
            auth,
            new ObjectMapper(),
            new BusinessQueryRepository(mock(JdbcTemplate.class)),
            mock(OrgUnitRepository.class));
    var custom = mock(BusinessValueService.class);
    when(custom.batch(anyString(), anyCollection())).thenReturn(Map.of());
    when(custom.repairCategories(anyCollection())).thenReturn(Map.of());
    org.springframework.test.util.ReflectionTestUtils.setField(service, "customQueries", query);
    org.springframework.test.util.ReflectionTestUtils.setField(service, "custom", custom);
  }

  @Test
  void listHasBoundedPageAndAllQueueCounts() {
    var result = service.list(Map.of("page", "2", "size", "20"));
    assertEquals(2, result.page().getCurrent());
    assertEquals(20, result.page().getSize());
    assertEquals(7, result.counts().size());
    verify(mapper).selectListPage(any(), any(), eq(10L), anyString(), anyString());
    verify(mapper, never()).selectPage(any(Page.class), any());
  }

  @Test
  void emptyPageDoesNotQueryCustomFields() {
    var custom =
        (BusinessValueService)
            org.springframework.test.util.ReflectionTestUtils.getField(service, "custom");
    service.list(Map.of());
    verify(custom, never()).batch(anyString(), anyCollection());
    verify(custom, never()).repairCategories(anyCollection());
  }

  @Test
  void oversizedPageIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> service.list(Map.of("size", "10000")));
  }

  @Test
  void unknownFilterIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> service.list(Map.of("filters", "{\"tenantId\":\"20002\"}")));
  }

  @Test
  void unknownSortIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> service.list(Map.of("sortBy", "unknown")));
  }

  @Test
  void unknownQueueIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> service.list(Map.of("queue", "unknown")));
  }

  @Test
  void unknownExportFieldIsRejectedBeforeWriting() {
    assertThrows(
        IllegalArgumentException.class,
        () -> service.validateExport(Map.of("columns", "tenantId")));
  }

  @Test
  void exportAppliesBothViewAndExportScopes() {
    service.validateExport(Map.of());
    verify(permissions).filterRepair(any());
    verify(permissions).filterRepair(any(), eq("导出"));
  }

  @Test
  void csvQuotesAndEscapesText() {
    assertEquals("\"a\"\"b,c\"", RepairQueryService.csv("a\"b,c"));
  }

  @Test
  void csvNeutralizesFormulaIncludingMultiline() {
    assertEquals("\"'=1+1\ntext\"", RepairQueryService.csv("=1+1\ntext"));
  }

  @Test
  void nullCsvIsEmptyCell() {
    assertEquals("\"\"", RepairQueryService.csv(null));
  }

  @Test
  void advancedAllowsHiddenFieldsAndRanges() {
    assertDoesNotThrow(
        () ->
            service.list(
                Map.of(
                    "advanced",
                    "[{\"field\":\"repairAction\",\"operator\":\"contains\",\"values\":[\"更换\"]},{\"field\":\"downtimeMinutes\",\"operator\":\"range\",\"values\":[\"10\",\"60\"]},{\"field\":\"status\",\"operator\":\"in\",\"values\":[\"处理中\",\"挂起\"]}]")));
  }

  @Test
  void advancedRejectsSecurityFields() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.list(
                Map.of(
                    "advanced",
                    "[{\"field\":\"tenantId\",\"operator\":\"eq\",\"values\":[\"20002\"]}]")));
  }

  @Test
  void advancedRejectsReversedRange() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.list(
                Map.of(
                    "advanced",
                    "[{\"field\":\"reportedAt\",\"operator\":\"range\",\"values\":[\"2026-10-10T12:00\",\"2026-10-01T12:00\"]}]")));
  }

  @Test
  void advancedRejectsWrongOperatorForType() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.list(
                Map.of(
                    "advanced",
                    "[{\"field\":\"status\",\"operator\":\"contains\",\"values\":[\"待\"]}]")));
  }

  @Test
  void advancedRejectsMalformedExportBeforeWriting() {
    assertThrows(
        IllegalArgumentException.class, () -> service.validateExport(Map.of("advanced", "null")));
  }
}
