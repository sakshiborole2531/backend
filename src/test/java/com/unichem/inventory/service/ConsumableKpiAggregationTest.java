package com.unichem.inventory.service;

import com.unichem.inventory.domain.ActionItem;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.ActionItemRepository;
import com.unichem.inventory.repo.BusinessUnitRepository;
import com.unichem.inventory.repo.InventoryItemRepository;
import com.unichem.inventory.repo.PlantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ConsumableKpiAggregationTest {

    private static final Thresholds T = new Thresholds(180, 180, 365, 180, 90, 90, 30, 100000, 4);

    @Mock private InventoryItemRepository repo;
    @Mock private ActionItemRepository actions;
    @Mock private CalcService calc;
    @Mock private SettingsService settings;
    @Mock private CurrentUserService current;
    @Mock private MasterLookup lookup;
    @Mock private AuditService audit;
    @Mock private DataQualityService dataQuality;
    @InjectMocks private InventoryService service;

    @Mock private InventoryService inventoryMock;
    @Mock private ActionService actionService;
    @Mock private PlantRepository plants;
    @Mock private BusinessUnitRepository bus;
    @InjectMocks private AnalyticsService analytics;

    @BeforeEach
    void setUp() {
        when(settings.thresholds()).thenReturn(T);
        when(current.visiblePlants()).thenReturn(Set.of("ROHA-API", "Baddi-1"));
        when(current.inactivePlants()).thenReturn(Set.of("Corporate"));
        when(current.allowedPlants()).thenReturn(null);
        when(actionService.visible()).thenReturn(List.<ActionItem>of());
        when(plants.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of());
        when(bus.findByActiveTrueOrderByOrderAsc()).thenReturn(List.of());
    }

    @Test
    void consumableKpisPushEveryDashboardFilterIntoSql() {
        when(repo.aggregateConsumableKpis(any(), anyInt(), anyInt(), anyInt(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(new Object[]{9L, new BigDecimal("1234.5"), 4L, new BigDecimal("99.25")});

        InventoryService.Filter f = new InventoryService.Filter(
                "API", "ROHA-API", "CON", "Unrestricted", "QC", "SL1", "ABC", 500D,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));

        InventoryService.ConsumableKpis result = service.consumableKpis(f, T);

        assertThat(result.agingCount()).isEqualTo(9L);
        assertThat(result.agingValue()).isEqualTo(1234.5D);
        assertThat(result.lyingCount()).isEqualTo(4L);
        assertThat(result.lyingValue()).isEqualTo(99.25D);

        verify(repo).aggregateConsumableKpis(
                any(LocalDate.class), eq(180), eq(365), eq(180),
                eq("API"), eq("ROHA-API"), eq("Consumable"), eq(false),
                eq("Unrestricted"), eq("QC"), eq("SL1"), eq("ABC"), eq(500D),
                eq("2026-01-01"), eq("2026-12-31"),
                argThat((Collection<String> c) -> c.contains("Baddi-1")),
                argThat((Collection<String> c) -> c.contains("Corporate")),
                eq(true));
    }

    @Test
    void consumableKpisHandleNestedNativeQueryResult() {
        when(repo.aggregateConsumableKpis(any(), anyInt(), anyInt(), anyInt(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(new Object[]{new Object[]{7L, new BigDecimal("321.75"), 3L, new BigDecimal("45.5")}});

        InventoryService.ConsumableKpis result = service.consumableKpis(null, T);

        assertThat(result.agingCount()).isEqualTo(7L);
        assertThat(result.agingValue()).isEqualTo(321.75D);
        assertThat(result.lyingCount()).isEqualTo(3L);
        assertThat(result.lyingValue()).isEqualTo(45.5D);
    }

    @Test
    void consumableKpisSendAllFiltersAsNullAndHonourRestrictedScope() {
        when(current.allowedPlants()).thenReturn(Set.of("ROHA-API"));
        when(repo.aggregateConsumableKpis(any(), anyInt(), anyInt(), anyInt(), any(), any(), any(),
                anyBoolean(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(new Object[]{0L, BigDecimal.ZERO, 0L, BigDecimal.ZERO});

        service.consumableKpis(new InventoryService.Filter("All", "All", "All", "All", "All", "All",
                null, null, null, null), T);

        verify(repo).aggregateConsumableKpis(
                any(LocalDate.class), eq(180), eq(365), eq(180),
                isNull(), isNull(), isNull(), eq(false),
                isNull(), isNull(), isNull(), isNull(), isNull(), isNull(), isNull(),
                argThat((Collection<String> c) -> c.size() == 2 && c.contains("ROHA-API")),
                argThat((Collection<String> c) -> c.contains("Corporate")),
                eq(false));
    }

    @Test
    void dashboardUsesBackendAggregateForBothConsumableCards() {
        LocalDate today = LocalDate.now();
        when(inventoryMock.calculated(null)).thenReturn(List.of(
                calcItem(1L, "Consumable", today.minusDays(200), 12_340_000D, 10),
                calcItem(2L, "Consumable", today.minusDays(400), 9_870_000D, 10),
                calcItem(3L, "Consumable", today.minusDays(200), 500_000D, 300),
                calcItem(4L, "Finished Goods", today.minusDays(400), 500_000D, 10)
        ));

        Map<String, Object> response = analytics.dashboard(new InventoryService.Filter(
                "All", "All", "All", "All", "All", "All", null, null, null, null));

        @SuppressWarnings("unchecked")
        Map<String, Object> totals = (Map<String, Object>) response.get("totals");
        @SuppressWarnings("unchecked")
        Map<String, Object> aging = (Map<String, Object>) totals.get("consumableAging");
        @SuppressWarnings("unchecked")
        Map<String, Object> lying = (Map<String, Object>) totals.get("consumablesLying");

        assertThat(aging).containsEntry("count", 1L).containsEntry("unit", "items");
        assertThat(((Number) aging.get("value")).doubleValue()).isEqualTo(1.23D);
        assertThat(lying).containsEntry("count", 1L).containsEntry("unit", "items");
        assertThat(((Number) lying.get("value")).doubleValue()).isEqualTo(0.99D);

        assertThat(((Number) totals.get("consumableAgingN")).longValue()).isEqualTo(1L);
        assertThat(((Number) totals.get("consumableAgingValue")).doubleValue()).isEqualTo(12_340_000D);
        assertThat(((Number) totals.get("consumablesLyingN")).longValue()).isEqualTo(1L);
        assertThat(((Number) totals.get("consumablesLyingValue")).doubleValue()).isEqualTo(9_870_000D);
        verify(inventoryMock).calculated(null);
    }

    private static com.unichem.inventory.dto.CalcItem calcItem(long id, String matType,
                                                                LocalDate lying, double value, Integer idle) {
        String key = "ROHA-API|C" + id + "|B" + id;
        return new com.unichem.inventory.dto.CalcItem(
                id, "API", "ROHA-API", matType, "Stores", "Raw Material", "C" + id, "Item " + id,
                "B" + id, "KG", "SL1",
                1D, 0D, 0D, 1D,
                lying, lying, null, null, null, null, null, null,
                1D, value, value, 0D, 0D,
                lying, 300, null, null, idle, null, null,
                "Normal", null, null, List.of(), false, null, List.of(), 0, "P9", key);
    }
}
