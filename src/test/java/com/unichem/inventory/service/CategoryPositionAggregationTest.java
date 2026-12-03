package com.unichem.inventory.service;

import com.unichem.inventory.domain.ActionItem;
import com.unichem.inventory.dto.CalcItem;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.BusinessUnitRepository;
import com.unichem.inventory.repo.PlantRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CategoryPositionAggregationTest {

    private static final Thresholds T = new Thresholds(180, 180, 365, 180, 90, 90, 30, 100000, 4);
    private static final String RM_KEY = "Plant A|RM-1|B1";
    private static final String RM2_KEY = "Plant A|RM-2|B2";
    private static final String CUSTOM_KEY = "Plant A|CUS-1|B3";

    @Mock private InventoryService inventory;
    @Mock private ActionService actions;
    @Mock private SettingsService settings;
    @Mock private PlantRepository plants;
    @Mock private BusinessUnitRepository bus;
    @Mock private CurrentUserService current;
    @InjectMocks private AnalyticsService analytics;

    @BeforeEach
    void setUp() {
        when(settings.thresholds()).thenReturn(T);
        when(settings.get(eq("companyName"), anyString())).thenReturn("Acme Lifesciences");
        when(settings.get(eq("currency"), anyString())).thenReturn("INR");
        when(actions.visible()).thenReturn(List.of());
        when(current.visiblePlants()).thenReturn(Set.of("Plant A"));
        when(plants.findAllByOrderBySortOrderAscNameAsc()).thenReturn(List.of());
        when(bus.findByActiveTrueOrderByOrderAsc()).thenReturn(List.of());
    }

    @Test
    void groupsByDynamicCategoryAndReusesPositionMetrics() {
        when(inventory.calculated(any())).thenReturn(List.of(
                item(1L, "API", "Plant A", "Raw Material", 600D, 300D, 200D, 100D,
                        200, 100, List.of("P1"), RM_KEY),
                item(2L, "API", "Plant A", "Raw Material", 200D, 200D, 0D, 0D,
                        10, -1, List.of(), RM2_KEY),
                item(3L, "API", "Plant A", "Custom Category", 200D, 200D, 0D, 0D,
                        10, null, List.of(), CUSTOM_KEY)
        ));
        when(actions.visible()).thenReturn(List.of(
                action("A1", RM_KEY, "In Progress", LocalDate.now().minusDays(1)),
                action("A2", CUSTOM_KEY, "Prioritized", LocalDate.now().plusDays(1)),
                action("A3", RM_KEY, "Closed", LocalDate.now().minusDays(5)),
                action("A4", null, "Prioritized", LocalDate.now().plusDays(2))
        ));

        Map<String, Object> result = analytics.categoryPosition(allFilter());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows).extracting(r -> r.get("category"))
                .containsExactly("Raw Material", "Custom Category");

        Map<String, Object> raw = rows.get(0);
        assertThat(number(raw, "batches")).isEqualTo(2);
        assertThat(number(raw, "totalValue")).isEqualTo(800D);
        assertThat(number(raw, "share")).isEqualTo(80D);
        assertThat(number(raw, "unrestricted")).isEqualTo(500D);
        assertThat(number(raw, "quality")).isEqualTo(200D);
        assertThat(number(raw, "blocked")).isEqualTo(100D);
        assertThat(number(raw, "agedOver180")).isEqualTo(600D);
        assertThat(number(raw, "expiryWithin180")).isEqualTo(600D);
        assertThat(number(raw, "expired")).isEqualTo(200D);
        assertThat(number(raw, "consumables")).isEqualTo(0D);
        assertThat(number(raw, "exceptions")).isEqualTo(1);
        assertThat(number(raw, "open")).isEqualTo(1);
        assertThat(number(raw, "overdue")).isEqualTo(1);

        Map<String, Object> custom = rows.get(1);
        assertThat(number(custom, "share")).isEqualTo(20D);
        assertThat(number(custom, "open")).isEqualTo(1);
        assertThat(number(custom, "overdue")).isEqualTo(0);

        @SuppressWarnings("unchecked")
        Map<String, Object> total = (Map<String, Object>) result.get("total");
        assertThat(total.get("label")).isEqualTo("Acme Lifesciences");
        assertThat(total.get("unit")).isEqualTo("INR");
        assertThat(number(total, "batches")).isEqualTo(3);
        assertThat(number(total, "totalValue")).isEqualTo(1000D);
        assertThat(number(total, "share")).isEqualTo(100D);
        assertThat(number(total, "open")).isEqualTo(2);
        assertThat(number(total, "overdue")).isEqualTo(1);
    }

    @Test
    void appliesDashboardFiltersAndKeepsCategoryKeysDynamic() {
        when(inventory.calculated(any())).thenReturn(List.of(
                item(1L, "API", "Plant A", "Raw Material", 500D, 500D, 0D, 0D,
                        20, null, List.of(), "Plant A|RM-1|B1"),
                item(2L, "API", "Plant A", null, 500D, 500D, 0D, 0D,
                        20, null, List.of(), "Plant A|UN-1|B2"),
                item(3L, "Formulation", "Plant B", "Finished Goods", 900D, 900D, 0D, 0D,
                        20, null, List.of(), "Plant B|FG-1|B3")
        ));

        Map<String, Object> result = analytics.categoryPosition(
                new InventoryService.Filter("API", "Plant A", "All", "All", "All", "All",
                        null, null, null, null));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(result.get("level")).isEqualTo("unit");
        assertThat(result.get("plant")).isEqualTo("Plant A");
        assertThat(rows).extracting(r -> r.get("category"))
                .containsExactly("Raw Material", "Unassigned");
        assertThat(rows).allSatisfy(r -> assertThat(number(r, "share")).isEqualTo(50D));

        @SuppressWarnings("unchecked")
        Map<String, Object> total = (Map<String, Object>) result.get("total");
        assertThat(total.get("label")).isEqualTo("Plant A");
        assertThat(number(total, "batches")).isEqualTo(2);
        assertThat(number(total, "totalValue")).isEqualTo(1000D);
    }

    @Test
    void zeroTotalValueProducesZeroSharesInsteadOfFailing() {
        when(inventory.calculated(any())).thenReturn(List.of(
                item(1L, "API", "Plant A", "Zero Value Category", 0D, 0D, 0D, 0D,
                        10, null, List.of(), "Plant A|ZERO-1|B1")
        ));

        Map<String, Object> result = analytics.categoryPosition(allFilter());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) result.get("rows");
        assertThat(rows).hasSize(1);
        assertThat(number(rows.get(0), "share")).isEqualTo(0D);

        @SuppressWarnings("unchecked")
        Map<String, Object> total = (Map<String, Object>) result.get("total");
        assertThat(number(total, "totalValue")).isEqualTo(0D);
        assertThat(number(total, "share")).isEqualTo(0D);
    }

    @Test
    void dashboardExposesTheSameDynamicCategoryPositionAndVisibilityRows() {
        when(inventory.calculated(any())).thenReturn(List.of(
                item(1L, "API", "Plant A", "Raw Material", 500D, 500D, 0D, 0D,
                        20, null, List.of(), "Plant A|RM-1|B1"),
                item(2L, "API", "Plant A", "Custom Category", 250D, 250D, 0D, 0D,
                        20, null, List.of(), "Plant A|CUS-1|B2")
        ));

        Map<String, Object> result = analytics.dashboard(allFilter());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> byCategory = (List<Map<String, Object>>) result.get("byCategory");
        assertThat(byCategory).extracting(r -> r.get("category"))
                .containsExactly("Raw Material", "Custom Category");

        @SuppressWarnings("unchecked")
        Map<String, Object> position = (Map<String, Object>) result.get("categoryPosition");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) position.get("rows");
        assertThat(rows).extracting(r -> r.get("category"))
                .containsExactly("Raw Material", "Custom Category");
    }

    private static InventoryService.Filter allFilter() {
        return new InventoryService.Filter("All", "All", "All", "All", "All", "All",
                null, null, null, null);
    }

    private static ActionItem action(String id, String itemKey, String stage, LocalDate targetDate) {
        ActionItem action = new ActionItem();
        action.setId(id);
        action.setItemKey(itemKey);
        action.setStage(stage);
        action.setTargetDate(targetDate);
        action.setBuCode("API");
        action.setPlant("Plant A");
        return action;
    }

    private static CalcItem item(
            long id,
            String bu,
            String plant,
            String category,
            double value,
            double unrestrictedValue,
            double qualityValue,
            double blockedValue,
            int age,
            Integer rsl,
            List<String> flags,
            String itemKey) {
        LocalDate today = LocalDate.now();
        return new CalcItem(
                id, bu, plant, category, "Stores", category, "C" + id, "Item " + id,
                "B" + id, "KG", "SL1",
                1D, 0D, 0D, 1D,
                today.minusDays(age), today.minusDays(age), null,
                rsl == null ? null : today.plusDays(rsl), "Expiry", null, null, null,
                value, value, unrestrictedValue, qualityValue, blockedValue,
                today.minusDays(age), age, rsl, null, null, null, null,
                "Normal", null, null, List.of("Unrestricted"), false, null, flags, 0, "P9", itemKey);
    }

    private static double number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).doubleValue();
    }
}
