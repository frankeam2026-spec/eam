package com.windasoft.eam.service.experience;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.windasoft.eam.dto.equipment.EquipmentInstalledSpareView;
import com.windasoft.eam.dto.experience.EquipmentAttentionItem;
import com.windasoft.eam.dto.experience.EquipmentExperienceViews.Counts;
import com.windasoft.eam.dto.experience.EquipmentTaskSummary;
import com.windasoft.eam.dto.experience.EquipmentTaskSummary.Labels;
import com.windasoft.eam.entity.equipment.Equipment;
import com.windasoft.eam.entity.repair.RepairOrder;
import com.windasoft.eam.repository.equipment.EquipmentQueryRepository;
import com.windasoft.eam.repository.experience.EquipmentExperienceRepository;
import com.windasoft.eam.repository.repair.RepairQueryRepository;
import com.windasoft.eam.service.equipment.EquipmentInstalledSpareService;
import com.windasoft.eam.service.inspection.InspectionListService;
import com.windasoft.eam.service.maintenance.MaintenanceListService;
import com.windasoft.eam.service.repair.RepairWorkflowService;
import com.windasoft.eam.service.system.AuthContext;
import com.windasoft.eam.service.system.PermissionService;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class EquipmentExperienceServiceTest {
  EquipmentExperienceRepository repo = mock(EquipmentExperienceRepository.class);
  EquipmentQueryRepository equipmentFacts = mock(EquipmentQueryRepository.class);
  RepairQueryRepository repairHistory = mock(RepairQueryRepository.class);
  AuthContext auth = mock(AuthContext.class);
  PermissionService permissions = mock(PermissionService.class);
  RepairWorkflowService repair = mock(RepairWorkflowService.class);
  MaintenanceListService maintenance = mock(MaintenanceListService.class);
  InspectionListService inspectionLists = mock(InspectionListService.class);
  AnomalyService anomalies = mock(AnomalyService.class);
  EquipmentInstalledSpareService installedSpares = mock(EquipmentInstalledSpareService.class);
  EquipmentExperienceService service;
  Equipment equipment;

  @BeforeEach
  void setup() {
    when(auth.tenantId()).thenReturn(1L);
    when(auth.userId()).thenReturn(11L);
    equipment = new Equipment();
    equipment.setId(1L);
    equipment.setTenantId(1L);
    equipment.setEquipmentCode("EQ-TEST");
    equipment.setDeleted(0);
    when(equipmentFacts.findFacts(1L, 1L)).thenReturn(equipment);
    when(repo.userNames(eq(1L), anySet())).thenReturn(Map.of("11", "张工", "12", "李工"));
    when(anomalies.list(eq(""), eq(1L), anyInt(), eq(100), eq(false)))
        .thenReturn(Map.of("data", List.of(), "total", 0));
    service =
        new EquipmentExperienceService(
            repo,
            equipmentFacts,
            repairHistory,
            auth,
            permissions,
            repair,
            maintenance,
            inspectionLists,
            anomalies,
            installedSpares);
  }

  EquipmentTaskSummary task(long id, String status, String deadline) {
    return new EquipmentTaskSummary(id, "BY-" + id, "maintenance", status,
        "2026-10-15 10:00:00", deadline, null,
        new Labels("保养计划", null, null, List.of("11", "12")));
  }

  @SuppressWarnings("unchecked")
  Map<String, Object> result(Object value) {
    return (Map<String, Object>) value;
  }

  @Test
  void inclusiveDateDeadlineAndMissingTime() {
    var now = LocalDateTime.of(2026, 10, 15, 23, 59, 59);
    assertFalse(EquipmentExperienceService.overdue("2026-10-15", now));
    assertTrue(EquipmentExperienceService.overdue("2026-10-14", now));
    assertTrue(EquipmentExperienceService.overdue("2026-10-15T12:00:00", now));
    assertFalse(EquipmentExperienceService.overdue("", now));
    assertFalse(EquipmentExperienceService.overdue("invalid", now));
  }

  @Test
  void countsAreFullButPreviewCappedAndPagesStable() {
    var tasks = new ArrayList<EquipmentTaskSummary>();
    for (int i = 1; i <= 8; i++)
      tasks.add(task(i, "待执行", i == 1 ? "2000-01-01" : ""));
    tasks.add(task(99L, "已完成", "2000-01-01"));
    tasks.add(task(98L, "已作废", "2000-01-01"));
    when(maintenance.equipmentTaskSummaries(1L)).thenReturn(tasks);
    var overview = service.overview(1L);
    assertEquals(8, overview.counts().maintenance());
    var preview = overview.tasks();
    assertEquals(5, preview.size());
    assertTrue(preview.getFirst().overdue());
    assertEquals("张工、李工", preview.getFirst().owner());
    var page = service.attention(1L, "maintenance", 2, 5);
    assertEquals(8, page.total());
    assertEquals(3, page.data().size());
    assertTrue(page.accessible());
    assertEquals(
        8,
        new HashSet<>(
                java.util.stream.Stream.concat(preview.stream(), page.data().stream())
                    .map(EquipmentAttentionItem::id)
                    .toList())
            .size());
  }

  @Test
  void participantAccessDoesNotPretendEmptyUnauthorisedModulesAreZero() {
    var r = new RepairOrder();
    r.setId(7L);
    r.setOrderNo("wx-0007");
    r.setStatus("处理中");
    when(repairHistory.historyByEquipment(1L, 1L, "EQ-TEST")).thenReturn(List.of(r));
    var access = service.overview(1L).access();
    assertTrue(access.repair());
    assertFalse(access.maintenance());
    assertFalse(service.attention(1L, "inspection", 1, 10).accessible());
    assertTrue(service.attention(1L, "all", 1, 10).accessible());
  }

  @Test
  void forbiddenRepairExcludedFromCountsAndEvents() {
    var r = new RepairOrder();
    r.setId(7L);
    r.setStatus("处理中");
    when(repairHistory.historyByEquipment(1L, 1L, "EQ-TEST")).thenReturn(List.of(r));
    doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(repair).viewAllowed(r);
    assertEquals(0, service.overview(1L).counts().repair());
    assertEquals(0, result(service.events(1L, "", 1, 10, "desc")).get("total"));
  }

  @Test
  void repairTimelineDoesNotReadOtherEventSources() {
    assertEquals(0, result(service.events(1L, "repair", 1, 10, "desc")).get("total"));
    verify(repairHistory).historyByEquipment(1L, 1L, "EQ-TEST");
    verifyNoInteractions(maintenance, inspectionLists, anomalies, installedSpares);
    verify(repo, never()).listSpareEvents(anyLong(), any());
  }

  @Test
  void eventsDefaultAscendingAndOverviewCanRequestNewest() {
    var r = new RepairOrder();
    r.setId(7L);
    r.setOrderNo("wx-0007");
    r.setStatus("处理中");
    when(repairHistory.historyByEquipment(1L, 1L, "EQ-TEST")).thenReturn(List.of(r));
    when(repo.listTaskEvents(1L, 7L, "eam_repair_event", "order_id"))
        .thenAnswer(
            call ->
                List.of(
                    new HashMap<String, Object>(
                        Map.of("id", "1", "time", "2026-10-01 10:00:00", "action", "报修")),
                    new HashMap<String, Object>(
                        Map.of("id", "2", "time", "2026-10-02 10:00:00", "action", "接单"))));
    var asc = (List<?>) result(service.events(1L, "", 1, 10)).get("data");
    var desc = (List<?>) result(service.events(1L, "", 1, 1, "desc")).get("data");
    assertEquals("报修", result(asc.getFirst()).get("action"));
    assertEquals("接单", result(desc.getFirst()).get("action"));
    assertEquals(2, result(service.events(1L, "repair", 2, 1, "desc")).get("total"));
    assertEquals(0, result(service.events(1L, "maintenance", 1, 10, "desc")).get("total"));
  }

  @Test
  void invalidSortKindAndOtherTenantRejected() {
    assertThrows(IllegalArgumentException.class, () -> service.events(1L, "", 1, 10, "invalid"));
    assertThrows(IllegalArgumentException.class, () -> service.events(1L, "sql", 1, 10, "desc"));
    assertThrows(IllegalArgumentException.class, () -> service.attention(1L, "sql", 1, 10));
    equipment.setTenantId(2L);
    assertThrows(IllegalArgumentException.class, () -> service.overview(1L));
  }

  @Test
  void installedPreviewHasSameSourceAndNoMixedQuantityTotal() {
    var newer = new EquipmentInstalledSpareView();
    newer.setId("2");
    newer.setInstalledAt("2026-10-02");
    newer.setQuantity(new java.math.BigDecimal("2.00"));
    var older = new EquipmentInstalledSpareView();
    older.setId("1");
    older.setInstalledAt("2026-10-01");
    older.setQuantity(new java.math.BigDecimal("5.00"));
    when(installedSpares.list(1L, 1L)).thenReturn(List.of(older, newer));
    var data = service.overview(1L);
    assertEquals(2, data.installedTotal());
    assertEquals("2", data.installed().getFirst().getId());
    verify(installedSpares).list(1L, 1L);
  }

  @Test
  void allTaskKindsAndOpenAnomaliesAreCountedSeparately() {
    var r = new RepairOrder();
    r.setId(7L);
    r.setOrderNo("wx-0007");
    r.setStatus("处理中");
    var closed = new RepairOrder();
    closed.setId(8L);
    closed.setStatus("已完成");
    when(repairHistory.historyByEquipment(1L, 1L, "EQ-TEST")).thenReturn(List.of(r, closed));
    when(maintenance.equipmentTaskSummaries(1L)).thenReturn(List.of(task(3, "待执行", "")));
    var labels = new Labels(null, null, "点检设备", List.of("12"));
    var check = new EquipmentTaskSummary(4L, "XJ-0004", "daily", "执行中", "",
        "2000-01-01T12:00:00", 11L, labels);
    var approved = new EquipmentTaskSummary(45L, "XJ-0045", "daily", "已审核", "", "", null, labels);
    var expired = new EquipmentTaskSummary(46L, "XJ-0046", "daily", "过期作废", "", "", null, labels);
    when(inspectionLists.equipmentTaskSummaries(1L)).thenReturn(List.of(check, approved, expired));
    var open =
        Map.<String, Object>of(
            "id",
            "5",
            "code",
            "YC-0005",
            "status",
            "待处理",
            "description",
            "轴承温度异常",
            "url",
            "/anomalies/5",
            "source_kind",
            "点巡检");
    var resolved = new HashMap<>(open);
    resolved.put("id", "6");
    resolved.put("status", "已消除");
    when(anomalies.list(eq(""), eq(1L), anyInt(), eq(100), eq(false)))
        .thenReturn(Map.of("data", List.of(open, resolved), "total", 2));
    var data = service.overview(1L);
    assertEquals(new Counts(1, 1, 1, 1), data.counts());
    assertEquals("inspection", data.tasks().getFirst().kind());
    assertEquals("日常点检", data.tasks().getFirst().source());
    assertEquals("张工", data.tasks().getFirst().owner());
    var anomalyPage = service.attention(1L, "anomaly", 1, 10);
    assertEquals(1, anomalyPage.total());
    assertEquals(
        "YC-0005",
        anomalyPage.data().getFirst().code());
  }
}
