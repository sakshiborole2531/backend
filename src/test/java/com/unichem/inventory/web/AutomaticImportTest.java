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
import java.time.LocalTime;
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
    @Mock private DataQualityService dataQualityService;
    @Mock private SapImportScheduleRepository scheduleRepo;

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
    private final Map<Long, List<SapImportSchedule>> scheduleStore = new LinkedHashMap<>();
    private final Map<Long, SapImportSchedule> scheduleById = new LinkedHashMap<>();

    private long nextConfigId = 1L;
    private long nextHistoryId = 1L;
    private long nextInventoryId = 1L;
    private long nextScheduleId = 1L;

    @BeforeEach
    void setUp() {
        CalculationCache.clearGlobal();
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
        scheduleStore.clear();
        scheduleById.clear();
        nextConfigId = 1L;
        nextHistoryId = 1L;
        nextInventoryId = 1L;
        nextScheduleId = 1L;

        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        currentUserService = new CurrentUserService(userRepo, roleRepo, plantRepo);
        masterLookup = new MasterLookup(plantRepo, buRepo, mtypeRepo, mgroupRepo, slocRepo);
        calcService = new CalcService();
        importService = new ImportService(inventoryRepo, actionRepo, syncLogRepo, masterLookup,
                currentUserService, calcService, settingsService, snapshotService, auditService, dataQualityService);
        automaticImportService = new AutomaticImportService(
                configRepo, historyRepo, plantRepo, importService, currentUserService, auditService,
                null, tempDir.toString() + ";C:\\Inventory_Sap");
        automaticImportService.setScheduleRepo(scheduleRepo);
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
        lenient().when(configRepo.findByEnabledTrue()).thenAnswer(inv -> configStore.values().stream()
                .filter(AutomaticImportConfiguration::isEnabled)
                .map(this::cloneConfig)
                .toList());
        lenient().when(configRepo.claimLock(anyLong(), anyString(), any(OffsetDateTime.class), any(OffsetDateTime.class)))
                .thenAnswer(inv -> {
                    Long id = inv.getArgument(0);
                    OffsetDateTime now = inv.getArgument(2);
                    OffsetDateTime staleBefore = inv.getArgument(3);
                    AutomaticImportConfiguration c = configStore.get(id);
                    if (c == null) return 0;
                    if (c.getLockAcquiredAt() != null && c.getLockAcquiredAt().isAfter(staleBefore)) {
                        return 0;
                    }
                    c.setLockAcquiredAt(now);
                    c.setLockedBy(inv.getArgument(1));
                    c.setLastExecutionAt(now);
                    c.setLastImportStatus("RUNNING");
                    configStore.put(id, c);
                    return 1;
                });
        lenient().when(configRepo.save(any(AutomaticImportConfiguration.class))).thenAnswer(inv -> {
            AutomaticImportConfiguration c = inv.getArgument(0);
            if (c.getId() == null) c.setId(nextConfigId++);
            AutomaticImportConfiguration copy = cloneConfig(c);
            configStore.put(copy.getId(), copy);
            return cloneConfig(copy);
        });
        lenient().when(scheduleRepo.findBySchedulerConfigIdOrderByScheduleTimeAsc(anyLong())).thenAnswer(inv -> {
            Long configId = inv.getArgument(0);
            List<SapImportSchedule> rows = scheduleStore.getOrDefault(configId, List.of()).stream()
                    .map(this::cloneSchedule)
                    .toList();
            return new ArrayList<>(rows);
        });
        lenient().when(scheduleRepo.findById(anyLong())).thenAnswer(inv -> {
            Long id = inv.getArgument(0);
            return Optional.ofNullable(scheduleById.get(id)).map(this::cloneSchedule);
        });
        lenient().when(scheduleRepo.save(any(SapImportSchedule.class))).thenAnswer(inv -> {
            SapImportSchedule saved = inv.getArgument(0);
            if (saved.getId() == null) saved.setId(nextScheduleId++);
            SapImportSchedule copy = cloneSchedule(saved);
            scheduleById.put(copy.getId(), copy);
            List<SapImportSchedule> rows = scheduleStore.computeIfAbsent(copy.getSchedulerConfigId(), k -> new ArrayList<>());
            // Upsert semantics: an existing schedule row (same id) replaces the prior row instead of duplicating.
            Optional<SapImportSchedule> existing = rows.stream()
                    .filter(r -> Objects.equals(r.getId(), copy.getId()))
                    .findFirst();
            if (existing.isPresent()) rows.remove(existing.get());
            rows.add(copy);
            return copy;
        });
        lenient().doAnswer(inv -> {
            SapImportSchedule target = inv.getArgument(0);
            scheduleById.remove(target.getId());
            List<SapImportSchedule> rows = scheduleStore.get(target.getSchedulerConfigId());
            if (rows != null) rows.removeIf(r -> r.getId().equals(target.getId()));
            return target;
        }).when(scheduleRepo).delete(any(SapImportSchedule.class));
        lenient().doAnswer(inv -> {
            List<SapImportSchedule> rows = inv.getArgument(0);
            if (rows != null) {
                for (SapImportSchedule row : rows) {
                    scheduleById.remove(row.getId());
                }
                scheduleStore.clear();
            }
            return null;
        }).when(scheduleRepo).deleteAll(any());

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
        lenient().when(inventoryRepo.inventoryFingerprint()).thenAnswer(inv ->
                new Object[]{(long) inventoryStore.size(), java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)});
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
        c.setTimezone(s.getTimezone());
        c.setScheduledStartTime(s.getScheduledStartTime());
        c.setSkipUnchangedFile(s.isSkipUnchangedFile());
        c.setScopeBuCode(s.getScopeBuCode());
        c.setScopePlantName(s.getScopePlantName());
        c.setFirstExecutionAt(s.getFirstExecutionAt());
        c.setLastExecutionAt(s.getLastExecutionAt());
        c.setLastSuccessfulImportAt(s.getLastSuccessfulImportAt());
        c.setLastImportedFileModifiedAt(s.getLastImportedFileModifiedAt());
        c.setLastImportedFileSize(s.getLastImportedFileSize());
        c.setLastImportedFileSha256(s.getLastImportedFileSha256());
        c.setCurrentFilePresent(s.isCurrentFilePresent());
        c.setCurrentFilePath(s.getCurrentFilePath());
        c.setCurrentFileSha256(s.getCurrentFileSha256());
        c.setCurrentFileSize(s.getCurrentFileSize());
        c.setCurrentFileModifiedAt(s.getCurrentFileModifiedAt());
        c.setCurrentFileCreatedAt(s.getCurrentFileCreatedAt());
        c.setCurrentFileProcessedAt(s.getCurrentFileProcessedAt());
        c.setCurrentFileHistoryId(s.getCurrentFileHistoryId());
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

    private SapImportSchedule cloneSchedule(SapImportSchedule s) {
        SapImportSchedule copy = new SapImportSchedule();
        copy.setId(s.getId());
        copy.setSchedulerConfigId(s.getSchedulerConfigId());
        copy.setScheduleTime(s.getScheduleTime());
        copy.setEnabled(s.isEnabled());
        copy.setCreatedAt(s.getCreatedAt());
        copy.setUpdatedAt(s.getUpdatedAt());
        return copy;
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
                .andExpect(jsonPath("$.importMode").value("upsert"))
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
        SapImportSchedule enabledSchedule = new SapImportSchedule();
        enabledSchedule.setId(1L);
        enabledSchedule.setSchedulerConfigId(1L);
        enabledSchedule.setScheduleTime(LocalTime.parse("06:30"));
        enabledSchedule.setEnabled(true);
        scheduleStore.computeIfAbsent(1L, k -> new ArrayList<>()).add(enabledSchedule);
        scheduleById.put(1L, enabledSchedule);

        mockMvc.perform(post("/api/automatic-import/enable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.status").value("Waiting for Next Import"))
                .andExpect(jsonPath("$.statusCode").value("WAITING_FOR_NEXT_IMPORT"))
                .andExpect(jsonPath("$.importFrequencyHours").value(24))
                .andExpect(jsonPath("$.nextExecutionAt").isNotEmpty());

        AutomaticImportStatusDto enabledStatus = automaticImportService.getStatus(1L);
        // The earliest enabled dynamic schedule is honoured; the next run is within 24 hours.
        assertThat(enabledStatus.nextExecutionAt()).isAfter(before);
        assertThat(enabledStatus.nextExecutionAt()).isBefore(before.plusHours(24).plusMinutes(5));

        mockMvc.perform(post("/api/automatic-import/disable"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.status").value("Disabled"))
                .andExpect(jsonPath("$.statusCode").value("DISABLED"))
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
                .hasMessageContaining("Only .xlsx, .xls and .csv files are supported");
    }

    // 4. Import the first inventory file, then update an existing batch and add new batches on Day 2
    @Test
    @DisplayName("4. Import Day 1 Excel file, then update existing and add new records from Day 2")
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

        // Day 2: update the existing RM-101 batch and add two new batches at the same path
        writeSapExcelFile("SAP_Inventory.xlsx", List.of(
                sapRow("RM-101", "Lactose IP", "1710", "RM01", "ZRAW", "B001", "250", "62500", "2026-08-01", "2027-08-01"),
                sapRow("RM-303", "Methanol", "1720", "RM01", "ZRAW", "B003", "1000", "42000", "2026-08-15", "2027-08-15"),
                sapRow("FG-404", "Amlodipine", "1100", "FG01", "ZFIN", "B004", "300", "90000", "2026-09-01", "2027-09-01")
        ));
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(120)));

        // Execute Day 2 scheduled import
        ImportHistoryDto day2 = automaticImportService.runScheduled(1L);
        assertThat(day2.status()).isEqualTo("SUCCESS");
        assertThat(day2.importType()).isEqualTo("AUTOMATIC");
        assertThat(day2.updatedRecords()).isEqualTo(1);
        assertThat(day2.addedRecords()).isEqualTo(2);

        // Verify the existing batch was updated in place while Day 1's second batch is preserved
        assertThat(inventoryStore.values()).hasSize(4);
        assertThat(inventoryStore.values()).extracting(InventoryItem::getCode)
                .containsExactlyInAnyOrder("RM-101", "RM-303", "FG-201", "FG-404");
        InventoryItem updated = inventoryStore.values().stream()
                .filter(i -> "RM-101".equals(i.getCode()) && "B001".equals(i.getBatch()))
                .findFirst().orElseThrow();
        assertThat(updated.getUnrestrictedQty()).isEqualByComparingTo("250");
        assertThat(updated.getUnitCost()).isEqualByComparingTo("250");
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

        SapImportSchedule enabledSchedule = new SapImportSchedule();
        enabledSchedule.setId(1L);
        enabledSchedule.setSchedulerConfigId(1L);
        enabledSchedule.setScheduleTime(LocalTime.parse("06:30"));
        enabledSchedule.setEnabled(true);
        scheduleStore.computeIfAbsent(1L, k -> new ArrayList<>()).add(enabledSchedule);
        scheduleById.put(1L, enabledSchedule);

        // Simulate application restart
        automaticImportService.recoverSchedulesOnStartup();

        AutomaticImportStatusDto status = automaticImportService.getStatus(1L);
        assertThat(status.enabled()).isTrue();
        assertThat(status.nextExecutionAt()).isAfter(OffsetDateTime.now());
    }

    // 5b. Dynamic scheduler supports unlimited daily rows, updates, deletion and authoritative next run
    @Test
    @DisplayName("5b. Dynamic scheduler supports multiple schedules, updates, deletion and next run")
    void dynamicSchedulerSupportsMultipleSchedulesAndNextRun() {
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "SAP_Inventory.xlsx", null, 24, "UPSERT", true, true, null, null));

        SapImportSchedulerDto first = automaticImportService.addSchedule(1L, new SapImportScheduleRequest("06:30", true));
        SapImportSchedulerDto second = automaticImportService.addSchedule(1L, new SapImportScheduleRequest("14:45", true));
        SapImportSchedulerDto third = automaticImportService.addSchedule(1L, new SapImportScheduleRequest("22:00", false));
        assertThat(first.schedules()).hasSize(1);
        assertThat(second.schedules()).hasSize(2);
        assertThat(third.schedules()).hasSize(3);

        SapImportSchedulerDto updated = automaticImportService.updateSchedule(1L, first.schedules().get(0).id(), new SapImportScheduleRequest("07:00", true));
        assertThat(updated.schedules()).hasSize(3);
        assertThat(updated.schedules())
                .allSatisfy(s -> assertThat(s.time()).matches("^\\d{2}:\\d{2}$"));

        automaticImportService.deleteSchedule(1L, second.schedules().get(0).id());
        SapImportSchedulerDto remaining = automaticImportService.getScheduler(1L);
        assertThat(remaining.schedules()).hasSize(2);

        AutomaticImportStatusDto disabled = automaticImportService.disable(1L);
        assertThat(disabled.enabled()).isFalse();

        AutomaticImportStatusDto enabledStatusAfterDisable = automaticImportService.enable(1L);
        assertThat(enabledStatusAfterDisable.enabled()).isTrue();
        assertThat(enabledStatusAfterDisable.nextExecutionAt()).isNotNull();
    }

    // 5c. Physical file replacement: new version replaces the previous file on disk (same name), no duplicates
    @Test
    @DisplayName("5c. New Material_Inventory.xlsx replaces the old physical file and sync log records hashes")
    void physicalFileReplacementKeepsSingleCanonicalFileName() throws Exception {
        Path canonical = tempDir.resolve("Material_Inventory.xlsx");
        writeSapExcelFile("Material_Inventory.xlsx", List.of(
                sapRow("RM-701", "Old material", "1710", "RM01", "ZRAW", "B701", "100", "10000", "2026-06-01", "2027-06-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "Material_Inventory.xlsx", canonical.toString(), 24, "UPSERT", true, true, null, null));
        ImportHistoryDto first = automaticImportService.runNow(1L, true);
        assertThat(first.status()).isEqualTo("SUCCESS");
        assertThat(first.fileReplaced()).isFalse();
        assertThat(first.fileEvent()).isEqualTo("NEW_FILE");
        assertThat(first.eventStatus()).isEqualTo("IMPORT_SUCCESS");
        assertThat(first.errorMessage()).contains("NEW FILE DETECTED", "IMPORT SUCCESS").doesNotContain("OLD FILE REPLACED");
        String previousHash = first.fileHash();

        // New file arrives with the same canonical name (overwritten in place) and a browser duplicate is also present.
        Path duplicate = writeSapExcelFile("Material_Inventory (1).xlsx", List.of(
                sapRow("RM-702", "New material", "1710", "RM01", "ZRAW", "B702", "200", "20000", "2026-07-01", "2027-07-01")
        ));
        writeSapExcelFile("Material_Inventory.xlsx", List.of(
                sapRow("RM-702", "New material", "1710", "RM01", "ZRAW", "B702", "200", "20000", "2026-07-01", "2027-07-01")
        ));
        Files.setLastModifiedTime(canonical, FileTime.from(Instant.now().plusSeconds(300)));
        Files.setLastModifiedTime(duplicate, FileTime.from(Instant.now().plusSeconds(300)));

        ImportHistoryDto second = automaticImportService.runScheduled(1L);
        assertThat(second.status()).isEqualTo("SUCCESS");
        assertThat(second.fileName()).isEqualTo("Material_Inventory.xlsx");
        assertThat(second.fileReplaced()).isTrue();
        assertThat(second.fileEvent()).isEqualTo("REPLACED");
        assertThat(second.eventStatus()).isEqualTo("IMPORT_SUCCESS");
        assertThat(second.previousFileHash()).isEqualTo(previousHash);
        assertThat(second.newFileHash()).isNotEqualTo(previousHash);
        assertThat(second.errorMessage()).contains("NEW FILE DETECTED", "OLD FILE REPLACED", "IMPORT SUCCESS");
        assertThat(Files.exists(tempDir.resolve("Material_Inventory (1).xlsx"))).isFalse();
        assertThat(Files.exists(canonical)).isTrue();
        assertThat(inventoryStore.values()).extracting(InventoryItem::getCode)
                .containsExactlyInAnyOrder("RM-701", "RM-702");

        // Scenario A: the exact same physical file must return NO_CHANGE and must not append
        // another duplicate SKIPPED history row.
        int historyBeforeNoChange = historyStore.size();
        ImportHistoryDto third = automaticImportService.runScheduled(1L);
        assertThat(third.status()).isEqualTo("SKIPPED");
        assertThat(third.fileEvent()).isEqualTo("NO_CHANGE");
        assertThat(third.eventStatus()).isEqualTo("NO_CHANGE");
        assertThat(third.errorMessage()).isEqualTo("NO_CHANGE - File content/version already imported (same SHA-256 checksum).");
        assertThat(historyStore).hasSize(historyBeforeNoChange);
        assertThat(historyStore.values()).noneMatch(h -> "RUNNING".equals(h.getStatus()));

        // A forced manual run is still allowed to re-import the unchanged physical file.
        ImportHistoryDto forced = automaticImportService.runNow(1L, true);
        assertThat(forced.status()).isEqualTo("SUCCESS");
        assertThat(forced.fileEvent()).isEqualTo("NO_CHANGE");
        assertThat(forced.eventStatus()).isEqualTo("IMPORT_SUCCESS");
        assertThat(historyStore).hasSize(historyBeforeNoChange + 1);
    }

    // 5d. Full physical-file lifecycle: unchanged, deleted + re-added same hash, replaced, unstable
    @Test
    @DisplayName("5d. Physical file lifecycle detects NO_CHANGE, NEW_FILE after delete/re-add same hash, and REPLACED")
    void physicalFileLifecycleDetectsDeleteAndReintroduceSameHash() throws Exception {
        Path canonical = tempDir.resolve("Material_Inventory.xlsx");
        writeSapExcelFile("Material_Inventory.xlsx", List.of(
                sapRow("RM-711", "Lifecycle material", "1710", "RM01", "ZRAW", "B711", "100", "10000", "2026-06-01", "2027-06-01")
        ));
        automaticImportService.saveConfig(new AutomaticImportConfigRequest(
                1L, tempDir.toString(), "Material_Inventory.xlsx", canonical.toString(), 24, "UPSERT", true, true, null, null));

        ImportHistoryDto first = automaticImportService.runNow(1L, true);
        assertThat(first.status()).isEqualTo("SUCCESS");
        assertThat(first.fileEvent()).isEqualTo("NEW_FILE");
        assertThat(first.eventStatus()).isEqualTo("IMPORT_SUCCESS");
        byte[] originalBytes = Files.readAllBytes(canonical);
        String originalHash = first.fileHash();

        // Scenario B: the file is deleted, a run observes the absence, then the same bytes arrive again.
        Files.delete(canonical);
        ImportHistoryDto absent = automaticImportService.runNow(1L, false);
        assertThat(absent.status()).isEqualTo("SKIPPED");
        assertThat(absent.fileEvent()).isEqualTo("NONE");
        assertThat(absent.eventStatus()).isEqualTo("NONE");
        assertThat(configStore.get(1L).isCurrentFilePresent()).isFalse();

        Files.write(canonical, originalBytes);
        Files.setLastModifiedTime(canonical, FileTime.from(Instant.now().plusSeconds(30)));
        ImportHistoryDto reintroduced = automaticImportService.runNow(1L, false);
        assertThat(reintroduced.status()).isEqualTo("SUCCESS");
        assertThat(reintroduced.fileEvent()).isEqualTo("NEW_FILE");
        assertThat(reintroduced.eventStatus()).isEqualTo("IMPORT_SUCCESS");
        assertThat(reintroduced.fileHash()).isEqualTo(originalHash);
        assertThat(configStore.get(1L).isCurrentFilePresent()).isTrue();

        // Scenario A: the same physical file is now unchanged and must not add a SKIPPED history row.
        int historyBeforeNoChange = historyStore.size();
        ImportHistoryDto unchanged = automaticImportService.runNow(1L, false);
        assertThat(unchanged.status()).isEqualTo("SKIPPED");
        assertThat(unchanged.fileEvent()).isEqualTo("NO_CHANGE");
        assertThat(unchanged.eventStatus()).isEqualTo("NO_CHANGE");
        assertThat(unchanged.errorMessage()).isEqualTo("NO_CHANGE - File content/version already imported (same SHA-256 checksum).");
        assertThat(historyStore).hasSize(historyBeforeNoChange);

        // Scenario C: a different workbook is written over the canonical physical file.
        writeSapExcelFile("Material_Inventory.xlsx", List.of(
                sapRow("RM-712", "Replacement material", "1710", "RM01", "ZRAW", "B712", "250", "25000", "2026-07-01", "2027-07-01")
        ));
        Files.setLastModifiedTime(canonical, FileTime.from(Instant.now().plusSeconds(60)));
        ImportHistoryDto replaced = automaticImportService.runNow(1L, false);
        assertThat(replaced.status()).isEqualTo("SUCCESS");
        assertThat(replaced.fileEvent()).isEqualTo("REPLACED");
        assertThat(replaced.eventStatus()).isEqualTo("IMPORT_SUCCESS");
        assertThat(replaced.fileReplaced()).isTrue();
        assertThat(Files.exists(canonical)).isTrue();
        assertThat(Files.list(tempDir)
                .map(p -> p.getFileName().toString())
                .filter(n -> n.startsWith("Material_Inventory")))
                .containsExactly("Material_Inventory.xlsx");

        // Scenario D: an unstable/empty file is never imported.
        int historyBeforeUnstable = historyStore.size();
        Files.write(canonical, new byte[0]);
        assertThatThrownBy(() -> automaticImportService.runNow(1L, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");
        assertThat(historyStore).hasSize(historyBeforeUnstable);
        assertThat(configStore.get(1L).getLastImportStatus()).isEqualTo("FAILED");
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

        // The losing trigger must not overwrite the running instance's lock or write a failure.
        assertThat(configStore.get(1L).getLockedBy()).isEqualTo("other-instance");
        assertThat(historyStore.values()).noneMatch(h -> "FAILED".equals(h.getStatus()));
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
        assertThat(status.statusCode()).isEqualTo("FAILED");
        assertThat(status.status()).isEqualTo("Import Failed");
        assertThat(status.lastImportMessage()).contains("Validation failed");
        assertThat(historyStore.values()).anyMatch(h -> "FAILED".equals(h.getStatus()));
    }

    // 8. Verify authorized scope restrictions (automatic upsert only writes records within scope)
    @Test
    @DisplayName("8. Verify automatic upsert only writes inventory within the authorized plant scope and preserves other plants")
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

        // RM-NEW-API was added for PITHAMPUR-API, while the old Pithampur row and Baddi-1 row were preserved.
        assertThat(inventoryStore.values()).extracting(InventoryItem::getCode)
                .containsExactlyInAnyOrder("FG-BADDI-KEEP", "RM-OLD-API", "RM-NEW-API");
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
                .andExpect(jsonPath("$.status").value("Waiting for Next Import"))
                .andExpect(jsonPath("$.statusCode").value("WAITING_FOR_NEXT_IMPORT"))
                .andExpect(jsonPath("$.configuredFileName").value("SAP_Inventory.xlsx"))
                .andExpect(jsonPath("$.lastSuccessfulImportAt").isNotEmpty());

        mockMvc.perform(get("/api/automatic-import/history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].fileName").value("SAP_Inventory.xlsx"))
                .andExpect(jsonPath("$[0].importedAt").isNotEmpty());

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

    // 10b. Verify full-row import: 4-part identity, transparent skips, detailed result and failed-row metadata
    @Test
    @DisplayName("10b. Full-row import preserves valid source rows and reports row-level failures")
    void fullRowImportPreservesFourPartIdentityAndReportsFailures() throws Exception {
        MaterialTypeMap excludedType = new MaterialTypeMap();
        excludedType.setSapCode("ZNVM");
        excludedType.setDescription("Excluded packaging material");
        excludedType.setCategory("Exclude");
        excludedType.setActive(true);
        mtypeStore.put("ZNVM", excludedType);

        Path file = writeSapExcelFile("Full_Row_Import.xlsx", List.of(
                sapRow("MAT-1", "Same batch in RM01", "1710", "RM01", "ZRAW", "B1", "10", "1000", "2026-09-01", "2027-09-01"),
                sapRow("MAT-1", "Same batch in RM02", "1710", "RM02", "ZRAW", "B1", "20", "2000", "2026-09-01", "2027-09-01"),
                sapRow("MAT-2", "Master-excluded material", "1710", "RM01", "ZNVM", "", "5", "500", "", ""),
                sapRow("", "Missing material code", "1710", "RM01", "ZRAW", "B99", "1", "100", "2026-09-01", "2027-09-01")
        ));

        ImportResult result = importService.runBytes(Files.readAllBytes(file), file.getFileName().toString(),
                "AUTO", "upsert", null, true);

        assertThat(result.rowsRead()).isEqualTo(4);
        assertThat(result.processedRows()).isEqualTo(4);
        assertThat(result.totalRows()).isEqualTo(4);
        assertThat(result.ready()).isEqualTo(3);
        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        assertThat(result.duplicates()).isZero();
        assertThat(result.success()).isFalse();
        assertThat(result.fileName()).isEqualTo("Full_Row_Import.xlsx");
        assertThat(result.insertedRows()).isEqualTo(3);
        assertThat(result.importLog()).anyMatch(line -> line.contains("IMPORT START"));
        assertThat(result.importLog()).anyMatch(line -> line.contains("IMPORT COMPLETE"));

        assertThat(inventoryStore.values()).hasSize(3);
        assertThat(inventoryStore.values()).extracting(InventoryItem::getStorageLoc).contains("RM01", "RM02");
        assertThat(inventoryStore.values()).anyMatch(i -> "MAT-2".equals(i.getCode()) && "".equals(i.getBatch()));

        assertThat(result.rows()).anyMatch(r -> r.status().equals("Error")
                && r.rowNumber() == 5
                && "PITHAMPUR-API".equals(r.plant())
                && "B99".equals(r.batch())
                && r.reason() != null && r.reason().contains("Material code missing"));
        assertThat(result.rows()).anyMatch(r -> "MAT-2".equals(r.material())
                && r.warnings().stream().anyMatch(w -> w.contains("Exclude")));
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

        InventoryService invService = new InventoryService(inventoryRepo, actionRepo, calcService, settingsService, currentUserService, masterLookup, auditService, dataQualityService);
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

        InventoryService invService = new InventoryService(inventoryRepo, actionRepo, calcService, settingsService, currentUserService, masterLookup, auditService, dataQualityService);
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

        // h) Expiry Monitoring Summary, Shelf-Life Bands (ALL, EXPIRED, 0_30, 31_90, 91_180), Action Plan linkage & CSV Export
        // Configure explicit expiry dates relative to LocalDate.now() so remainingDays fall into each band:
        // 1) Already Expired (rsl = -10): qcAndBlockedItem (INT-201, value = 600,000, Retest)
        qcAndBlockedItem.setExpiryDate(LocalDate.now().minusDays(10));
        qcAndBlockedItem.setDateType("Retest");

        // 2) <= 30 Days Left (rsl = 15): RM-101 (id=1, value = 50,000, Expiry)
        InventoryItem rm101 = inventoryStore.values().stream().filter(i -> "RM-101".equals(i.getCode())).findFirst().orElseThrow();
        rm101.setExpiryDate(LocalDate.now().plusDays(15));
        rm101.setDateType("Expiry");

        // 3) 31-90 Days Left (rsl = 60): RM-102 (value = 80,000, Expiry)
        InventoryItem rm102 = inventoryStore.values().stream().filter(i -> "RM-102".equals(i.getCode())).findFirst().orElseThrow();
        rm102.setExpiryDate(LocalDate.now().plusDays(60));
        rm102.setDateType("Expiry");

        // 4) 91-180 Days Left (rsl = 120): FG-103 (value = 120,000, Expiry)
        InventoryItem fg103 = inventoryStore.values().stream().filter(i -> "FG-103".equals(i.getCode())).findFirst().orElseThrow();
        fg103.setExpiryDate(LocalDate.now().plusDays(120));
        fg103.setDateType("Expiry");

        // 5) > 180 Days Left (rsl = 250): aged181Item (RM-202, value = 200,000 - outside <= 180 window)
        aged181Item.setExpiryDate(LocalDate.now().plusDays(250));

        // Attach an open ActionItem to RM-101 so 1 of the 4 expiring items has an action plan, and 3 are "Without action plan"
        actionStore.clear();
        ActionItem openAct = new ActionItem();
        openAct.setId("ACT-0901");
        openAct.setItemKey(rm101.itemKey());
        openAct.setBuCode(rm101.getBuCode());
        openAct.setPlant(rm101.getPlant());
        openAct.setCode(rm101.getCode());
        openAct.setName(rm101.getName());
        openAct.setBatch(rm101.getBatch());
        openAct.setMatType(rm101.getMatType());
        openAct.setPlan("Consume in next campaign");
        openAct.setFunctionName("Production");
        openAct.setPerson("A. Sharma");
        openAct.setTargetDate(LocalDate.now().plusDays(10));
        openAct.setStage("Owned");
        openAct.setPriority("P1");
        actionStore.put(openAct.getId(), openAct);
        lenient().when(actionRepo.findAll()).thenAnswer(inv -> new ArrayList<>(actionStore.values()));

        // Total expiry <= 180 days: 4 batches (INT-201: 600k, RM-101: 50k, RM-102: 80k, FG-103: 120k) = 850,000
        // Without action plan: 3 batches (INT-201, RM-102, FG-103) = 800,000
        invMvc.perform(get("/api/inventory/expiry-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRecordCount").value(5))
                .andExpect(jsonPath("$.visibleRecordCount").value(5))
                .andExpect(jsonPath("$.hiddenRecordCount").value(1))
                .andExpect(jsonPath("$.recordCountText").value("5 of 5 records · 1 hidden (inactive plant)"))
                .andExpect(jsonPath("$.monitoringBatchCount").value(4))
                .andExpect(jsonPath("$.monitoringTotalValue").value(850000.0))
                .andExpect(jsonPath("$.totalExpiry180.count").value(4))
                .andExpect(jsonPath("$.totalExpiry180.value").value(850000.0))
                .andExpect(jsonPath("$.alreadyExpired.count").value(1))
                .andExpect(jsonPath("$.alreadyExpired.value").value(600000.0))
                .andExpect(jsonPath("$.within30Days.count").value(1))
                .andExpect(jsonPath("$.within30Days.value").value(50000.0))
                .andExpect(jsonPath("$.within31To90Days.count").value(1))
                .andExpect(jsonPath("$.within31To90Days.value").value(80000.0))
                .andExpect(jsonPath("$.within91To180Days.count").value(1))
                .andExpect(jsonPath("$.within91To180Days.value").value(120000.0))
                .andExpect(jsonPath("$.withoutActionPlan.count").value(3))
                .andExpect(jsonPath("$.withoutActionPlan.value").value(800000.0))
                // First item in monitoringPage is the most urgent (Already Expired INT-201, rsl = -10, Retest)
                .andExpect(jsonPath("$.monitoringPage.items[0].materialCode").value("INT-201"))
                .andExpect(jsonPath("$.monitoringPage.items[0].monitoringDateType").value("Retest"))
                .andExpect(jsonPath("$.monitoringPage.items[0].remainingDays").value(-10))
                .andExpect(jsonPath("$.monitoringPage.items[0].hasActionPlan").value(false))
                // Second item is RM-101 (rsl = 15, has open Action Plan)
                .andExpect(jsonPath("$.monitoringPage.items[1].materialCode").value("RM-101"))
                .andExpect(jsonPath("$.monitoringPage.items[1].hasActionPlan").value(true))
                .andExpect(jsonPath("$.monitoringPage.items[1].actionPlan").value("Consume in next campaign"))
                .andExpect(jsonPath("$.monitoringPage.items[1].responsible").value("Production · A. Sharma"));

        // Test Shelf-Life Band filter (0_30) + Search filter (MYCLAV) on /api/inventory/expiry/details
        int expectedRm101Days = (int) java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), rm101.getExpiryDate());
        invMvc.perform(get("/api/inventory/expiry/details")
                        .param("shelfLifeBand", "0_30")
                        .param("search", "MYCLAV")
                        .param("page", "0")
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalValue").value(50000.0))
                .andExpect(jsonPath("$.items[0].materialCode").value("RM-101"))
                .andExpect(jsonPath("$.items[0].remainingDays").value(expectedRm101Days));

        // Test Expiry Monitoring CSV Export respecting Shelf-Life Band + Search filters
        String expiryCsv = invMvc.perform(get("/api/inventory/expiry/export/csv")
                        .param("band", "0_30")
                        .param("search", "MYCLAV"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/csv")))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(expiryCsv).contains("Monitoring Date (SLED/BBD),Monitoring Date Type,Remaining Days,Shelf-Life Band,Stock Status,Action Plan,Responsible,Target Completion");
        assertThat(expiryCsv).contains("RM-101");
        assertThat(expiryCsv).contains("Consume in next campaign");
        assertThat(expiryCsv).doesNotContain("INT-201");
        assertThat(expiryCsv).doesNotContain("FG-103");

        // i) Consumables Module API (/api/inventory/consumables-summary, /api/inventory/consumables/items, /api/inventory/consumables/export/csv)
        // Seed 3 consumable items across Engineering and QC:
        // 1) Engineering - High Value Class A, Non-Moving (age = 400d, no issue -> Non-Moving, value = 600,000)
        InventoryItem consEng1 = new InventoryItem();
        consEng1.setId(601L);
        consEng1.setPlant("PITHAMPUR-API");
        consEng1.setBuCode("API");
        consEng1.setMatType("Consumable");
        consEng1.setDepartment("Engineering");
        consEng1.setSubCategory("Mechanical Spares");
        consEng1.setCode("CON-301");
        consEng1.setName("REACTOR MECHANICAL SEAL");
        consEng1.setBatch("BCON301");
        consEng1.setUom("NOS");
        consEng1.setUnrestrictedQty(new java.math.BigDecimal("2"));
        consEng1.setQualityQty(java.math.BigDecimal.ZERO);
        consEng1.setBlockedQty(java.math.BigDecimal.ZERO);
        consEng1.setUnitCost(new java.math.BigDecimal("300000"));
        consEng1.setReceiptDate(LocalDate.now().minusDays(400));
        consEng1.setLastIssueDate(null); // no issue -> idle = 400 > 180 -> Non-Moving
        inventoryStore.put(601L, consEng1);

        // 2) Engineering - Class B, Long Lying (age = 380d, last issue = 30d ago -> movement = Normal, age > 365 -> Long Lying, value = 180,000)
        InventoryItem consEng2 = new InventoryItem();
        consEng2.setId(602L);
        consEng2.setPlant("PITHAMPUR-API");
        consEng2.setBuCode("API");
        consEng2.setMatType("Consumable");
        consEng2.setDepartment("Engineering");
        consEng2.setSubCategory("Electrical");
        consEng2.setCode("CON-302");
        consEng2.setName("VFD DRIVE MODULE");
        consEng2.setBatch("BCON302");
        consEng2.setUom("NOS");
        consEng2.setUnrestrictedQty(new java.math.BigDecimal("3"));
        consEng2.setQualityQty(java.math.BigDecimal.ZERO);
        consEng2.setBlockedQty(java.math.BigDecimal.ZERO);
        consEng2.setUnitCost(new java.math.BigDecimal("60000"));
        consEng2.setReceiptDate(LocalDate.now().minusDays(380));
        consEng2.setLastIssueDate(LocalDate.now().minusDays(30));
        inventoryStore.put(602L, consEng2);

        // 3) QC - Class C, Normal (age = 40d, last issue = 10d ago -> Normal, value = 20,000)
        InventoryItem consQc1 = new InventoryItem();
        consQc1.setId(603L);
        consQc1.setPlant("PITHAMPUR-API");
        consQc1.setBuCode("API");
        consQc1.setMatType("Consumable");
        consQc1.setDepartment("QC");
        consQc1.setSubCategory("HPLC Columns");
        consQc1.setCode("CON-303");
        consQc1.setName("HPLC C18 COLUMN");
        consQc1.setBatch("BCON303");
        consQc1.setUom("NOS");
        consQc1.setUnrestrictedQty(new java.math.BigDecimal("1"));
        consQc1.setQualityQty(java.math.BigDecimal.ZERO);
        consQc1.setBlockedQty(java.math.BigDecimal.ZERO);
        consQc1.setUnitCost(new java.math.BigDecimal("20000"));
        consQc1.setReceiptDate(LocalDate.now().minusDays(40));
        consQc1.setLastIssueDate(LocalDate.now().minusDays(10));
        inventoryStore.put(603L, consQc1);

        // Total Consumables: 3 items, total value = 800,000
        // Engineering: 2 items, value = 780,000, agingOver90 = 780,000, agingOver180 = 780,000, longLyingOver365 = 780,000, nonMovingItemCount = 1
        // QC: 1 item, value = 20,000
        // ABC across all 3: CON-301 (600k / 800k: before=0 -> 'A'), CON-302 (180k: before=600k/800k=0.75 < 0.90 -> 'B'), CON-303 (20k: before=780k/800k=0.975 -> 'C')
        invMvc.perform(get("/api/inventory/consumables-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRecordCount").value(8))
                .andExpect(jsonPath("$.visibleRecordCount").value(8))
                .andExpect(jsonPath("$.hiddenRecordCount").value(1))
                .andExpect(jsonPath("$.totalConsumableItems").value(3))
                .andExpect(jsonPath("$.totalConsumableValue").value(800000.0))
                .andExpect(jsonPath("$.allDepartments.itemCount").value(3))
                .andExpect(jsonPath("$.allDepartments.stockValue").value(800000.0))
                .andExpect(jsonPath("$.departmentSummaries.length()").value(5))
                // Engineering is index 1 in DEPTS ("Production", "Engineering", "QC", "EHS", "Other")
                .andExpect(jsonPath("$.departmentSummaries[1].department").value("Engineering"))
                .andExpect(jsonPath("$.departmentSummaries[1].itemCount").value(2))
                .andExpect(jsonPath("$.departmentSummaries[1].stockValue").value(780000.0))
                .andExpect(jsonPath("$.departmentSummaries[1].agingOver90Value").value(780000.0))
                .andExpect(jsonPath("$.departmentSummaries[1].agingOver180Value").value(780000.0))
                .andExpect(jsonPath("$.departmentSummaries[1].longLyingOver365Value").value(780000.0))
                .andExpect(jsonPath("$.departmentSummaries[1].nonMovingItemCount").value(1))
                // KPI summary verification
                .andExpect(jsonPath("$.kpiSummary.itemCount").value(3))
                .andExpect(jsonPath("$.kpiSummary.stockValue").value(800000.0))
                .andExpect(jsonPath("$.kpiSummary.highValueCount").value(1))
                .andExpect(jsonPath("$.kpiSummary.highValueValue").value(600000.0))
                .andExpect(jsonPath("$.kpiSummary.classACount").value(1))
                .andExpect(jsonPath("$.kpiSummary.idleHighCostCount").value(1))
                .andExpect(jsonPath("$.kpiSummary.idleHighCostValue").value(600000.0))
                // Item page sorted by inventory age oldest first (400d -> 380d -> 40d)
                .andExpect(jsonPath("$.itemPage.content.length()").value(3))
                .andExpect(jsonPath("$.itemPage.content[0].materialCode").value("CON-301"))
                .andExpect(jsonPath("$.itemPage.content[0].abcClass").value("A"))
                .andExpect(jsonPath("$.itemPage.content[0].status").value("Non-Moving"))
                .andExpect(jsonPath("$.itemPage.content[1].materialCode").value("CON-302"))
                .andExpect(jsonPath("$.itemPage.content[1].abcClass").value("B"))
                .andExpect(jsonPath("$.itemPage.content[1].status").value("Long Lying"))
                .andExpect(jsonPath("$.itemPage.content[1].daysSinceIssue").value(30))
                .andExpect(jsonPath("$.itemPage.content[2].materialCode").value("CON-303"))
                .andExpect(jsonPath("$.itemPage.content[2].abcClass").value("C"))
                .andExpect(jsonPath("$.itemPage.content[2].status").value("Normal"));

        // Verify minv in ₹ thousand (minv=50 -> ₹50,000 excludes CON-303 which is ₹20,000) + dept=Engineering
        invMvc.perform(get("/api/inventory/consumables/items")
                        .param("dept", "Engineering")
                        .param("minv", "50")
                        .param("sort", "value_asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                // Sorted by stock value low-to-high: CON-302 (180k) before CON-301 (600k)
                .andExpect(jsonPath("$.content[0].materialCode").value("CON-302"))
                .andExpect(jsonPath("$.content[1].materialCode").value("CON-301"));

        // Verify Consumables CSV export respecting ABC Class + Department filters
        String consCsv = invMvc.perform(get("/api/inventory/consumables/export/csv")
                        .param("dept", "Engineering")
                        .param("abc", "A"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/csv")))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(consCsv).contains("Item Description,Material Code,Department,Sub-category,Storage Loc,Batch/Lot,UOM,Current Stock");
        assertThat(consCsv).contains("CON-301");
        assertThat(consCsv).doesNotContain("CON-302");
        assertThat(consCsv).doesNotContain("CON-303");

        // j) Identification & Prioritization API (/api/reports/identification-prioritization, /api/reports/priority-exceptions, /api/reports/fifo-fefo)
        // Add a second batch of RM-101 at PITHAMPUR-API with a LATER expiry date (plusDays(90)) that was issued AFTER RM-101's receiptDate,
        // causing RM-101 (earlier expiry = plusDays(15), no issue) to be a FEFO exception ("FAIL"), while the newer batch is "OK".
        rm101.setReceiptDate(LocalDate.now().minusDays(60));
        rm101.setLastIssueDate(null);

        InventoryItem rm101LaterBatch = new InventoryItem();
        rm101LaterBatch.setId(701L);
        rm101LaterBatch.setPlant("PITHAMPUR-API");
        rm101LaterBatch.setBuCode("API");
        rm101LaterBatch.setMatType("Raw Material");
        rm101LaterBatch.setCode("RM-101"); // same material + plant as rm101
        rm101LaterBatch.setName("MYCLAV ACTIVE POWDER");
        rm101LaterBatch.setBatch("BMYC01-LATER");
        rm101LaterBatch.setUom("KG");
        rm101LaterBatch.setUnrestrictedQty(new java.math.BigDecimal("100"));
        rm101LaterBatch.setQualityQty(java.math.BigDecimal.ZERO);
        rm101LaterBatch.setBlockedQty(java.math.BigDecimal.ZERO);
        rm101LaterBatch.setUnitCost(new java.math.BigDecimal("500"));
        rm101LaterBatch.setReceiptDate(LocalDate.now().minusDays(30));
        rm101LaterBatch.setExpiryDate(LocalDate.now().plusDays(90)); // expires later than rm101 (plusDays(15))
        rm101LaterBatch.setLastIssueDate(LocalDate.now().minusDays(5)); // issued after rm101 receiptDate -> violates FEFO on rm101!
        inventoryStore.put(701L, rm101LaterBatch);

        ReportService repService = new ReportService(invService, actService, settingsService, snapshotService, buRepo, plantRepo, currentUserService, auditService);
        ReportController repController = new ReportController(analyticsService, snapshotService, expService, currentUserService, auditService, repService);
        MockMvc repMvc = MockMvcBuilders.standaloneSetup(repController)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        // 1) Consolidated GET /api/reports/identification-prioritization
        repMvc.perform(get("/api/reports/identification-prioritization")
                        .param("page", "0")
                        .param("size", "5"))
                .andExpect(status().isOk())
                // 7 Key Alerts & Exceptions
                .andExpect(jsonPath("$.alerts.length()").value(7))
                .andExpect(jsonPath("$.alerts[0].alertType").value("EXPIRED_30"))
                .andExpect(jsonPath("$.alerts[0].priority").value("CRITICAL"))
                .andExpect(jsonPath("$.alerts[0].count").value(2)) // INT-201 (-10d) and RM-101 (+15d)
                .andExpect(jsonPath("$.alerts[1].alertType").value("BLOCKED"))
                .andExpect(jsonPath("$.alerts[1].count").value(1)) // INT-201
                .andExpect(jsonPath("$.alerts[2].alertType").value("HIGH_VALUE_AGED"))
                .andExpect(jsonPath("$.alerts[3].alertType").value("BLOCKED_RESTRICTED_AGED"))
                .andExpect(jsonPath("$.alerts[4].alertType").value("AGED_OVER_180"))
                .andExpect(jsonPath("$.alerts[5].alertType").value("IDLE_CONSUMABLES"))
                .andExpect(jsonPath("$.alerts[5].count").value(2)) // CON-301 (Non-Moving) and CON-302 (Long Lying)
                .andExpect(jsonPath("$.alerts[6].alertType").value("FIFO_FEFO"))
                .andExpect(jsonPath("$.alerts[6].count").value(1)) // RM-101 batch BMYC01
                // Priority Summary (P1, P2, P3)
                .andExpect(jsonPath("$.prioritySummary.length()").value(3))
                .andExpect(jsonPath("$.prioritySummary[0].priority").value("P1"))
                .andExpect(jsonPath("$.prioritySummary[0].count").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)))
                // Ranked Priority Exceptions (top item is INT-201 with Expired + Blocked + QH + NM + AGED -> 5 real flags -> Expired +4)
                .andExpect(jsonPath("$.priorityExceptions.content[0].materialCode").value("INT-201"))
                .andExpect(jsonPath("$.priorityExceptions.content[0].priority").value("P1"))
                .andExpect(jsonPath("$.priorityExceptions.content[0].exceptionType").value("Expired"))
                .andExpect(jsonPath("$.priorityExceptions.content[0].exceptionCount").value(org.hamcrest.Matchers.greaterThanOrEqualTo(3)))
                .andExpect(jsonPath("$.priorityExceptions.content[0].owner").value(org.hamcrest.Matchers.nullValue()))
                // FIFO / FEFO Compliance (1 FAIL [RM-101 BMYC01], 1 OK [RM-101 BMYC01-LATER], rest NA -> 1/2 = 50.0%)
                .andExpect(jsonPath("$.fifoFefoCompliance.compliantCount").value(1))
                .andExpect(jsonPath("$.fifoFefoCompliance.exceptionCount").value(1))
                .andExpect(jsonPath("$.fifoFefoCompliance.totalApplicableCount").value(2))
                .andExpect(jsonPath("$.fifoFefoCompliance.compliancePercentage").value(50.0));

        // 2) Verify Owner linkage on Priority Exceptions for RM-101 (assigned to "Production · A. Sharma" in step h)
        repMvc.perform(get("/api/reports/priority-exceptions")
                        .param("search", "RM-101")
                        .param("alertType", "EXPIRED_30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].materialCode").value("RM-101"))
                .andExpect(jsonPath("$.content[0].batch").value("BMYC01"))
                .andExpect(jsonPath("$.content[0].owned").value(true))
                .andExpect(jsonPath("$.content[0].owner").value("Production · A. Sharma"));

        // k) Ownership -> Action -> Closure Dashboard API (/api/ownership-action-closure/dashboard & /api/reports/ownership-action-closure)
        ActionController actController = new ActionController(actService, expService, analyticsService);
        MockMvc actMvc = MockMvcBuilders.standaloneSetup(actController)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        // 1) Empty actions state returns empty arrays (no fake/demo records) and closureRate = 0
        actionStore.clear();
        actMvc.perform(get("/api/ownership-action-closure/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.owned").value(0))
                .andExpect(jsonPath("$.summary.inAction").value(0))
                .andExpect(jsonPath("$.summary.overdueEscalated").value(0))
                .andExpect(jsonPath("$.summary.closedThisMonth").value(0))
                .andExpect(jsonPath("$.summary.closureRate").value(0.0))
                .andExpect(jsonPath("$.ownershipByFunction").isEmpty())
                .andExpect(jsonPath("$.upcomingActions").isEmpty());

        // 2) Seed 4 actions across stages & due dates:
        //    - ACT-1001: Owned, targetDate = today + 5 days (Due <=7d, On track / Due <7d), function = Production
        ActionItem a1 = new ActionItem();
        a1.setId("ACT-1001");
        a1.setItemKey(rm101.itemKey());
        a1.setBuCode("API");
        a1.setPlant("PITHAMPUR-API");
        a1.setCode("RM-101");
        a1.setName("MYCLAV ACTIVE POWDER");
        a1.setBatch("BMYC01");
        a1.setActionType("Priority consumption");
        a1.setPlan("Consume in next campaign");
        a1.setPriority("P1");
        a1.setFunctionName("Production");
        a1.setPerson("A. Sharma");
        a1.setStage("Owned");
        a1.setTargetDate(LocalDate.now().plusDays(5));
        actionStore.put(a1.getId(), a1);

        //    - ACT-1002: In Action, targetDate = today - 5 days (Overdue -> L1 · Function Head), function = QC
        ActionItem a2 = new ActionItem();
        a2.setId("ACT-1002");
        a2.setItemKey(qcAndBlockedItem.itemKey());
        a2.setBuCode("API");
        a2.setPlant("PITHAMPUR-API");
        a2.setCode("INT-201");
        a2.setName("MYCLAV INTERMEDIATE GRANULES");
        a2.setBatch("BINT01");
        a2.setActionType("Expiry/retest review");
        a2.setPlan("Retest batch BINT01");
        a2.setPriority("P1");
        a2.setFunctionName("QC");
        a2.setPerson("Dr. Nair");
        a2.setStage("In Action");
        a2.setTargetDate(LocalDate.now().minusDays(5));
        actionStore.put(a2.getId(), a2);

        //    - ACT-1003: In Action, targetDate = today - 20 days (>14 days overdue -> L2 · Plant Head), function = Engineering
        ActionItem a3 = new ActionItem();
        a3.setId("ACT-1003");
        a3.setItemKey(consEng1.itemKey());
        a3.setBuCode("API");
        a3.setPlant("PITHAMPUR-API");
        a3.setCode("CON-301");
        a3.setName("REACTOR MECHANICAL SEAL");
        a3.setBatch("BCON301");
        a3.setActionType("Engineering consumption planning");
        a3.setPlan("Use seal during overhaul");
        a3.setPriority("P2");
        a3.setFunctionName("Engineering");
        a3.setPerson("R. Kulkarni");
        a3.setStage("In Action");
        a3.setTargetDate(LocalDate.now().minusDays(20));
        actionStore.put(a3.getId(), a3);

        //    - ACT-1004: Closed this month (closedDate = today), function = Production
        ActionItem a4 = new ActionItem();
        a4.setId("ACT-1004");
        a4.setItemKey(fg103.itemKey());
        a4.setBuCode("Formulation");
        a4.setPlant("Baddi-1");
        a4.setCode("FG-103");
        a4.setName("MYCLAV 625 TABLETS");
        a4.setBatch("BMYC02");
        a4.setActionType("Priority consumption");
        a4.setPlan("Dispatched to depot");
        a4.setPriority("P2");
        a4.setFunctionName("Production");
        a4.setPerson("S. Verma");
        a4.setStage("Closed");
        a4.setTargetDate(LocalDate.now().minusDays(2));
        a4.setClosedDate(LocalDate.now());
        a4.setClosure("Consumed — Dispatched");
        actionStore.put(a4.getId(), a4);

        // Verify GET /api/ownership-action-closure/dashboard:
        // Total actions = 4 (1 Closed, 3 Open: 1 Owned, 2 In Action, 2 Overdue [ACT-1003 -20d, ACT-1002 -5d])
        // Closure rate = 1 / 4 * 100 = 25.0%
        // Upcoming actions sorted by targetDate ASC: ACT-1003 (-20d, L2 · Plant Head), ACT-1002 (-5d, L1 · Function Head), ACT-1001 (+5d, Due <=7d)
        actMvc.perform(get("/api/ownership-action-closure/dashboard"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.owned").value(1))
                .andExpect(jsonPath("$.summary.inAction").value(2))
                .andExpect(jsonPath("$.summary.overdueEscalated").value(2))
                .andExpect(jsonPath("$.summary.closedThisMonth").value(1))
                .andExpect(jsonPath("$.summary.closureRate").value(25.0))
                .andExpect(jsonPath("$.ownershipByFunction.length()").value(3))
                // Alphabetical functions: Engineering, Production, QC
                .andExpect(jsonPath("$.ownershipByFunction[0].function").value("Engineering"))
                .andExpect(jsonPath("$.ownershipByFunction[0].open").value(1))
                .andExpect(jsonPath("$.ownershipByFunction[0].overdue").value(1))
                .andExpect(jsonPath("$.ownershipByFunction[0].load").value(1))
                .andExpect(jsonPath("$.ownershipByFunction[1].function").value("Production"))
                .andExpect(jsonPath("$.ownershipByFunction[1].open").value(1))
                .andExpect(jsonPath("$.ownershipByFunction[1].closed").value(1))
                .andExpect(jsonPath("$.upcomingActions.length()").value(3))
                .andExpect(jsonPath("$.upcomingActions[0].id").value("ACT-1003"))
                .andExpect(jsonPath("$.upcomingActions[0].escalatedToPlantHead").value(true))
                .andExpect(jsonPath("$.upcomingActions[0].escalation").value("L2 \u00B7 Plant Head"))
                .andExpect(jsonPath("$.upcomingActions[0].status").value("Escalated"))
                .andExpect(jsonPath("$.upcomingActions[1].id").value("ACT-1002"))
                .andExpect(jsonPath("$.upcomingActions[1].overdue").value(true))
                .andExpect(jsonPath("$.upcomingActions[1].escalation").value("L1 \u00B7 Function Head"))
                .andExpect(jsonPath("$.upcomingActions[1].status").value("Overdue"))
                .andExpect(jsonPath("$.upcomingActions[2].id").value("ACT-1001"))
                .andExpect(jsonPath("$.upcomingActions[2].overdue").value(false))
                .andExpect(jsonPath("$.upcomingActions[2].escalation").value("Due \u22647d"))
                .andExpect(jsonPath("$.upcomingActions[2].status").value("Due <7d"));

        // l) Business Unit-wise Comparison API (/api/dashboard/business-unit-comparison & /api/reports/business-unit-comparison) + businessUnitId drill-down
        BusinessUnitController buController = new BusinessUnitController(
                new MasterService(buRepo, plantRepo, slocRepo, mtypeRepo, mgroupRepo, null, null, null, null, currentUserService, null, auditService),
                settingsService,
                analyticsService
        );
        MockMvc buMvc = MockMvcBuilders.standaloneSetup(buController)
                .setControllerAdvice(new ApiExceptionHandler())
                .build();

        // Check /api/dashboard/business-unit-comparison returns dynamic BU rows (API, Formulation) + Total row summing to 100%
        buMvc.perform(get("/api/dashboard/business-unit-comparison"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.businessUnits.length()").value(2))
                .andExpect(jsonPath("$.businessUnits[0].businessUnitCode").value("API"))
                .andExpect(jsonPath("$.businessUnits[0].businessUnitId").value(1))
                .andExpect(jsonPath("$.businessUnits[0].openActions").value(3))
                .andExpect(jsonPath("$.businessUnits[0].overdueActions").value(2))
                .andExpect(jsonPath("$.businessUnits[0].consumablesValue").value(800000.0))
                .andExpect(jsonPath("$.businessUnits[1].businessUnitCode").value("Formulation"))
                .andExpect(jsonPath("$.businessUnits[1].businessUnitId").value(2))
                .andExpect(jsonPath("$.businessUnits[1].totalValue").value(120000.0))
                .andExpect(jsonPath("$.total.share").value(100.0))
                .andExpect(jsonPath("$.total.openActions").value(3))
                .andExpect(jsonPath("$.total.overdueActions").value(2))
                .andExpect(jsonPath("$.total.consumablesValue").value(800000.0));

        // Verify /api/reports/business-unit-comparison alias matches
        repMvc.perform(get("/api/reports/business-unit-comparison"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.businessUnits.length()").value(2))
                .andExpect(jsonPath("$.total.share").value(100.0));

        // Verify Business Unit drill-down via GET /api/inventory?businessUnitId=2 (Formulation -> only FG-103)
        invMvc.perform(get("/api/inventory").param("businessUnitId", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].bu").value("Formulation"))
                .andExpect(jsonPath("$[0].code").value("FG-103"));
    }
}
