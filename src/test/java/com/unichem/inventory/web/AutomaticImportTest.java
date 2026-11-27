package com.unichem.inventory.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.unichem.inventory.domain.*;
import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory. dto.Thresholds;
import com.unichem.inventory.repo.*;
import com.unichem.inventory.service.*;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
class AutomaticImportTest {

    @TempDir
    Path tempDir;

    @Mock private AutomaticImportConfigurationRepository configRepo;
    @Mock private ImportHistoryRepository historyRepo;
    @Mock private InventoryItemRepository inventoryRepo;
    @Mock private ActionItemRepository actionRepo;
    @Mock private InventorySnapshotRepository snapshotRepo;
    @Mock private SyncLogRepository syncLogRepo;
    @Mock private PlantRepository plantRepo;
    @Mock private BusinessUnitRepository buRepo;
    @Mock private MaterialTypeMapRepository mtypeRepo;
    @Mock private MaterialGroupMapRepository mgroupRepo;
    @Mock private StorageLocationRepository slocRepo;
    @Mock private AppUserRepository userRepo;
    @Mock private AppRoleRepository roleRepo;
    @Mock private SettingsService settingsService;
    @Mock private SnapshotService snapshotService;
    @Mock private AuditService auditService;

    private CurrentUserService currentUserService;
    private MasterLookup masterLookup;
    private CalcService calcService;
    private ImportService importService;
    private AutomaticImportService automaticImportService;
    private AutomaticImportController controller;
    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    private final Map<Long, AutomaticImportConfiguration> configStore = new LinkedHashMap<>();
    private final Map<Long, ImportHistory> historyStore = new LinkedHashMap<>();
    private final Map<Long, InventoryItem> inventoryStore = new LinkedHashMap<>();
    private final Map<String, ActionItem> actionStore = new LinkedHashMap<>();
    private final Map<Long, InventorySnapshot> snapshotStore = new LinkedHashMap<>();
    private final Map<Long, Plant> plantStore = new LinkedHashMap<>();
    private final Map<String, BusinessUnit> buStore = new LinkedHashMap<>();
    private final Map<String, MaterialTypeMap> mtypeStore = new LinkedHashMap<>();
    private final Map<String, AppUser> userStore = new LinkedHashMap<>();

    private long nextConfigId = 1L;
    private long nextHistoryId = 1L;
    private long nextInventoryId = 1L;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        configStore.clear();
        historyStore.clear();
        inventoryStore.clear();
        actionStore.clear();
        snapshotStore.clear();
        plantStore.clear();
        buStore.clear();
        mtypeStore.clear();
        userStore.clear();
        nextConfigId = 1L;
        nextHistoryId = 1L;
        nextInventoryId = 1L;

        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        currentUserService = new CurrentUserService(userRepo, roleRepo, plantRepo);
        masterLookup = new MasterLookup(plantRepo, buRepo, mtypeRepo, mgroupRepo, slocRepo);
        calcService = new CalcService();
        importService = new ImportService(inventoryRepo, actionRepo, syncLogRepo, masterLookup,
                currentUserService, calcService, settingsService, snapshotService, auditService);
        automaticImportService = new AutomaticImportService(
                configRepo, historyRepo, plantRepo, importService, currentUserService, auditService,
                null, tempDir.toString() + ";C:\\Inventory_Sap");
        controller = new AutomaticImportController(automaticImportService);
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        setupRepositoryMocks();
        seedMastersAndExistingRecords();
        authenticateAsAdmin();
    }

    @AfterEach
    void tearDown() {
        if (automaticImportService != null) {
            automaticImportService.shutdown();
        }
        SecurityContextHolder.clearContext();
    }

    private void setupRepositoryMocks() {
        // AutomaticImportConfigurationRepository
        lenient().when(configRepo.findByOrganizationId(anyLong())).thenAnswer(inv -> {
            Long orgId = inv.getArgument(0);
            return configStore.values().stream()
                    .filter(c -> Objects.equals(c.getOrganizationId(), orgId))
                    .findFirst()
                    .map(this::cloneConfig);
        });
        lenient().when(configRepo.findById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return Optional.ofNullable(configStore.get(id)).map(this::cloneConfig);
        });
        lenient().when(configRepo.save(any(AutomaticImportConfiguration.class))).thenAnswer(inv -> {
            AutomaticImportConfiguration c = inv.getArgument(0);
            if (c.getId() == null) c.setId(nextConfigId++);
            AutomaticImportConfiguration copy = cloneConfig(c);
            configStore.put(copy.getId(), copy);
            return cloneConfig(copy);
        });

        // ImportHistoryRepository
        lenient().when(historyRepo.save(any(ImportHistory.class))).thenAnswer(inv -> {
            ImportHistory h = inv.getArgument(0);
            if (h.getId() == null) h.setId(nextHistoryId++);
            historyStore.put(h.getId(), h);
            return h;
        });
        lenient().when(historyRepo.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(historyStore.get(inv.<Long>getArgument(0))));
        lenient().when(historyRepo.findAllByOrderByImportStartedAtDesc(any(Pageable.class))).thenAnswer(inv -> {
            Pageable p = inv.getArgument(0);
            List<ImportHistory> sorted = historyStore.values().stream()
                    .sorted(Comparator.comparing(ImportHistory::getImportStartedAt).reversed())
                    .toList();
            return new PageImpl<>(sorted, p, sorted.size());
        });

        // InventoryItemRepository (with transactional snapshot simulation on failure)
        lenient().when(inventoryRepo.findAll()).thenAnswer(inv -> new ArrayList<>(inventoryStore.values()));
        lenient().doAnswer(inv -> {
            inventoryStore.clear();
            return null;
        }).when(inventoryRepo).deleteAllInBatch();
        lenient().when(inventoryRepo.deleteByPlantIn(anyCollection())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Collection<String> plantsToRemove = inv.getArgument(0);
            int before = inventoryStore.size();
            inventoryStore.values().removeIf(i -> plantsToRemove.contains(i.getPlant()));
            return before - inventoryStore.size();
        });
        lenient().when(inventoryRepo.saveAll(anyIterable())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Iterable<InventoryItem> items = inv.getArgument(0);
            List<InventoryItem> saved = new ArrayList<>();
            for (InventoryItem item : items) {
                if (item.getId() == null) item.setId(nextInventoryId++);
                inventoryStore.put(item.getId(), item);
                saved.add(item);
            }
            return saved;
        });

        // Masters & Settings
        lenient().when(plantRepo.findAll()).thenAnswer(inv -> new ArrayList<>(plantStore.values()));
        lenient().when(buRepo.findAll()).thenAnswer(inv -> new ArrayList<>(buStore.values()));
        lenient().when(mtypeRepo.findAll()).thenAnswer(inv -> new ArrayList<>(mtypeStore.values()));
        lenient().when(mgroupRepo.findAll()).thenReturn(List.of());
        lenient().when(slocRepo.findAll()).thenReturn(List.of());
        lenient().when(settingsService.thresholds()).thenReturn(
                new Thresholds(180, 180, 365, 180, 90, 90, 30, 500000.0, 4));
        lenient().when(userRepo.findByUsernameIgnoreCase(anyString())).thenAnswer(inv ->
                Optional.ofNullable(userStore.get(inv.<String>getArgument(0).toLowerCase())));
    }

    private void seedMastersAndExistingRecords() {
        buStore.put("API", new BusinessUnit(1L, "API", "Active Pharmaceutical Ingredients", "API", true, 1));
        buStore.put("Formulation", new BusinessUnit(2L, "Formulation", "Formulation", "OSD", true, 2));

        plantStore.put(1L, new Plant(1L, "1710", "PITHAMPUR-API", "API", 1L, "Pithampur", true, 1));
        plantStore.put(2L, new Plant(2L, "1720", "KOLHAPUR-API", "API", 1L, "Kolhapur", true, 2));
        plantStore.put(3L, new Plant(3L, "1100", "Baddi-1", "Formulation", 2L, "Baddi", true, 3));

        MaterialTypeMap zraw = new MaterialTypeMap();
        zraw.setSapCode("ZRAW"); zraw.setDescription("ULL Raw Materials"); zraw.setCategory("Raw Material"); zraw.setActive(true);
        mtypeStore.put("ZRAW", zraw);

        MaterialTypeMap zfin = new MaterialTypeMap();
        zfin.setSapCode("ZFIN"); zfin.setDescription("ULL Finished Products"); zfin.setCategory("Finished Goods"); zfin.setActive(true);
        mtypeStore.put("ZFIN", zfin);

        // Seed existing ActionItem and InventorySnapshot to verify they are preserved across imports
        ActionItem act = new ActionItem();
        act.setId("ACT-0001");
        act.setItemKey("PITHAMPUR-API|RM-100|B01");
        act.setBuCode("API");
        act.setPlant("PITHAMPUR-API");
        act.setActionType("Consumption planning");
        act.setPlan("Consume before retest");
        act.setPriority("P1");
        act.setFunctionName("Production");
        act.setStage("Owned");
        actionStore.put(act.getId(), act);

        InventorySnapshot snap = new InventorySnapshot();
        snap.setId(1L);
        snap.setPeriod("2026-10");
        snap.setSnapDate(LocalDate.of(2026, 10, 31));
        snap.setFy("2026-27");
        snap.setSource("manual");
        snapshotStore.put(snap.getId(), snap);
    }

    private void authenticateAsAdmin() {
        AppUser admin = new AppUser();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setName("Admin User");
        admin.setRoleCode("admin");
        admin.setScopeAll(true);
        admin.setActive(true);
        userStore.put("admin", admin);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin", null,
                        List.of(new SimpleGrantedAuthority("sap.config"),
                                new SimpleGrantedAuthority("masters.edit"),
                                new SimpleGrantedAuthority("import.data"),
                                new SimpleGrantedAuthority("audit.view"))));
    }

    private AutomaticImportConfiguration cloneConfig(AutomaticImportConfiguration s) {
        AutomaticImportConfiguration c = new AutomaticImportConfiguration();
        c.setId(s.getId());
        c.setOrganizationId(s.getOrganizationId());
        c.setEnabled(s.isEnabled());
        c.setConfiguredFolderPath(s.getConfiguredFolderPath());
        c.setConfiguredFileName(s.getConfiguredFileName());
        c.setConfiguredFilePath(s.getConfiguredFilePath());
        c.setImportFrequencyHours(s.getImportFrequencyHours());
        c.setImportMode(s.getImportMode());
        c.setSkipUnchangedFile(s.isSkipUnchangedFile());
        c.setScopeBuCode(s.getScopeBuCode());
        c.setScopePlantName(s.getScopePlantName());
        c.setFirstExecutionAt(s.getFirstExecutionAt());
        c.setLastExecutionAt(s.getLastExecutionAt());
        c.setLastSuccessfulImportAt(s.getLastSuccessfulImportAt());
        c.setLastImportedFileModifiedAt(s.getLastImportedFileModifiedAt());
        c.setLastImportedFileSize(s.getLastImportedFileSize());
        c.setNextExecutionAt(s.getNextExecutionAt());
        c.setLastImportStatus(s.getLastImportStatus());
        c.setLastImportMessage(s.getLastImportMessage());
        c.setLockAcquiredAt(s.getLockAcquiredAt());
        c.setLockedBy(s.getLockedBy());
        c.setCreatedAt(s.getCreatedAt());
        c.setUpdatedAt(s.getUpdatedAt());
        c.setCreatedBy(s.getCreatedBy());
        c.setUpdatedBy(s.getUpdatedBy());
        c.setVersion(s.getVersion());
        return c;
    }

    private Path writeSapExcelFile(String fileName, List<List<String>> dataRows) throws Exception {
        Path file = tempDir.resolve(fileName);
        String[] headers = ImportService.SAP_COLUMNS.toArray(new String[0]);
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet sh = wb.createSheet("SAP Stock");
            Row hr = sh.createRow(0);
            for (int c = 0; c < headers.length; c++) {
                hr.createCell(c).setCellValue(headers[c]);
            }
            int rIdx = 1;
            for (List<String> rowVals : dataRows) {
                Row row = sh.createRow(rIdx++);
                for (int c = 0; c < rowVals.size(); c++) {
                    row.createCell(c).setCellValue(rowVals.get(c) != null ? rowVals.get(c) : "");
                }
            }
            try (OutputStream out = Files.newOutputStream(file)) {
                wb.write(out);
            }
        }
        return file;
    }

    private List<String> sapRow(String code, String desc, String plant, String sloc, String matType, String batch, String qty, String val, String grDate, String expDate) {
        return List.of(
                code, desc, plant, sloc, matType, "APIS",
                "KG", batch, qty, val, "0",
                "0", "0", "0", "0",
                "0", "0", "0", "2026-01-10", expDate,
                grDate, "2026-10-01"
        );
    }

    // 1. Save automatic import configuration
    @Test
    @DisplayName("1. Save and retrieve automatic import configuration via PUT & GET /api/automatic-import/config")
    void saveAutomaticImportConfiguration() throws Exception {
        String folder = tempDir.toString();
        String filePath = tempDir.resolve("SAP_Inventory.xlsx").toString();

        AutomaticImportConfigRequest req = new AutomaticImportConfigRequest(
                1L, folder, "SAP_Inventory.xlsx", filePath, 24, "REPLACE_IN_SCOPE", false, true, null, null);

        mockMvc.perform(put("/api/automatic-import/config")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configuredFolderPath").value(folder))
                .andExpect(jsonPath("$.configuredFileName").value("SAP_Inventory.xlsx"))
                .andExpect(jsonPath("$.importFrequencyHours").value(24))
                .andExpect(jsonPath("$.importMode").value("REPLACE_IN_SCOPE"))
                .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(get("/api/automatic-import/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configuredFileName").value("SAP_Inventory.xlsx"));
    }

    // 2. Enable and disable automation & verify 24-hour scheduling
    @Test
    @DisplayName("2. Enable and disable automation and verify 24-hour nextExecutionAt calculation")
    void enableAndDisableAutomation() throws Exception {
        OffsetDateTime before = OffsetDateTime.now();

        mockMvc.perform(post("/api/automatic-import/enable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.status").value("WAITING_FOR_NEXT_IMPORT"))
                .andExpect(jsonPath("$.importFrequencyHours").value(24))
                .andExpect(jsonPath("$.nextExecutionAt").isNotEmpty());

        AutomaticImportStatusDto enabledStatus = automaticImportService.getStatus(1L);
        assertThat(enabledStatus.nextExecutionAt()).isAfter(before.plusHours(23).plusMinutes(55));
        assertThat(enabledStatus.nextExecutionAt()).isBefore(before.plusHours(24).plusMinutes(5));

        mockMvc.perform(post("/api/automatic-import/disable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.status").value("DISABLED"))
                .andExpect(jsonPath("$.nextExecutionAt").doesNotExist());
    }

    // 3. Validate configured directory and Excel file format/path security
    @Test
    @DisplayName("3. Validate configured directory, reject path traversal and unsupported file extensions")
    void validateDirectoryAndFileFormat() {
        // Path traversal rejected
        assertThatThrownBy(() -> automaticImportService.validateAndResolvePaths(
                tempDir.toString() + "\\..\\secret", "SAP_Inventory.xlsx", null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Path traversal");

        // Unauthorized directory rejected
        assertThatThrownBy(() -> automaticImportService.validateAndResolvePaths(
                "C:\\Unauthorized_Folder", "SAP_Inventory.xlsx", null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not an authorized import directory");

        // Unsupported file extension (.csv / .txt) rejected
        assertThatThrownBy(() -> automaticImportService.validateAndResolvePaths(
                tempDir.toString(), "SAP_Inventory.txt", null, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Only .xlsx and .xls files are supported");
    }

    // 4. Import the first inventory file, then replace file contents on Day 2 and import updated data
    @Test
    @DisplayName("4. Import Day 1 Excel file and replace with updated Day 2 Excel file contents")
    void importFirstFileAndReplaceWithUpdatedFile() throws Exception {
        // Day 1 file: 2 batches
        Path file = writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("RM-101", "Lactose IP", "1710", "RM01", "ZRAW", "B001", "100", "25000", "2026-06-01", "2027-06-01"),
                sapRow("FG-201", "Losartan 50mg", "1100", "FG01", "ZFIN", "B002", "500", "150000", "2026-07-01", "2027-07-01")
        ));

        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "SAP_Inventory.xlsx", file.toString(), 24, "REPLACE_IN_SCOPE", true, true, null, null));

        // Execute Day 1 manual import
        ImportHistoryDto day1 = automaticImportService.runNow(1L, true);
        assertThat(day1.status()).isEqualTo("SUCCESS");
        assertThat(day1.addedRecords()).isEqualTo(2);
        assertThat(inventoryStore.values()).extracting(InventoryItem::getCode).containsExactlyInAnyOrder("RM-101", "FG-201");

        // Day 2: Replace Excel file at the same path with new contents (3 different/updated batches)
        writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("RM-101", "Lactose IP", "1710", "RM01", "ZRAW", "B001-NEW", "250", "62500", "2026-08-01", "2027-08-01"),
                sapRow("RM-303", "Methanol", "1720", "RM01", "ZRAW", "B003", "1000", "42000", "2026-08-15", "2027-08-15"),
                sapRow("FG-404", "Amlodipine", "1100", "FG01", "ZFIN", "B004", "300", "90000", "2026-09-01", "2027-09-01")
        ));
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(120)));

        // Execute Day 2 scheduled import
        ImportHistoryDto day2 = automaticImportService.runScheduled(1L);
        assertThat(day2.status()).isEqualTo("SUCCESS");
        assertThat(day2.importType()).isEqualTo("AUTOMATIC");
        assertThat(day2.addedRecords()).isEqualTo(3);

        // Verify Day 1 records were replaced by Day 2 records
        assertThat(inventoryStore.values()).hasSize(3);
        assertThat(inventoryStore.values()).extracting(InventoryItem::getCode)
                .containsExactlyInAnyOrder("RM-101", "RM-303", "FG-404");
        assertThat(inventoryStore.values()).extracting(InventoryItem::getBatch)
                .containsExactlyInAnyOrder("B001-NEW", "B003", "B004");
    }

    // 5. Restart Spring Boot and verify schedule recovery
    @Test
    @DisplayName("5. Verify schedule recovery after Spring Boot restart")
    void verifyScheduleRecoveryAfterRestart() {
        AutomaticImportConfiguration persisted = new AutomaticImportConfiguration();
        persisted.setId(1L);
        persisted.setOrganizationId(1L);
        persisted.setEnabled(true);
        persisted.setConfiguredFolderPath(tempDir.toString());
        persisted.setConfiguredFileName("SAP_Inventory.xlsx");
        persisted.setConfiguredFilePath(tempDir.resolve("SAP_Inventory.xlsx").toString());
        persisted.setImportFrequencyHours(24);
        persisted.setImportMode("REPLACE_IN_SCOPE");
        persisted.setLastExecutionAt(OffsetDateTime.now().minusHours(25));
        persisted.setNextExecutionAt(OffsetDateTime.now().minusHours(1)); // past due during server downtime
        persisted.setLastImportStatus("WAITING_FOR_NEXT_IMPORT");
        configStore.put(1L, persisted);

        // Simulate application restart
        automaticImportService.recoverSchedulesOnStartup();

        AutomaticImportStatusDto status = automaticImportService.getStatus(1L);
        assertThat(status.enabled()).isTrue();
        assertThat(status.nextExecutionAt()).isAfter(OffsetDateTime.now());
    }

    // 6. Prevent overlapping imports
    @Test
    @DisplayName("6. Prevent overlapping concurrent imports with lock")
    void preventOverlappingImports() throws Exception {
        Path file = writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("RM-101", "Lactose IP", "1710", "RM01", "ZRAW", "B001", "100", "25000", "2026-06-01", "2027-06-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "SAP_Inventory.xlsx", file.toString(), 24, "REPLACE_IN_SCOPE", true, false, null, null));

        // Simulate an active DB lock held by another running job
        AutomaticImportConfiguration lockedCfg = configStore.get(1L);
        lockedCfg.setLockAcquiredAt(OffsetDateTime.now());
        lockedCfg.setLockedBy("other-instance");
        configStore.put(1L, lockedCfg);

        assertThatThrownBy(() -> automaticImportService.runNow(1L, true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("lock");
    }

    // 7. Reject invalid Excel files & verify failed imports preserve previous inventory, actions, and snapshots
    @Test
    @DisplayName("7. Reject invalid Excel data and preserve existing inventory, action records, and historical snapshots")
    void rejectInvalidExcelAndPreserveExistingInventoryActionsAndSnapshots() throws Exception {
        // First load valid initial inventory
        Path file = writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("RM-100", "Initial API Material", "1710", "RM01", "ZRAW", "B01", "100", "50000", "2026-05-01", "2027-05-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "SAP_Inventory.xlsx", file.toString(), 24, "REPLACE_IN_SCOPE", true, false, null, null));
        automaticImportService.runNow(1L, true);
        assertThat(inventoryStore.values()).hasSize(1);

        // Now write an invalid Excel file (unknown Plant '9999-UNKNOWN' and missing Material Code)
        writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("", "Missing Code Row", "9999-UNKNOWN", "RM01", "ZRAW", "B99", "100", "10000", "2026-05-01", "2027-05-01")
        ));

        assertThatThrownBy(() -> automaticImportService.runNow(1L, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Validation failed — existing inventory preserved");

        // Verify previous inventory, action items, and snapshots remain completely intact
        assertThat(inventoryStore.values()).hasSize(1);
        assertThat(inventoryStore.values().iterator().next().getCode()).isEqualTo("RM-100");
        assertThat(actionStore).containsKey("ACT-0001");
        assertThat(snapshotStore).containsKey(1L);

        // Verify failure was recorded in ImportHistory and status updated to FAILED
        AutomaticImportStatusDto status = automaticImportService.getStatus(1L);
        assertThat(status.status()).isEqualTo("FAILED");
        assertThat(status.lastImportMessage()).contains("Validation failed");
        assertThat(historyStore.values()).anyMatch(h -> "FAILED".equals(h.getStatus()));
    }

    // 8. Verify authorized scope restrictions (REPLACE_IN_SCOPE only replaces records within scope)
    @Test
    @DisplayName("8. Verify REPLACE_IN_SCOPE only replaces inventory within the authorized plant scope and preserves other plants")
    void verifyAuthorizedScopeRestrictions() throws Exception {
        // Seed initial inventory across two plants: PITHAMPUR-API and Baddi-1
        InventoryItem pithampurItem = new InventoryItem();
        pithampurItem.setId(10L);
        pithampurItem.setBuCode("API");
        pithampurItem.setPlant("PITHAMPUR-API");
        pithampurItem.setMatType("Raw Material");
        pithampurItem.setCode("RM-OLD-API");
        pithampurItem.setName("Old API Material");
        pithampurItem.setBatch("B-OLD-1");
        pithampurItem.setUnrestrictedQty(BigDecimal.valueOf(50));
        pithampurItem.setUnitCost(BigDecimal.valueOf(100));
        inventoryStore.put(10L, pithampurItem);

        InventoryItem baddiItem = new InventoryItem();
        baddiItem.setId(11L);
        baddiItem.setBuCode("Formulation");
        baddiItem.setPlant("Baddi-1");
        baddiItem.setMatType("Finished Goods");
        baddiItem.setCode("FG-BADDI-KEEP");
        baddiItem.setName("Baddi Finished Good");
        baddiItem.setBatch("B-KEEP-1");
        baddiItem.setUnrestrictedQty(BigDecimal.valueOf(200));
        baddiItem.setUnitCost(BigDecimal.valueOf(300));
        inventoryStore.put(11L, baddiItem);

        // Configure automatic import scoped ONLY to PITHAMPUR-API
        Path file = writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("RM-NEW-API", "New Pithampur Material", "1710", "RM01", "ZRAW", "B-NEW-1", "120", "36000", "2026-08-01", "2027-08-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "SAP_Inventory.xlsx", file.toString(), 24, "REPLACE_IN_SCOPE", true, false, "API", "PITHAMPUR-API"));

        ImportHistoryDto res = automaticImportService.runNow(1L, true);
        assertThat(res.status()).isEqualTo("SUCCESS");

        // PITHAMPUR-API old item was replaced by RM-NEW-API, while Baddi-1 item (FG-BADDI-KEEP) was preserved!
        assertThat(inventoryStore.values()).extracting(InventoryItem::getCode)
                .containsExactlyInAnyOrder("FG-BADDI-KEEP", "RM-NEW-API");
    }

    // 9. Verify REST endpoints for run-now, status, history list, and history details
    @Test
    @DisplayName("9. Verify /run-now, /status, /history, and /history/{id} REST API endpoints")
    void verifyRestEndpointsForRunNowStatusAndHistory() throws Exception {
        Path file = writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("RM-501", "API Material 501", "1710", "RM01", "ZRAW", "B501", "80", "16000", "2026-09-01", "2027-09-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "SAP_Inventory.xlsx", file.toString(), 24, "REPLACE_IN_SCOPE", true, false, null, null));

        mockMvc.perform(post("/api/automatic-import/run-now"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.importType").value("MANUAL"))
                .andExpect(jsonPath("$.addedRecords").value(1));

        mockMvc.perform(get("/api/automatic-import/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.status").value("WAITING_FOR_NEXT_IMPORT"))
                .andExpect(jsonPath("$.configuredFileName").value("SAP_Inventory.xlsx"))
                .andExpect(jsonPath("$.lastSuccessfulImportAt").isNotEmpty());

        mockMvc.perform(get("/api/automatic-import/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].fileName").value("SAP_Inventory.xlsx"));

        Long historyId = historyStore.keySet().iterator().next();
        mockMvc.perform(get("/api/automatic-import/history/" + historyId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(historyId))
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.successfulRecords").value(1));
    }

    // 10. Verify /api/inventory/import streaming Excel import, 400 Bad Request on invalid file, and 500 on unexpected error
    @Test
    @DisplayName("10. Verify /api/inventory/import endpoint with streaming XLSX, 400 Bad Request, and 500 error handling")
    void verifyInventoryControllerImportEndpoint() throws Exception {
        InventoryService invService = mock(InventoryService.class);
        ExportService expService = mock(ExportService.class);
        InventoryController invController = new InventoryController(invService, importService, expService);
        MockMvc invMvc = MockMvcBuilders.standaloneSetup(invController)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        // a) Valid XLSX import via streaming parser
        Path file = writeSapExcelFile("Material Inventory 02112026.XLSX", List.of(
                sapRow("RM-801", "Streaming Material 1", "1710", "RM01", "ZRAW", "B801", "150", "45000", "2026-09-01", "2027-09-01"),
                sapRow("FG-802", "Streaming Material 2", "1100", "FG01", "ZFIN", "B802", "200", "80000", "2026-09-05", "2027-09-05")
        ));
        org.springframework.mock.web.MockMultipartFile validFile = new org.springframework.mock.web.MockMultipartFile(
                "file", "Material Inventory 02112026.XLSX",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                Files.readAllBytes(file));

        invMvc.perform(multipart("/api/inventory/import")
                        .file(validFile)
                        .param("format", "AUTO")
                        .param("mode", "upsert")
                        .param("preview", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rowsRead").value(2))
                .andExpect(jsonPath("$.ready").value(2))
                .andExpect(jsonPath("$.committed").value(true));

        // b) Corrupted / invalid .xlsx file returns 400 Bad Request instead of hanging
        org.springframework.mock.web.MockMultipartFile corruptedFile = new org.springframework.mock.web.MockMultipartFile(
                "file", "corrupted.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "not-a-valid-zip-or-xlsx".getBytes());

        invMvc.perform(multipart("/api/inventory/import")
                        .file(corruptedFile)
                        .param("preview", "true"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").isNotEmpty());

        // c) Unexpected NullPointerException in service returns 500 Internal Server Error instead of hanging
        ImportService failingImporter = mock(ImportService.class);
        when(failingImporter.runBytes(any(), any(), any(), any(), any(), anyBoolean()))
                .thenThrow(new NullPointerException("Simulated NPE during import"));
        InventoryController failingController = new InventoryController(invService, failingImporter, expService);
        MockMvc failingMvc = MockMvcBuilders.standaloneSetup(failingController)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        failingMvc.perform(multipart("/api/inventory/import")
                        .file(validFile)
                        .param("preview", "false"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("Simulated NPE during import"));
    }

    // 11. Verify multi-level BU-wise and Unit-wise reporting endpoints (/api/reports/summary, /api/reports/generate, /api/reports/pdf)
    @Test
    @DisplayName("11. Verify /api/reports/summary, /api/reports/generate, and /api/reports/pdf multi-level aggregation and PDF stream")
    void verifyReportSummaryAndPdfEndpoints() throws Exception {
        // Import sample records across API (PITHAMPUR-API, KOLHAPUR-API) and Formulation (Baddi-1)
        Path file = writeSapExcelFile("Report_Seed.xlsx", List.of(
                sapRow("RM-901", "API Raw Mat 1", "1710", "RM01", "ZRAW", "B901", "100", "50000", "2025-11-01", "2026-12-15"),
                sapRow("RM-902", "API Raw Mat 2", "1720", "RM01", "ZRAW", "B902", "200", "80000", "2026-09-01", "2027-09-01"),
                sapRow("FG-903", "Formulation FG 1", "1100", "FG01", "ZFIN", "B903", "300", "120000", "2026-08-01", "2027-08-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "Report_Seed.xlsx", file.toString(), 24, "REPLACE_IN_SCOPE", true, false, null, null));
        automaticImportService.runNow(1L, true);

        lenient().when(actionRepo.findAll()).thenAnswer(inv -> new ArrayList<>(actionStore.values()));
        lenient().when(buRepo.findAllByOrderBySortOrderAscCodeAsc()).thenAnswer(inv -> new ArrayList<>(buStore.values()));
        lenient().when(plantRepo.findAllByOrderBySortOrderAscNameAsc()).thenAnswer(inv -> new ArrayList<>(plantStore.values()));
        lenient().when(settingsService.all()).thenReturn(Map.of(
                "companyName", "Unichem Laboratories Ltd.",
                "companyShort", "UNICHEM",
                "sync.source", "SAP Stock"
        ));

        InventoryService invService = new InventoryService(inventoryRepo, actionRepo, calcService, settingsService, currentUserService, masterLookup, auditService);
        ActionService actService = new ActionService(actionRepo, inventoryRepo, invService, calcService, settingsService, currentUserService, auditService);
        AnalyticsService analyticsService = new AnalyticsService(invService, actService, settingsService, plantRepo, buRepo, currentUserService);
        ExportService exportService = new ExportService(invService, actService, analyticsService, settingsService, auditService);
        ReportService reportService = new ReportService(invService, actService, settingsService, snapshotService, buRepo, plantRepo, currentUserService, auditService);
        ReportController reportController = new ReportController(analyticsService, snapshotService, exportService, currentUserService, auditService, reportService);

        MockMvc repMvc = MockMvcBuilders.standaloneSetup(reportController)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        // a) GET /api/reports/summary
        repMvc.perform(get("/api/reports/summary")
                        .param("repType", "both")
                        .param("bu", "All"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reportType").value("both"))
                .andExpect(jsonPath("$.totalSummary.agg.n").value(3))
                .andExpect(jsonPath("$.totalSummary.agg.v").value(250000.0))
                .andExpect(jsonPath("$.buSummaryRows.length()").value(2))
                .andExpect(jsonPath("$.unitSummaryRows").isNotEmpty());

        // b) POST /api/reports/generate filtered to API BU
        ReportFilterRequest postReq = new ReportFilterRequest(
                "bu", "bu", "API", "API", List.of("API"), null,
                null, null, null, null,
                "all", null, null, null, null, null, null,
                Map.of("summary", true, "status", true), null, 10, "QA Reviewer"
        );
        repMvc.perform(post("/api/reports/generate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(postReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectedBu").value("API"))
                .andExpect(jsonPath("$.preparedBy").value("QA Reviewer"))
                .andExpect(jsonPath("$.totalSummary.agg.n").value(2))
                .andExpect(jsonPath("$.totalSummary.agg.v").value(130000.0))
                .andExpect(jsonPath("$.totalSummary.ac.open").value(1));

        // c) GET /api/reports/pdf returns valid PDF 1.4 binary stream
        byte[] pdfBytes = repMvc.perform(get("/api/reports/pdf").param("repType", "both"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andReturn().getResponse().getContentAsByteArray();

        assertThat(new String(pdfBytes, 0, 8)).startsWith("%PDF-1.4");

        // d) GET /api/reports/dashboard returns batch counts alongside financial values for Unrestricted, Quality, Blocked
        repMvc.perform(get("/api/reports/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.batchCount").value(3))
                .andExpect(jsonPath("$.unrestrictedBatchCount").value(3))
                .andExpect(jsonPath("$.qualityBatchCount").value(0))
                .andExpect(jsonPath("$.blockedBatchCount").value(0))
                .andExpect(jsonPath("$.totals.batchCount").value(3))
                .andExpect(jsonPath("$.totals.unrestrictedBatchCount").value(3))
                .andExpect(jsonPath("$.totals.qualityBatchCount").value(0))
                .andExpect(jsonPath("$.totals.blockedBatchCount").value(0))
                .andExpect(jsonPath("$.totals.uN").value(3))
                .andExpect(jsonPath("$.totals.qN").value(0))
                .andExpect(jsonPath("$.totals.bN").value(0))
                .andExpect(jsonPath("$.byCategory[0].batchCount").value(2))
                .andExpect(jsonPath("$.byCategory[0].unrestrictedBatchCount").value(2))
                .andExpect(jsonPath("$.byStatus[0].status").value("Unrestricted"))
                .andExpect(jsonPath("$.byStatus[0].batchCount").value(3));
    }

    // 12. Verify Inventory by Category API (/api/inventory/category-summary, /api/inventory/counts, /api/inventory/export/csv)
    @Test
    @DisplayName("12. Verify Inventory by Category summary, total row, combinable filters, hidden record count, and CSV export")
    void verifyInventoryByCategoryScreenApis() throws Exception {
        // Seed active records + an inactive plant record
        Path file = writeSapExcelFile("Category_Seed.xlsx", List.of(
                sapRow("RM-101", "MYCLAV ACTIVE POWDER", "1710", "RM01", "ZRAW", "BMYC01", "100", "50000", "2025-11-01", "2026-12-15"),
                sapRow("RM-102", "LACTOSE MONOHYDRATE", "1720", "RM01", "ZRAW", "BLAC02", "200", "80000", "2026-09-01", "2027-09-01"),
                sapRow("FG-103", "MYCLAV 625 TABLETS", "1100", "FG01", "ZFIN", "BMYC02", "300", "120000", "2026-08-01", "2027-08-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "Category_Seed.xlsx", file.toString(), 24, "REPLACE_IN_SCOPE", true, false, null, null));
        automaticImportService.runNow(1L, true);

        // Add 1 record belonging to an inactive plant ("OLD-INACTIVE-PLANT") to verify hidden record counts
        Plant inactivePlant = new Plant();
        inactivePlant.setId(99L);
        inactivePlant.setName("OLD-INACTIVE-PLANT");
        inactivePlant.setSapCode("9999");
        inactivePlant.setBuCode("API");
        inactivePlant.setBusinessUnitId(1L);
        inactivePlant.setActive(false);
        plantStore.put(99L, inactivePlant);

        InventoryItem hiddenItem = new InventoryItem();
        hiddenItem.setId(999L);
        hiddenItem.setPlant("OLD-INACTIVE-PLANT");
        hiddenItem.setBuCode("API");
        hiddenItem.setMatType("Raw Material");
        hiddenItem.setCode("RM-HIDDEN");
        hiddenItem.setName("Hidden Inactive Plant Item");
        hiddenItem.setBatch("BHID01");
        hiddenItem.setUnrestrictedQty(new java.math.BigDecimal("50"));
        hiddenItem.setUnitCost(new java.math.BigDecimal("100"));
        inventoryStore.put(999L, hiddenItem);

        InventoryService invService = new InventoryService(inventoryRepo, actionRepo, calcService, settingsService, currentUserService, masterLookup, auditService);
        ActionService actService = new ActionService(actionRepo, inventoryRepo, invService, calcService, settingsService, currentUserService, auditService);
        AnalyticsService analyticsService = new AnalyticsService(invService, actService, settingsService, plantRepo, buRepo, currentUserService);
        ExportService expService = new ExportService(invService, actService, analyticsService, settingsService, auditService);
        InventoryController invController = new InventoryController(invService, importService, expService);

        MockMvc invMvc = MockMvcBuilders.standaloneSetup(invController)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        // a) Unfiltered GET /api/inventory/category-summary returns 6 goods categories, dynamic total row, and hidden count
        invMvc.perform(get("/api/inventory/category-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categorySummaries.length()").value(6))
                .andExpect(jsonPath("$.categorySummaries[0].category").value("Raw Material"))
                .andExpect(jsonPath("$.categorySummaries[0].materialCount").value(2))
                .andExpect(jsonPath("$.categorySummaries[0].batchCount").value(2))
                .andExpect(jsonPath("$.categorySummaries[0].unrestrictedValue").value(130000.0))
                .andExpect(jsonPath("$.categorySummaries[0].totalValue").value(130000.0))
                .andExpect(jsonPath("$.categorySummaries[3].category").value("Finished Goods"))
                .andExpect(jsonPath("$.categorySummaries[3].materialCount").value(1))
                .andExpect(jsonPath("$.categorySummaries[3].batchCount").value(1))
                .andExpect(jsonPath("$.categorySummaries[3].totalValue").value(120000.0))
                .andExpect(jsonPath("$.overallTotals.totalMaterials").value(3))
                .andExpect(jsonPath("$.overallTotals.totalBatches").value(3))
                .andExpect(jsonPath("$.overallTotals.totalUnrestrictedValue").value(250000.0))
                .andExpect(jsonPath("$.overallTotals.totalInventoryValue").value(250000.0))
                .andExpect(jsonPath("$.totalRecordCount").value(3))
                .andExpect(jsonPath("$.visibleRecordCount").value(3))
                .andExpect(jsonPath("$.hiddenRecordCount").value(1))
                .andExpect(jsonPath("$.recordCountText").value("3 of 3 records · 1 hidden (inactive plant)"));

        // b) Combinable filters: search=MYCLAV + stockStatus=Unrestricted
        invMvc.perform(get("/api/inventory/category-summary")
                        .param("search", "MYCLAV")
                        .param("stockStatus", "Unrestricted"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibleRecordCount").value(2))
                .andExpect(jsonPath("$.totalRecordCount").value(3))
                .andExpect(jsonPath("$.hiddenRecordCount").value(1))
                .andExpect(jsonPath("$.recordCountText").value("2 of 3 records · 1 hidden (inactive plant)"))
                .andExpect(jsonPath("$.overallTotals.totalMaterials").value(2))
                .andExpect(jsonPath("$.overallTotals.totalBatches").value(2))
                .andExpect(jsonPath("$.overallTotals.totalInventoryValue").value(170000.0));

        // c) Category selection detail API with search=MYCLAV + category=Raw Material
        invMvc.perform(get("/api/inventory")
                        .param("category", "Raw Material")
                        .param("search", "MYCLAV"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].code").value("RM-101"))
                .andExpect(jsonPath("$[0].name").value("MYCLAV ACTIVE POWDER"));

        // d) Filtered CSV export via GET /api/inventory/export/csv?search=MYCLAV&category=Raw Material
        String csvContent = invMvc.perform(get("/api/inventory/export/csv")
                        .param("category", "Raw Material")
                        .param("search", "MYCLAV"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/csv")))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(csvContent).contains("BU,Plant,Category,Department,Sub-category,Code,Description,Batch");
        assertThat(csvContent).contains("RM-101,MYCLAV ACTIVE POWDER,BMYC01");
        assertThat(csvContent).doesNotContain("RM-102");
        assertThat(csvContent).doesNotContain("FG-103");
        assertThat(csvContent).doesNotContain("RM-HIDDEN");

        // e) Stock Status Summary API (/api/inventory/stock-status-summary)
        // Add a Quality & Blocked record to verify all 4 status cards, percentages, and 7-category breakdowns
        InventoryItem qcAndBlockedItem = new InventoryItem();
        qcAndBlockedItem.setId(500L);
        qcAndBlockedItem.setPlant("PITHAMPUR-API");
        qcAndBlockedItem.setBuCode("API");
        qcAndBlockedItem.setMatType("Intermediate");
        qcAndBlockedItem.setCode("INT-201");
        qcAndBlockedItem.setName("MYCLAV INTERMEDIATE GRANULES");
        qcAndBlockedItem.setBatch("BINT01");
        qcAndBlockedItem.setUnrestrictedQty(java.math.BigDecimal.ZERO);
        qcAndBlockedItem.setQualityQty(new java.math.BigDecimal("100"));
        qcAndBlockedItem.setBlockedQty(new java.math.BigDecimal("50"));
        qcAndBlockedItem.setUnitCost(new java.math.BigDecimal("1000"));
        inventoryStore.put(500L, qcAndBlockedItem);

        // Total active stock value is now:
        // Unrestricted: 50,000 + 80,000 + 120,000 = 250,000 (3 batches)
        // Quality: 100 * 1000 = 100,000 (1 batch)
        // Blocked: 50 * 1000 = 50,000 (1 batch)
        // Total value = 400,000 across 4 visible batches (+1 hidden inactive plant record = 5 DB records)
        // Percentages: Unrestricted = 62.5%, Quality = 25.0%, Blocked = 12.5%
        invMvc.perform(get("/api/inventory/stock-status-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalInventoryRecords").value(5))
                .andExpect(jsonPath("$.totalRecordCount").value(4))
                .andExpect(jsonPath("$.visibleRecordCount").value(4))
                .andExpect(jsonPath("$.hiddenRecordCount").value(1))
                .andExpect(jsonPath("$.inactivePlantRecordCount").value(1))
                .andExpect(jsonPath("$.recordCountText").value("4 of 4 records · 1 hidden (inactive plant)"))
                .andExpect(jsonPath("$.totalStockValue").value(400000.0))
                .andExpect(jsonPath("$.totalBatchCount").value(4))
                .andExpect(jsonPath("$.unrestrictedValue").value(250000.0))
                .andExpect(jsonPath("$.unrestrictedBatchCount").value(3))
                .andExpect(jsonPath("$.unrestrictedPercentage").value(62.5))
                .andExpect(jsonPath("$.qualityValue").value(100000.0))
                .andExpect(jsonPath("$.qualityBatchCount").value(1))
                .andExpect(jsonPath("$.qualityPercentage").value(25.0))
                .andExpect(jsonPath("$.blockedValue").value(50000.0))
                .andExpect(jsonPath("$.blockedBatchCount").value(1))
                .andExpect(jsonPath("$.blockedPercentage").value(12.5))
                .andExpect(jsonPath("$.cards.length()").value(4))
                .andExpect(jsonPath("$.categoryBreakdowns.length()").value(7))
                .andExpect(jsonPath("$.categoryBreakdowns[0].category").value("Raw Material"))
                .andExpect(jsonPath("$.categoryBreakdowns[0].unrestrictedValue").value(130000.0))
                .andExpect(jsonPath("$.categoryBreakdowns[0].totalValue").value(130000.0))
                .andExpect(jsonPath("$.categoryBreakdowns[1].category").value("Intermediate"))
                .andExpect(jsonPath("$.categoryBreakdowns[1].qualityValue").value(100000.0))
                .andExpect(jsonPath("$.categoryBreakdowns[1].blockedValue").value(50000.0))
                .andExpect(jsonPath("$.categoryBreakdowns[1].totalValue").value(150000.0));

        // f) Combinable filters on Stock Status Summary: category=Intermediate + stockStatus=Quality + search=MYCLAV
        invMvc.perform(get("/api/inventory/stock-status-summary")
                        .param("category", "Intermediate")
                        .param("stockStatus", "Quality")
                        .param("search", "MYCLAV"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibleRecordCount").value(1))
                .andExpect(jsonPath("$.totalRecordCount").value(4))
                .andExpect(jsonPath("$.hiddenRecordCount").value(1))
                .andExpect(jsonPath("$.totalStockValue").value(150000.0))
                .andExpect(jsonPath("$.qualityValue").value(100000.0))
                .andExpect(jsonPath("$.qualityBatchCount").value(1))
                .andExpect(jsonPath("$.blockedValue").value(50000.0))
                .andExpect(jsonPath("$.blockedBatchCount").value(1));

        // g) Inventory Aging Summary, Management Lens, Bucket Filtering, Paginated Details & Aged CSV Export
        // Set explicit receiptDate on qcAndBlockedItem so it is aged >365 days (e.g. 420 days old) and High Value (>= 500,000)
        qcAndBlockedItem.setReceiptDate(LocalDate.now().minusDays(420));
        qcAndBlockedItem.setUnitCost(new java.math.BigDecimal("4000")); // qty=150 * 4000 = 600,000 (>= 500,000 highValue threshold)

        // Add another aged record in 181-365 bucket (220 days old, Unrestricted, value = 200,000)
        InventoryItem aged181Item = new InventoryItem();
        aged181Item.setId(501L);
        aged181Item.setPlant("PITHAMPUR-API");
        aged181Item.setBuCode("API");
        aged181Item.setMatType("Raw Material");
        aged181Item.setCode("RM-202");
        aged181Item.setName("MYCLAV AGED EXCIPIENT");
        aged181Item.setBatch("BAGED220");
        aged181Item.setUnrestrictedQty(new java.math.BigDecimal("200"));
        aged181Item.setQualityQty(java.math.BigDecimal.ZERO);
        aged181Item.setBlockedQty(java.math.BigDecimal.ZERO);
        aged181Item.setUnitCost(new java.math.BigDecimal("1000"));
        aged181Item.setReceiptDate(LocalDate.now().minusDays(220));
        inventoryStore.put(501L, aged181Item);

        // Verify GET /api/inventory/aging-summary (default lens=All, defaultOver180=true for detail table)
        invMvc.perform(get("/api/inventory/aging-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.buckets.length()").value(5))
                .andExpect(jsonPath("$.buckets[0].bucket").value("0–30"))
                .andExpect(jsonPath("$.buckets[1].bucket").value("31–90"))
                .andExpect(jsonPath("$.buckets[2].bucket").value("91–180"))
                .andExpect(jsonPath("$.buckets[3].bucket").value("181–365"))
                .andExpect(jsonPath("$.buckets[4].bucket").value(">365"))
                .andExpect(jsonPath("$.categorySummaries").isNotEmpty())
                // Intermediate category has 1 aged >180 record (qcAndBlockedItem: value=600,000, restricted=600,000, highValueItemCount=1)
                .andExpect(jsonPath("$.categorySummaries[1].category").value("Intermediate"))
                .andExpect(jsonPath("$.categorySummaries[1].batchCount").value(1))
                .andExpect(jsonPath("$.categorySummaries[1].agedValue").value(600000.0))
                .andExpect(jsonPath("$.categorySummaries[1].restrictedValue").value(600000.0))
                .andExpect(jsonPath("$.categorySummaries[1].highValueItemCount").value(1))
                // Management detail table shows >180-day records by default, sorted oldest first (420d before 220d)
                .andExpect(jsonPath("$.detailPage.items[0].age").value(org.hamcrest.Matchers.greaterThanOrEqualTo(390)))
                .andExpect(jsonPath("$.detailPage.items[0].responsibleFunction").isNotEmpty())
                .andExpect(jsonPath("$.detailPage.items[0].requiredAction").isNotEmpty());

        // Verify Management Lens = HV (High-value + aged) and BR (Blocked/restricted + aged)
        invMvc.perform(get("/api/inventory/aging-summary").param("lens", "HV"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectedLens").value("HV"))
                .andExpect(jsonPath("$.managementDetailCount").value(1))
                .andExpect(jsonPath("$.detailPage.items[0].code").value("INT-201"));

        invMvc.perform(get("/api/inventory/aging-summary").param("lens", "BR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectedLens").value("BR"))
                .andExpect(jsonPath("$.managementDetailCount").value(1))
                .andExpect(jsonPath("$.detailPage.items[0].code").value("INT-201"));

        // Verify Chart click bucket filtering (bucket=181-365) and pagination on /api/inventory/aging/details
        invMvc.perform(get("/api/inventory/aging/details")
                        .param("bucket", "181-365")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.selectedBucket").value("181–365"))
                .andExpect(jsonPath("$.items[0].bucket").value("181–365"));

        // Verify Aged Inventory CSV export respecting lens + bucket + search filters
        String agingCsv = invMvc.perform(get("/api/inventory/aging/export/csv")
                        .param("lens", "BR")
                        .param("search", "MYCLAV"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/csv")))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(agingCsv).contains("Responsible Function,Required Action");
        assertThat(agingCsv).contains("INT-201");
        assertThat(agingCsv).doesNotContain("RM-202");
    }
}
