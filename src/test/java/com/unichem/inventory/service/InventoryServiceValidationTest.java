package com.unichem.inventory.service;

import com.unichem.inventory.domain.InventoryItem;
import com.unichem.inventory.domain.Plant;
import com.unichem.inventory.domain.StorageLocation;
import com.unichem.inventory.dto.Dtos.DataQualityRecordRequest;
import com.unichem.inventory.dto.Thresholds;
import com.unichem.inventory.repo.ActionItemRepository;
import com.unichem.inventory.repo.InventoryItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InventoryServiceValidationTest {
    @Mock private InventoryItemRepository repo;
    @Mock private ActionItemRepository actions;
    @Mock private CalcService calc;
    @Mock private SettingsService settings;
    @Mock private CurrentUserService current;
    @Mock private MasterLookup lookup;
    @Mock private AuditService audit;
    @Mock private DataQualityService dataQuality;

    @InjectMocks private InventoryService service;

    @BeforeEach
    void setUp() {
        Plant plant = new Plant();
        plant.setName("PLANT-A");
        plant.setSapCode("1000");
        plant.setBuCode("API");
        StorageLocation location = new StorageLocation();
        location.setCode("SL1");
        location.setName("SL1");
        location.setPlantName("PLANT-A");
        location.setActive(true);
        when(lookup.ctx()).thenReturn(new MasterLookup.Ctx(
                List.of(plant), List.of(), List.of(), List.of(), List.of(location), List.of()));
        when(settings.thresholds()).thenReturn(new Thresholds(30, 60, 90, 180, 120, 90, 30, 100000, 4));
    }

    @Test
    void blockedQuantityRequiresAReason() {
        DataQualityRecordRequest request = request("SL1", BigDecimal.ONE, null, null, null);

        assertThatThrownBy(() -> service.create(request.toInventoryRequest()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Block reason is required");
        verify(repo, never()).save(any());
    }

    @Test
    void storageLocationMustExistInTheMaster() {
        DataQualityRecordRequest request = request("UNKNOWN-SLOC", BigDecimal.ZERO, "qa hold", null, null);

        assertThatThrownBy(() -> service.create(request.toInventoryRequest()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not in the storage location master");
        verify(repo, never()).save(any());
    }

    @Test
    void sledBbdCannotPrecedeManufactureDate() {
        DataQualityRecordRequest request = request("SL1", BigDecimal.ZERO, null,
                LocalDate.of(2026, 1, 2), LocalDate.of(2026, 1, 1));

        assertThatThrownBy(() -> service.create(request.toInventoryRequest()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SLED/BBD cannot be earlier");
        verify(repo, never()).save(any());
    }

    @Test
    void validDataQualityRecordIsPersistedAndExceptionsAreRecalculated() {
        DataQualityRecordRequest request = request("SL1", BigDecimal.ONE, "QA hold",
                LocalDate.of(2026, 1, 1), LocalDate.of(2027, 1, 1));
        when(repo.save(any(InventoryItem.class))).thenAnswer(inv -> inv.getArgument(0));

        service.create(request.toInventoryRequest());

        ArgumentCaptor<InventoryItem> saved = ArgumentCaptor.forClass(InventoryItem.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getStorageLoc()).isEqualTo("SL1");
        assertThat(saved.getValue().getBlockReason()).isEqualTo("QA hold");
        assertThat(saved.getValue().getReceiptDate()).isEqualTo(LocalDate.of(2026, 6, 1));
        assertThat(saved.getValue().getLastIssueDate()).isEqualTo(LocalDate.of(2026, 6, 15));
        verify(dataQuality).syncInventoryItem(any());
    }

    private static DataQualityRecordRequest request(String storageLocation, BigDecimal blockedQty,
                                                    String blockReason, LocalDate mfg, LocalDate sledBbd) {
        return new DataQualityRecordRequest(
                "PLANT-A", "Raw Material", storageLocation, "RM-101", "Test Material", "B001", "KG",
                BigDecimal.valueOf(120.50), BigDecimal.TEN, BigDecimal.ZERO, blockedQty, blockReason,
                LocalDate.of(2026, 6, 1), LocalDate.of(2026, 5, 20), LocalDate.of(2026, 6, 15),
                mfg, sledBbd, "Expiry", "Created from Data Entry & Quality");
    }
}
