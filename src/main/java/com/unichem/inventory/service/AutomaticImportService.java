package com.unichem.inventory.service;

import com.unichem.inventory.domain.AutomaticImportConfiguration;
import com.unichem.inventory.domain.ImportHistory;
import com.unichem.inventory.domain.Plant;
import com.unichem.inventory.domain.SapImportSchedule;
import com.unichem.inventory.dto.Dtos.*;
import com.unichem.inventory.repo.AutomaticImportConfigurationRepository;
import com.unichem.inventory.repo.ImportHistoryRepository;
import com.unichem.inventory.repo.PlantRepository;
import com.unichem.inventory.repo.SapImportScheduleRepository;
import com.unichem.inventory.web.NotFoundException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Automatic Daily SAP Inventory Import Service.
 * Manages persistent schedule configuration, file-system validation and lock/write-stability checks,
 * dynamic 24-hour scheduling with restart recovery, database/in-process concurrency locking,
 * and execution history tracking while delegating SAP parsing/validation/replacement to ImportService.
 */
@Service
@Slf4j
public class AutomaticImportService {
    public static final String DEFAULT_FOLDER = "C:\\Inventory_Sap";
    /** Canonical file name used by default; the scanner still accepts new versions/duplicate download names. */
    public static final String DEFAULT_FILE = "Material_Inventory.xlsx";
    public static final String MODE_UPSERT = "UPSERT";
    public static final String MODE_REPLACE_IN_SCOPE = "REPLACE_IN_SCOPE";
    public static final Set<String> SUPPORTED_EXTENSIONS = Set.of(".xlsx", ".xls", ".csv");
    /** Canonical physical file name for the SAP Integration folder. New versions always land here. */
    public static final String MATERIAL_INVENTORY_FILE = "Material_Inventory.xlsx";
    /** Physical-file events returned by the backend independently of import history. */
    public static final String EVENT_NO_CHANGE = "NO_CHANGE";
    public static final String EVENT_NEW_FILE = "NEW_FILE";
    public static final String EVENT_REPLACED = "REPLACED";
    public static final String EVENT_NONE = "NONE";
    public static final String EVENT_IMPORT_SUCCESS = "IMPORT_SUCCESS";
    public static final String EVENT_IMPORT_FAILED = "IMPORT_FAILED";
    /** Clear response when the exact physical file in the folder has already been processed. */
    public static final String MESSAGE_NO_CHANGE = "NO_CHANGE - File content/version already imported (same SHA-256 checksum).";
    public static final String SKIPPED_SAME_VERSION = MESSAGE_NO_CHANGE;
    public static final String SKIPPED_NO_FILE = "NO NEW FILE → IMPORT SKIPPED";
    private static final int LOCK_TIMEOUT_MINUTES = 30;

    @Value("${app.auto-import.default-folder:C:\\Inventory_Sap}")
    private String defaultFolder = DEFAULT_FOLDER;
    @Value("${app.auto-import.default-file:Material_Inventory.xlsx}")
    private String defaultFile = DEFAULT_FILE;
    @Value("${app.auto-import.default-frequency-hours:24}")
    private int defaultFrequencyHours = 24;
    @Value("${app.auto-import.default-start-time:06:00}")
    private String defaultStartTime = "06:00";
    @Value("${app.auto-import.scheduler-zone:Asia/Kolkata}")
    private String schedulerZone = "Asia/Kolkata";

    private final AutomaticImportConfigurationRepository configRepo;
    private final ImportHistoryRepository historyRepo;
    private final PlantRepository plantRepo;
    private SapImportScheduleRepository scheduleRepo;
    private final ImportService importService;
    private final CurrentUserService currentUserService;
    private final AuditService auditService;
    private final TaskScheduler taskScheduler;
    private final boolean ownsScheduler;

    private final Set<Path> allowedBaseDirectories = ConcurrentHashMap.newKeySet();
    /** schedule row ID -> registered dynamic task. */
    private final Map<Long, ScheduledTask> scheduledTasks = new ConcurrentHashMap<>();
    private final AtomicBoolean runningGuard = new AtomicBoolean(false);

    private record ScheduledTask(Long organizationId, ScheduledFuture<?> future) {}

    @Autowired
    public AutomaticImportService(
            AutomaticImportConfigurationRepository configRepo,
            ImportHistoryRepository historyRepo,
            PlantRepository plantRepo,
            ImportService importService,
            CurrentUserService currentUserService,
            AuditService auditService,
            @Autowired(required = false) TaskScheduler taskScheduler,
            @Value("${app.auto-import.allowed-directories:C:\\Inventory_Sap}") String allowedDirsProperty) {
        this.configRepo = configRepo;
        this.historyRepo = historyRepo;
        this.plantRepo = plantRepo;
        this.importService = importService;
        this.currentUserService = currentUserService;
        this.auditService = auditService;

        if (taskScheduler != null) {
            this.taskScheduler = taskScheduler;
            this.ownsScheduler = false;
        } else {
            ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
            scheduler.setPoolSize(2);
            scheduler.setThreadNamePrefix("sap-auto-import-");
            scheduler.initialize();
            this.taskScheduler = scheduler;
            this.ownsScheduler = true;
        }

        registerAllowedDirectories(allowedDirsProperty);
    }

    /** Optional dependency; legacy callers without a schedule repository still work. */
    @Autowired(required = false)
    public void setScheduleRepo(SapImportScheduleRepository scheduleRepo) {
        this.scheduleRepo = scheduleRepo;
    }

    public final void registerAllowedDirectories(String dirsCsv) {
        if (dirsCsv == null || dirsCsv.isBlank()) return;
        for (String raw : dirsCsv.split("[,;]")) {
            String trimmed = raw.trim();
            if (!trimmed.isEmpty()) {
                try {
                    allowedBaseDirectories.add(Paths.get(trimmed).toAbsolutePath().normalize());
                } catch (InvalidPathException ignored) {
                }
            }
        }
    }

    public void addAllowedDirectory(Path dir) {
        if (dir != null) {
            allowedBaseDirectories.add(dir.toAbsolutePath().normalize());
        }
    }

    /**
     * Resumes enabled schedules automatically after application startup / restart.
     */
    @PostConstruct
    public void recoverSchedulesOnStartup() {
        try {
            List<AutomaticImportConfiguration> configs = configRepo.findByEnabledTrue();
            if (configs == null || configs.isEmpty()) {
                return;
            }
            for (AutomaticImportConfiguration cfg : configs) {
                // Clear stale running lock if server crashed mid-import.
                if (cfg.getLockAcquiredAt() != null
                        && cfg.getLockAcquiredAt().isBefore(OffsetDateTime.now().minusMinutes(LOCK_TIMEOUT_MINUTES))) {
                    cfg.setLockAcquiredAt(null);
                    cfg.setLockedBy(null);
                    configRepo.save(cfg);
                }

                List<SapImportSchedule> rows = scheduleRows(cfg.getId());
                OffsetDateTime next = nextEnabledRun(cfg, rows, OffsetDateTime.now());
                if (!Objects.equals(cfg.getNextExecutionAt(), next)) {
                    cfg.setNextExecutionAt(next);
                    configRepo.save(cfg);
                }
                // Registers a repeating CronTrigger per enabled row. Startup never runs an import.
                registerDynamicSchedules(cfg, rows);
                log.info("Registered {} dynamic SAP import schedule(s) for org {} -> nextRun={}",
                        rows.stream().filter(SapImportSchedule::isEnabled).count(),
                        cfg.getOrganizationId(), next);
            }
        } catch (Exception e) {
            log.warn("Could not initialize automatic import schedule on startup: {}", e.getMessage());
        }
    }

    @PreDestroy
    public void shutdown() {
        scheduledTasks.values().forEach(task -> task.future().cancel(false));
        scheduledTasks.clear();
        if (ownsScheduler && taskScheduler instanceof ThreadPoolTaskScheduler ts) {
            ts.shutdown();
        }
    }

    // =========================================================================
    // Configuration Management
    // =========================================================================

    @Transactional
    public AutomaticImportConfigDto getConfig(Long organizationId) {
        Long orgId = organizationId != null ? organizationId : 1L;
        return toConfigDto(getOrCreateConfigEntity(orgId));
    }

    @Transactional
    public AutomaticImportConfigDto saveConfig(AutomaticImportConfigRequest req) {
        if (req == null) throw new IllegalArgumentException("Configuration request body is required");
        Long orgId = req.organizationId() != null ? req.organizationId() : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);

        String folder = req.configuredFolderPath() != null && !req.configuredFolderPath().isBlank()
                ? req.configuredFolderPath().trim()
                : (cfg.getConfiguredFolderPath() != null ? cfg.getConfiguredFolderPath() : defaultFolder);

        String fileName = req.configuredFileName() != null && !req.configuredFileName().isBlank()
                ? req.configuredFileName().trim()
                : null;

        if ((fileName == null || fileName.isBlank()) && req.configuredFilePath() != null && !req.configuredFilePath().isBlank()) {
            Path p = validateSyntaxPath(req.configuredFilePath().trim());
            if (p.getFileName() != null) {
                fileName = p.getFileName().toString();
            }
            if (req.configuredFolderPath() == null || req.configuredFolderPath().isBlank()) {
                if (p.getParent() != null) {
                    folder = p.getParent().toString();
                }
            }
        }
        if (fileName == null || fileName.isBlank()) {
            fileName = cfg.getConfiguredFileName() != null && !cfg.getConfiguredFileName().isBlank()
                    ? cfg.getConfiguredFileName() : defaultFile;
        }

        ResolvedPaths resolved = validateAndResolvePaths(folder, fileName, req.configuredFilePath(), false);

        int freqHours = req.importFrequencyHours() != null ? req.importFrequencyHours() : cfg.getImportFrequencyHours();
        if (freqHours <= 0 || freqHours > 720) {
            throw new IllegalArgumentException("importFrequencyHours must be between 1 and 720 hours");
        }

        // Automatic import is always "update existing & add new"; legacy/UI values normalize to UPSERT.
        String mode = normalizeAutomaticImportMode(req.importMode());

        String timezone = req.timezone() != null && !req.timezone().isBlank()
                ? req.timezone().trim()
                : (cfg.getTimezone() != null && !cfg.getTimezone().isBlank() ? cfg.getTimezone() : schedulerZone);
        validateTimezone(timezone);

        String startTime = req.scheduledStartTime() != null && !req.scheduledStartTime().isBlank()
                ? req.scheduledStartTime().trim()
                : (cfg.getScheduledStartTime() != null && !cfg.getScheduledStartTime().isBlank()
                    ? cfg.getScheduledStartTime() : defaultStartTime);
        validateStartTime(startTime);

        String actor = currentUsernameOrSystem();
        cfg.setConfiguredFolderPath(resolved.folderPath().toString());
        cfg.setConfiguredFileName(resolved.fileName());
        cfg.setConfiguredFilePath(resolved.filePath().toString());
        cfg.setImportFrequencyHours(freqHours);
        cfg.setImportMode(mode);
        cfg.setTimezone(timezone);
        cfg.setScheduledStartTime(startTime);
        if (req.skipUnchangedFile() != null) {
            cfg.setSkipUnchangedFile(req.skipUnchangedFile());
        }
        if (req.scopeBuCode() != null) {
            cfg.setScopeBuCode(req.scopeBuCode().isBlank() ? null : req.scopeBuCode().trim());
        }
        if (req.scopePlantName() != null) {
            cfg.setScopePlantName(req.scopePlantName().isBlank() ? null : req.scopePlantName().trim());
        }

        boolean enableRequested = req.enabled() != null ? req.enabled() : cfg.isEnabled();
        cfg.setEnabled(enableRequested);
        cfg.setUpdatedBy(actor);
        cfg.setUpdatedAt(OffsetDateTime.now());

        if (enableRequested) {
            OffsetDateTime next = nextEnabledRun(cfg, scheduleRows(cfg.getId()), OffsetDateTime.now());
            cfg.setNextExecutionAt(next);
            if (cfg.getFirstExecutionAt() == null) {
                cfg.setFirstExecutionAt(next);
            }
            if (!"RUNNING".equals(cfg.getLastImportStatus())) {
                cfg.setLastImportStatus("WAITING_FOR_NEXT_IMPORT");
            }
        } else {
            cfg.setNextExecutionAt(null);
            cfg.setLastImportStatus("DISABLED");
        }

        AutomaticImportConfiguration saved = configRepo.save(cfg);
        registerDynamicSchedules(saved, scheduleRows(saved.getId()));

        auditService.log("Auto-import config saved",
                saved.getConfiguredFilePath() + " · every " + saved.getImportFrequencyHours() + "h at "
                        + saved.getScheduledStartTime() + " · enabled=" + saved.isEnabled(),
                "auto_import", String.valueOf(saved.getId()), actor);
        return toConfigDto(saved);
    }

    @Transactional
    public AutomaticImportStatusDto enable(Long organizationId) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        // Validate path syntax & extension before enabling
        validateAndResolvePaths(cfg.getConfiguredFolderPath(), cfg.getConfiguredFileName(), cfg.getConfiguredFilePath(), false);

        OffsetDateTime now = OffsetDateTime.now();
        String startTime = cfg.getScheduledStartTime() != null && !cfg.getScheduledStartTime().isBlank()
                ? cfg.getScheduledStartTime() : defaultStartTime;
        validateStartTime(startTime);
        cfg.setScheduledStartTime(startTime);
        OffsetDateTime next = nextEnabledRun(cfg, scheduleRows(cfg.getId()), now);
        cfg.setEnabled(true);
        if (cfg.getFirstExecutionAt() == null) {
            cfg.setFirstExecutionAt(next);
        }
        cfg.setNextExecutionAt(next);
        cfg.setLastImportStatus("WAITING_FOR_NEXT_IMPORT");
        cfg.setUpdatedBy(currentUsernameOrSystem());
        cfg.setUpdatedAt(now);

        AutomaticImportConfiguration saved = configRepo.save(cfg);
        registerDynamicSchedules(saved, scheduleRows(saved.getId()));
        auditService.log("Auto-import enabled",
                saved.getConfiguredFilePath() + " · next run at " + saved.getNextExecutionAt(),
                "auto_import", String.valueOf(saved.getId()), saved.getUpdatedBy());
        return toStatusDto(saved);
    }

    @Transactional
    public AutomaticImportStatusDto disable(Long organizationId) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        cfg.setEnabled(false);
        cfg.setNextExecutionAt(null);
        cfg.setLastImportStatus("DISABLED");
        cfg.setUpdatedBy(currentUsernameOrSystem());
        cfg.setUpdatedAt(OffsetDateTime.now());

        AutomaticImportConfiguration saved = configRepo.save(cfg);
        registerDynamicSchedules(saved, scheduleRows(saved.getId()));
        auditService.log("Auto-import disabled",
                saved.getConfiguredFilePath(),
                "auto_import", String.valueOf(saved.getId()), saved.getUpdatedBy());
        return toStatusDto(saved);
    }

    @Transactional(readOnly = true)
    public AutomaticImportStatusDto getStatus(Long organizationId) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = configRepo.findByOrganizationId(orgId)
                .orElseGet(() -> defaultTransientConfig(orgId));
        return toStatusDto(cfg);
    }

    // =========================================================================
    // Flexible Daily Scheduler
    // =========================================================================

    @Transactional(readOnly = true)
    public SapImportSchedulerDto getScheduler(Long organizationId) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        List<SapImportSchedule> rows = scheduleRows(cfg.getId());
        ZoneId zone = zoneFor(cfg);
        OffsetDateTime now = OffsetDateTime.now();
        List<SapImportScheduleDto> dtos = rows.stream().map(r -> new SapImportScheduleDto(
                r.getId(),
                String.format("%02d:%02d", r.getScheduleTime().getHour(), r.getScheduleTime().getMinute()),
                r.isEnabled(),
                r.isEnabled() && cfg.isEnabled() ? nextRunFor(r.getScheduleTime(), now, zone).toString() : null))
                .toList();
        OffsetDateTime nextEnabled = nextEnabledRun(cfg, rows, now);
        String next = cfg.isEnabled() ? (nextEnabled == null ? null : nextEnabled.toString()) : null;
        return new SapImportSchedulerDto(
                cfg.getId(),
                cfg.isEnabled(),
                cfg.getConfiguredFolderPath(),
                cfg.getTimezone(),
                cfg.getConfiguredFolderPath(),
                dtos,
                next == null ? null : next.toString());
    }

    @Transactional
    public SapImportSchedulerDto saveScheduler(Long organizationId, Boolean enabled,
                                               List<SapImportScheduleRequest> requests) {
        return saveScheduler(organizationId, enabled, null, null, requests);
    }

    @Transactional
    public SapImportSchedulerDto saveScheduler(Long organizationId, Boolean enabled, String importDirectory,
                                               String timezone, List<SapImportScheduleRequest> requests) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        validateScheduleRequests(requests, null);

        String folder = importDirectory != null && !importDirectory.isBlank()
                ? importDirectory.trim()
                : (cfg.getConfiguredFolderPath() != null ? cfg.getConfiguredFolderPath() : defaultFolder);
        ResolvedPaths resolved = validateAndResolvePaths(folder, cfg.getConfiguredFileName(), cfg.getConfiguredFilePath(), false);
        String effectiveTimezone = timezone != null && !timezone.isBlank() ? timezone.trim() : cfg.getTimezone();
        validateTimezone(effectiveTimezone);

        cfg.setConfiguredFolderPath(resolved.folderPath().toString());
        cfg.setConfiguredFileName(resolved.fileName());
        cfg.setConfiguredFilePath(resolved.filePath().toString());
        cfg.setTimezone(effectiveTimezone);

        List<SapImportSchedule> saved = new ArrayList<>();
        if (scheduleRepo != null && requests != null) {
            List<SapImportSchedule> existing = scheduleRows(cfg.getId());
            if (!existing.isEmpty()) {
                scheduleRepo.deleteAll(existing);
                scheduleRepo.flush();
            }
            for (SapImportScheduleRequest req : requests) {
                SapImportSchedule row = new SapImportSchedule();
                row.setSchedulerConfigId(cfg.getId());
                row.setScheduleTime(LocalTime.parse(req.time().trim()));
                row.setEnabled(Boolean.TRUE.equals(req.enabled()));
                saved.add(scheduleRepo.save(row));
            }
        }

        boolean enabledFlag = enabled != null ? enabled : cfg.isEnabled();
        applySchedulerState(cfg, saved, enabledFlag);
        return toSchedulerDto(cfg, saved);
    }

    @Transactional
    public SapImportSchedulerDto addSchedule(Long organizationId, SapImportScheduleRequest request) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        List<SapImportSchedule> rows = scheduleRows(cfg.getId());
        List<SapImportScheduleRequest> check = new ArrayList<>();
        for (SapImportSchedule row : rows) {
            check.add(new SapImportScheduleRequest(
                    String.format("%02d:%02d", row.getScheduleTime().getHour(), row.getScheduleTime().getMinute()),
                    row.isEnabled()));
        }
        check.add(request);
        validateScheduleRequests(check, null);
        if (scheduleRepo == null) throw new IllegalStateException("Schedule repository is unavailable");

        SapImportSchedule row = new SapImportSchedule();
        row.setSchedulerConfigId(cfg.getId());
        row.setScheduleTime(LocalTime.parse(request.time().trim()));
        row.setEnabled(Boolean.TRUE.equals(request.enabled()));
        scheduleRepo.save(row);
        rows = scheduleRows(cfg.getId());
        applySchedulerState(cfg, rows, cfg.isEnabled());
        return toSchedulerDto(cfg, rows);
    }

    @Transactional
    public SapImportSchedulerDto updateSchedule(Long organizationId, Long id, SapImportScheduleRequest request) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        if (scheduleRepo == null) throw new IllegalStateException("Schedule repository is unavailable");
        SapImportSchedule row = scheduleRepo.findById(id)
                .orElseThrow(() -> new NotFoundException("Schedule " + id + " not found"));
        if (!Objects.equals(cfg.getId(), row.getSchedulerConfigId())) {
            throw new IllegalArgumentException("Schedule belongs to a different scheduler configuration");
        }

        List<SapImportSchedule> rows = scheduleRows(cfg.getId());
        List<SapImportScheduleRequest> check = new ArrayList<>();
        for (SapImportSchedule r : rows) {
            if (!Objects.equals(r.getId(), id)) {
                check.add(new SapImportScheduleRequest(
                        String.format("%02d:%02d", r.getScheduleTime().getHour(), r.getScheduleTime().getMinute()),
                        r.isEnabled()));
            }
        }
        check.add(request);
        validateScheduleRequests(check, id);

        LocalTime newTime = LocalTime.parse(request.time().trim());
        row.setScheduleTime(newTime);
        row.setEnabled(Boolean.TRUE.equals(request.enabled()));
        row.setUpdatedAt(OffsetDateTime.now());
        scheduleRepo.save(row);
        rows = scheduleRows(cfg.getId());
        applySchedulerState(cfg, rows, cfg.isEnabled());
        return toSchedulerDto(cfg, rows);
    }

    @Transactional
    public SapImportSchedulerDto deleteSchedule(Long organizationId, Long id) {
        Long orgId = organizationId != null ? organizationId : 1L;
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        if (scheduleRepo == null) throw new IllegalStateException("Schedule repository is unavailable");
        SapImportSchedule row = scheduleRepo.findById(id)
                .orElseThrow(() -> new NotFoundException("Schedule " + id + " not found"));
        if (!Objects.equals(cfg.getId(), row.getSchedulerConfigId())) {
            throw new IllegalArgumentException("Schedule belongs to a different scheduler configuration");
        }
        scheduleRepo.delete(row);
        scheduleRepo.flush();
        List<SapImportSchedule> rows = scheduleRows(cfg.getId());
        applySchedulerState(cfg, rows, cfg.isEnabled());
        return toSchedulerDto(cfg, rows);
    }

    private List<SapImportSchedule> scheduleRows(Long schedulerConfigId) {
        if (scheduleRepo == null) return List.of();
        return scheduleRepo.findBySchedulerConfigIdOrderByScheduleTimeAsc(schedulerConfigId);
    }

    private void validateScheduleRequests(List<SapImportScheduleRequest> requests, Long excludeId) {
        if (requests == null) return;
        Set<String> seenTimes = new HashSet<>();
        for (SapImportScheduleRequest req : requests) {
            if (req == null || req.time() == null || req.time().isBlank()) {
                throw new IllegalArgumentException("Schedule time is required");
            }
            String time = req.time().trim();
            if (!time.matches("^\\d{2}:\\d{2}$")) {
                throw new IllegalArgumentException("Invalid schedule time '" + time + "'. Use HH:mm (00:00-23:59)");
            }
            LocalTime parsed = LocalTime.parse(time);
            String normalized = String.format("%02d:%02d", parsed.getHour(), parsed.getMinute());
            if (!seenTimes.add(normalized)) {
                throw new IllegalArgumentException("A schedule already exists for " + normalized + ".");
            }
        }
    }

    private void applySchedulerState(AutomaticImportConfiguration cfg, List<SapImportSchedule> rows, boolean enabled) {
        cfg.setEnabled(enabled);
        cfg.setUpdatedAt(OffsetDateTime.now());
        cfg.setUpdatedBy(currentUsernameOrSystem());
        if (enabled) {
            OffsetDateTime next = nextEnabledRun(cfg, rows, OffsetDateTime.now());
            cfg.setNextExecutionAt(next);
            if (cfg.getFirstExecutionAt() == null) cfg.setFirstExecutionAt(next);
            if (!"RUNNING".equals(cfg.getLastImportStatus())) cfg.setLastImportStatus("WAITING_FOR_NEXT_IMPORT");
        } else {
            cfg.setNextExecutionAt(null);
            cfg.setLastImportStatus("DISABLED");
        }
        AutomaticImportConfiguration saved = configRepo.save(cfg);
        registerDynamicSchedules(saved, scheduleRows(saved.getId()));
    }

    private SapImportSchedulerDto toSchedulerDto(AutomaticImportConfiguration cfg, List<SapImportSchedule> rows) {
        ZoneId zone = zoneFor(cfg);
        OffsetDateTime now = OffsetDateTime.now();
        List<SapImportScheduleDto> dtos = rows.stream()
                .filter(r -> r.getScheduleTime() != null)
                .map(r -> new SapImportScheduleDto(
                        r.getId(),
                        String.format("%02d:%02d", r.getScheduleTime().getHour(), r.getScheduleTime().getMinute()),
                        r.isEnabled(),
                        r.isEnabled() && cfg.isEnabled() ? nextRunFor(r.getScheduleTime(), now, zone).toString() : null))
                .toList();
        OffsetDateTime nextEnabled = cfg.isEnabled() ? nextEnabledRun(cfg, rows, now) : null;
        String next = nextEnabled == null ? null : nextEnabled.toString();
        return new SapImportSchedulerDto(
                cfg.getId(),
                cfg.isEnabled(),
                cfg.getConfiguredFolderPath(),
                cfg.getTimezone(),
                cfg.getConfiguredFolderPath(),
                dtos,
                next == null ? null : next.toString());
    }

    private OffsetDateTime nextEnabledRun(AutomaticImportConfiguration cfg, List<SapImportSchedule> rows, OffsetDateTime from) {
        if (cfg == null || !cfg.isEnabled() || rows == null) return null;
        ZoneId zone = zoneFor(cfg);
        OffsetDateTime best = null;
        for (SapImportSchedule row : rows) {
            if (!row.isEnabled() || row.getScheduleTime() == null) continue;
            OffsetDateTime candidate = nextRunFor(row.getScheduleTime(), from, zone);
            if (best == null || candidate.isBefore(best)) best = candidate;
        }
        return best;
    }

    private OffsetDateTime nextRunFor(LocalTime time, OffsetDateTime from, ZoneId zone) {
        ZonedDateTime now = from.atZoneSameInstant(zone);
        ZonedDateTime candidate = ZonedDateTime.of(now.toLocalDate(), time, zone);
        if (!candidate.toInstant().isAfter(now.toInstant())) candidate = candidate.plusDays(1);
        return candidate.toOffsetDateTime();
    }

    private ZoneId zoneFor(AutomaticImportConfiguration cfg) {
        String timezone = cfg.getTimezone() != null && !cfg.getTimezone().isBlank()
                ? cfg.getTimezone()
                : schedulerZone;
        return ZoneId.of(timezone);
    }

    private void validateTimezone(String timezone) {
        if (timezone == null || timezone.isBlank()) return;
        try {
            ZoneId.of(timezone.trim());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid timezone '" + timezone + "'. Use a valid IANA timezone such as Asia/Kolkata");
        }
    }

    @Transactional(readOnly = true)
    public Page<ImportHistoryDto> getHistory(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(200, Math.max(1, size));
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "importStartedAt"));
        return historyRepo.findAllByOrderByImportStartedAtDesc(pageable).map(this::toHistoryDto);
    }

    @Transactional(readOnly = true)
    public ImportHistoryDto getHistoryById(Long id) {
        if (id == null) throw new IllegalArgumentException("History ID is required");
        ImportHistory h = historyRepo.findById(id)
                .orElseThrow(() -> new NotFoundException("Import history record " + id + " not found"));
        return toHistoryDto(h);
    }

    // =========================================================================
    // Manual & Scheduled Execution
    // =========================================================================

    /**
     * Triggers an immediate SAP inventory import using the configured file path (`importType = MANUAL`).
     */
    public ImportHistoryDto runNow(Long organizationId, boolean forceWhenUnchanged) {
        Long orgId = organizationId != null ? organizationId : 1L;
        String actor = currentUsernameOrSystem();
        return executeImport(orgId, "MANUAL", actor, forceWhenUnchanged);
    }

    /**
     * Triggers a scheduled SAP inventory import (`importType = AUTOMATIC`).
     */
    public ImportHistoryDto runScheduled(Long organizationId) {
        Long orgId = organizationId != null ? organizationId : 1L;
        return executeImport(orgId, "AUTOMATIC", "scheduler", false);
    }

    public ImportHistoryDto executeImport(Long organizationId, String importType, String actor, boolean forceWhenUnchanged) {
        Long orgId = organizationId != null ? organizationId : 1L;
        if (!runningGuard.compareAndSet(false, true)) {
            throw new IllegalStateException("Import is already in progress.");
        }

        long startMs = System.currentTimeMillis();
        OffsetDateTime startedAt = OffsetDateTime.now();
        AutomaticImportConfiguration cfg = getOrCreateConfigEntity(orgId);
        ImportHistory history = null;
        boolean lockAcquired = false;

        try {
            if ("AUTOMATIC".equals(importType) && !cfg.isEnabled()) {
                throw new IllegalStateException("Automatic SAP import is disabled.");
            }

            log.info("Automatic import triggered | org={} | type={} | actor={} | force={}",
                    orgId, importType, actor, forceWhenUnchanged);
            if (!tryAcquireDbLockNewTx(cfg.getId(), actor, startedAt)) {
                throw new IllegalStateException("Import is already in progress. Another import instance holds the database lock (locked by "
                        + cfg.getLockedBy() + ").");
            }
            lockAcquired = true;

            log.info("Scanning configured import folder: {}", cfg.getConfiguredFolderPath());
            ResolvedPaths paths = validateAndResolvePaths(
                    cfg.getConfiguredFolderPath(),
                    cfg.getConfiguredFileName(),
                    cfg.getConfiguredFilePath(),
                    false);
            // SAP Integration keeps one canonical physical file. A newly received/replaced file
            // always lands at Material_Inventory.xlsx before it is imported. Manual and scheduled
            // runs share this exact same path — no separate replacement logic.
            PreparedSapFile prepared = prepareSapInventoryFile(cfg, paths);

            // Scenario A: the exact physical file already processed is still in the folder.
            // Return NO_CHANGE without appending another duplicate SKIPPED history row.
            if (EVENT_NO_CHANGE.equals(prepared.fileEvent())
                    && !forceWhenUnchanged && cfg.isSkipUnchangedFile()) {
                OffsetDateTime completedAt = OffsetDateTime.now();
                long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                finalizeConfigAfterRunNewTx(cfg.getId(), false, completedAt, prepared.snapshot(),
                        "SKIPPED", MESSAGE_NO_CHANGE);
                persistCurrentFileLifecycleNewTx(cfg.getId(), EVENT_NO_CHANGE,
                        prepared.filePath(), prepared.snapshot(), completedAt, null, false);
                log.info("Import skipped — current physical file already imported: {}", prepared.fileName());
                return noChangeResult(cfg, prepared, importType, actor, startedAt, completedAt, durationMs);
            }

            history = new ImportHistory();
            history.setConfigurationId(cfg.getId());
            history.setFileName(prepared.fileName());
            history.setFilePath(prepared.filePath().toString());
            history.setFileSize(prepared.snapshot() != null ? prepared.snapshot().size() : 0L);
            if (prepared.snapshot() != null) {
                history.setFileModifiedAt(prepared.snapshot().modifiedAt());
                history.setFileSha256(prepared.snapshot().sha256());
                history.setNewFileSha256(prepared.snapshot().sha256());
            }
            history.setPreviousFileSha256(prepared.previousSha256());
            history.setFileReplaced(prepared.fileReplaced());
            history.setFileEvent(prepared.fileEvent());
            history.setImportType(importType);
            history.setImportStartedAt(startedAt);
            history.setStatus("RUNNING");
            history.setExecutedBy(actor);
            history = saveHistoryNewTx(history);

            if (prepared.snapshot() == null) {
                OffsetDateTime completedAt = OffsetDateTime.now();
                long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
                history.setImportCompletedAt(completedAt);
                history.setStatus("SKIPPED");
                history.setFileEvent(EVENT_NONE);
                history.setErrorMessage(SKIPPED_NO_FILE);
                history.setExecutionDuration(durationMs);
                history = saveHistoryNewTx(history);
                finalizeConfigAfterRunNewTx(cfg.getId(), false, completedAt, null, "SKIPPED", SKIPPED_NO_FILE);
                persistCurrentFileLifecycleNewTx(cfg.getId(), EVENT_NONE,
                        prepared.filePath(), null, completedAt, null, false);
                log.info("SAP import skipped — no inventory file in folder {}", paths.folderPath());
                return toHistoryDto(history);
            }

            FileSnapshot fileSnap = prepared.snapshot();
            log.info("SAP import decision | file={} | path={} | size={} | modified={} | sha256={} | previousSha256={} | event={} | decision=NEW",
                    prepared.fileName(), prepared.filePath().toAbsolutePath(), fileSnap.size(),
                    fileSnap.modifiedAt(), fileSnap.sha256(), prepared.previousSha256(), prepared.fileEvent());
            Set<String> allowedPlants = resolveImportScope(cfg, importType);
            String sourceLabel = ("AUTOMATIC".equals(importType) ? "Scheduled SAP import ("
                    : "Manual SAP auto-import (") + prepared.fileName() + ")";

            ImportResult result = importService.runAutomatedUpsertInScope(
                    fileSnap.bytes(), prepared.fileName(), allowedPlants, actor, sourceLabel);

            OffsetDateTime completedAt = OffsetDateTime.now();
            long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
            int recordsRead = result.rowsRead();
            int recordsInserted = result.added();
            int recordsUpdated = result.updated();
            int recordsSkipped = result.skipped() + result.failed();

            history.setImportCompletedAt(completedAt);
            history.setTotalRecords(recordsRead);
            history.setSuccessfulRecords(result.ready());
            history.setFailedRecords(result.skipped() + result.failed());
            history.setAddedRecords(recordsInserted);
            history.setUpdatedRecords(recordsUpdated);
            history.setRecordsRead(recordsRead);
            history.setRecordsInserted(recordsInserted);
            history.setRecordsUpdated(recordsUpdated);
            history.setRecordsSkipped(recordsSkipped);
            history.setStatus("SUCCESS");
            history.setPreviousFileSha256(prepared.previousSha256());
            history.setFileReplaced(prepared.fileReplaced());
            history.setFileEvent(prepared.fileEvent());
            String outcomePrefix = prepared.fileReplaced()
                    ? "NEW FILE DETECTED → OLD FILE REPLACED → "
                    : (EVENT_NEW_FILE.equals(prepared.fileEvent())
                        ? "NEW FILE DETECTED → " : "CURRENT FILE UNCHANGED → ");
            history.setErrorMessage(outcomePrefix + "IMPORT SUCCESS");
            history.setExecutionDuration(durationMs);
            history = saveHistoryNewTx(history);

            String msg = String.format("%sImported %s from %s (%d read, %d inserted, %d updated, %d skipped)",
                    outcomePrefix, result.mode(), prepared.fileName(),
                    recordsRead, recordsInserted, recordsUpdated, recordsSkipped);
            finalizeConfigAfterRunNewTx(cfg.getId(), true, completedAt, fileSnap,
                    cfg.isEnabled() ? "WAITING_FOR_NEXT_IMPORT" : "SUCCESS", msg);
            persistCurrentFileLifecycleNewTx(cfg.getId(), prepared.fileEvent(), prepared.filePath(),
                    fileSnap, completedAt, history.getId(), true);
            log.info("Import completed | file={} | event={} | replaced={} | read={} | inserted={} | updated={} | skipped={}",
                    prepared.fileName(), prepared.fileEvent(), prepared.fileReplaced(),
                    recordsRead, recordsInserted, recordsUpdated, recordsSkipped);
            return toHistoryDto(history);
        } catch (Exception ex) {
            OffsetDateTime completedAt = OffsetDateTime.now();
            long durationMs = Math.max(1L, System.currentTimeMillis() - startMs);
            String errMsg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            log.error("Automatic import failed | file={} | path={} | error={}",
                    history != null ? history.getFileName() : cfg.getConfiguredFileName(),
                    history != null ? history.getFilePath() : cfg.getConfiguredFilePath(), errMsg);

            // A failed lock acquisition belongs to another running import. Do not overwrite that
            // run's status, history, or next schedule while it is still in progress.
            if (!lockAcquired) {
                throw (ex instanceof RuntimeException re) ? re : new IllegalArgumentException(errMsg, ex);
            }

            if (history != null) {
                history.setImportCompletedAt(completedAt);
                history.setStatus("FAILED");
                history.setErrorMessage(truncate(errMsg, 2000));
                history.setExecutionDuration(durationMs);
                history = saveHistoryNewTx(history);
                auditService.log("Auto-import failed",
                        history.getFileName() + " · " + errMsg, "auto_import", String.valueOf(history.getId()), actor);
            }
            finalizeConfigAfterRunNewTx(cfg.getId(), false, completedAt, null, "FAILED", errMsg);
            throw (ex instanceof RuntimeException re) ? re : new IllegalArgumentException(errMsg, ex);
        } finally {
            if (lockAcquired) {
                releaseDbLockNewTx(cfg.getId());
            }
            runningGuard.set(false);
        }
    }

    // =========================================================================
    // Dynamic 24-Hour Task Scheduling
    // =========================================================================

    private void scheduleNextRun(AutomaticImportConfiguration cfg) {
        cancelScheduledRun(cfg.getOrganizationId());
        if (!cfg.isEnabled()) return;
        registerDynamicSchedules(cfg, scheduleRows(cfg.getId()));
    }

    private void registerDynamicSchedules(AutomaticImportConfiguration cfg, List<SapImportSchedule> rows) {
        cancelScheduledRun(cfg.getOrganizationId());
        if (!cfg.isEnabled() || rows == null) return;

        ZoneId zone = zoneFor(cfg);
        Long orgId = cfg.getOrganizationId();
        for (SapImportSchedule row : rows) {
            if (!row.isEnabled() || row.getScheduleTime() == null) continue;
            LocalTime time = row.getScheduleTime();
            String cron = String.format("0 %d %d * * *", time.getMinute(), time.getHour());
            ScheduledFuture<?> future = taskScheduler.schedule(() -> {
                try {
                    runScheduled(orgId);
                } catch (Exception e) {
                    log.error("Scheduled SAP inventory import failed for org {}: {}", orgId, e.getMessage());
                }
            }, new CronTrigger(cron, zone));
            if (future != null) {
                scheduledTasks.put(row.getId(), new ScheduledTask(orgId, future));
            }
        }
    }

    private void cancelScheduledRun(Long organizationId) {
        if (organizationId == null) return;
        Iterator<Map.Entry<Long, ScheduledTask>> iterator = scheduledTasks.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Long, ScheduledTask> entry = iterator.next();
            if (Objects.equals(entry.getValue().organizationId(), organizationId)) {
                entry.getValue().future().cancel(false);
                iterator.remove();
            }
        }
    }

    // =========================================================================
    // File Access, Security Validation & Write-Stability Check
    // =========================================================================

    public record ResolvedPaths(Path folderPath, String fileName, Path filePath) {}
    public record FileSnapshot(byte[] bytes, long size, OffsetDateTime modifiedAt,
                               OffsetDateTime createdAt, String sha256) {}

    /** Result of SAP file detection + safe physical replacement before import. */
    private record PreparedSapFile(Path filePath, String fileName, FileSnapshot snapshot,
                                   String previousSha256, boolean fileReplaced, String fileEvent) {}

    /**
     * SAP Integration physical-file replacement. Exactly one canonical file is kept in the
     * configured folder — Material_Inventory.xlsx. A newly received file (including browser
     * download duplicates such as "Material_Inventory (1).xlsx" or "_1") is validated, staged
     * via a temporary file, moved over the canonical name, and only then imported.
     */
    private PreparedSapFile prepareSapInventoryFile(AutomaticImportConfiguration cfg, ResolvedPaths paths) {
        Path folder = paths.folderPath();
        String canonicalName = canonicalSapFileName(cfg, paths);
        Path canonical = folder.resolve(canonicalName).normalize();
        // Prefer the hash of the physical file that was last observed in the folder. Falling back
        // to the last successful import keeps audit continuity for rows created before V27.
        String previousHash = firstNonBlank(cfg.getCurrentFileSha256(), cfg.getLastImportedFileSha256());

        try {
            if (!Files.exists(folder) || !Files.isDirectory(folder)) {
                log.warn("SAP import folder does not exist yet: {}", folder);
                return new PreparedSapFile(canonical, canonicalName, null, previousHash, false, EVENT_NONE);
            }

            Path incoming = latestSapCandidate(folder, canonicalName);
            if (incoming == null) {
                log.info("No SAP inventory file found in {} (expected {})", folder, canonicalName);
                return new PreparedSapFile(canonical, canonicalName, null, previousHash, false, EVENT_NONE);
            }

            FileSnapshot incomingSnap = readLatestStableFile(incoming);
            validateSpreadsheet(incomingSnap.bytes(), incoming.getFileName().toString());
            log.info("SAP file detected | {} | size={} | modified={} | created={} | sha256={}",
                    incoming.getFileName(), incomingSnap.size(), incomingSnap.modifiedAt(),
                    incomingSnap.createdAt(), incomingSnap.sha256());

            boolean currentKnown = cfg.isCurrentFilePresent() && hasText(cfg.getCurrentFileSha256());
            boolean canonicalExists = Files.isRegularFile(canonical);
            FileSnapshot canonicalSnap = null;
            if (canonicalExists) {
                canonicalSnap = readLatestStableFile(canonical);
                validateSpreadsheet(canonicalSnap.bytes(), canonicalName);
            }

            boolean incomingDiffers = !incoming.equals(canonical);
            boolean sameContent = canonicalSnap != null
                    && canonicalSnap.sha256().equalsIgnoreCase(incomingSnap.sha256());
            boolean sameHashAsProcessed = currentKnown
                    && cfg.getCurrentFileSha256().equalsIgnoreCase(incomingSnap.sha256());
            boolean physicalIdentityChanged = canonicalExists && isPhysicalIdentityChanged(cfg, canonicalSnap);

            // Decision is based on the actual SHA-256 content hash (not filename).
            // - same checksum/content as the already-processed current physical file => DUPLICATE / NO_CHANGE
            // - delete+re-add of the same physical file identity is treated as NEW_FILE (existing lifecycle rule)
            // - different checksum (or no previously processed file) => NEW/REPLACED version => import
            String event;
            if (!currentKnown) {
                // First run, or the state was never recorded: this physical file is new.
                event = EVENT_NEW_FILE;
            } else if (!canonicalExists) {
                // The previously processed file was deleted and a new file has now arrived.
                event = EVENT_NEW_FILE;
            } else if (physicalIdentityChanged) {
                // New file birth identity (delete + re-create), even when the SHA-256 is identical.
                event = EVENT_NEW_FILE;
            } else if (sameHashAsProcessed) {
                // Exact same file content/checksum was already successfully processed for this physical file.
                event = EVENT_NO_CHANGE;
            } else if (canonicalExists && hasText(cfg.getCurrentFileSha256())) {
                // Same canonical slot but content hash changed (overwritten/replaced) => new version.
                event = EVENT_REPLACED;
            } else if (incomingDiffers && !sameContent) {
                event = EVENT_REPLACED;
            } else {
                event = EVENT_NEW_FILE;
            }

            String versionDecision = EVENT_NO_CHANGE.equals(event) ? "DUPLICATE" : "NEW";
            log.info("SAP file version check | detectedFile={} | absolutePath={} | fileSize={} | lastModified={} | sha256={} | previousSha256={} | decision={} | event={} | sameFilenameDifferentContent={}",
                    incoming.getFileName(), incoming.toAbsolutePath(), incomingSnap.size(),
                    incomingSnap.modifiedAt(), incomingSnap.sha256(), previousHash, versionDecision, event,
                    (!EVENT_NO_CHANGE.equals(event) && hasText(previousHash)));

            if (EVENT_NO_CHANGE.equals(event)) {
                // Exact same file content/checksum was already successfully imported.
                // Ignore/remove an identical duplicate download but never re-import or log a row.
                if (incomingDiffers) {
                    removeDuplicateSapFiles(folder, canonicalName, canonical);
                }
                FileSnapshot current = canonicalSnap != null ? canonicalSnap : incomingSnap;
                log.info("SAP file duplicate skipped (same content/checksum already imported) | file={} | path={} | size={} | modified={} | sha256={} | previousSha256={}",
                        canonicalName, canonical.toAbsolutePath(), current.size(), current.modifiedAt(), current.sha256(), previousHash);
                return new PreparedSapFile(canonical, canonicalName, current, previousHash, false, event);
            }

            boolean replaced = EVENT_REPLACED.equals(event) && canonicalExists;
            if (incomingDiffers || !canonicalExists) {
                // Stage the new file first; only replace the old file after the staged copy is valid.
                Path staged = Files.createTempFile(folder, ".sap-import-", ".tmp");
                try {
                    Files.write(staged, incomingSnap.bytes());
                    FileSnapshot stagedSnap = readLatestStableFile(staged);
                    validateSpreadsheet(stagedSnap.bytes(), canonicalName);
                    replacePhysicalFile(staged, canonical);
                } finally {
                    Files.deleteIfExists(staged);
                }
                removeDuplicateSapFiles(folder, canonicalName, canonical);
            } else if (replaced) {
                // Canonical file was overwritten in place; clean any stale duplicate downloads.
                removeDuplicateSapFiles(folder, canonicalName, canonical);
            }

            FileSnapshot finalSnap = readLatestStableFile(canonical);
            validateSpreadsheet(finalSnap.bytes(), canonicalName);
            log.info("SAP canonical file ready | file={} | path={} | size={} | modified={} | sha256={} | previousSha256={} | event={} | replaced={} | decision=NEW",
                    canonical.getFileName(), canonical.toAbsolutePath(), finalSnap.size(), finalSnap.modifiedAt(),
                    finalSnap.sha256(), previousHash, event, replaced);
            return new PreparedSapFile(canonical, canonicalName, finalSnap, previousHash, replaced, event);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (IOException e) {
            throw new IllegalStateException("Unable to replace SAP inventory file '" + canonicalName
                    + "' in '" + folder + "': " + e.getMessage(), e);
        }
    }

    /** True when the canonical file still matches the physical file recorded as processed. */
    private static boolean isSameProcessedFile(AutomaticImportConfiguration cfg, FileSnapshot snapshot, Path canonical) {
        if (snapshot == null) return false;
        if (!hasText(cfg.getCurrentFileSha256())
                || !cfg.getCurrentFileSha256().equalsIgnoreCase(snapshot.sha256())) {
            return false;
        }
        if (cfg.getCurrentFileSize() != null && cfg.getCurrentFileSize() != snapshot.size()) {
            return false;
        }
        if (cfg.getCurrentFileModifiedAt() != null
                && !sameInstant(cfg.getCurrentFileModifiedAt(), snapshot.modifiedAt())) {
            return false;
        }
        if (cfg.getCurrentFileCreatedAt() != null
                && !sameInstant(cfg.getCurrentFileCreatedAt(), snapshot.createdAt())) {
            return false;
        }
        return cfg.getCurrentFilePath() == null || samePath(cfg.getCurrentFilePath(), canonical);
    }

    /**
     * A delete-and-recreate produces a different file birth time even when the workbook content
     * (and therefore SHA-256) is identical. An in-place overwrite keeps the original creation time.
     */
    private static boolean isPhysicalIdentityChanged(AutomaticImportConfiguration cfg, FileSnapshot snapshot) {
        return snapshot != null
                && cfg.getCurrentFileCreatedAt() != null
                && snapshot.createdAt() != null
                && !sameInstant(cfg.getCurrentFileCreatedAt(), snapshot.createdAt());
    }

    private static boolean sameInstant(OffsetDateTime left, OffsetDateTime right) {
        return left != null && right != null && left.toInstant().equals(right.toInstant());
    }

    private static boolean samePath(String left, Path right) {
        try {
            return Paths.get(left).toAbsolutePath().normalize().toString()
                    .equalsIgnoreCase(right.toAbsolutePath().normalize().toString());
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String firstNonBlank(String first, String fallback) {
        return hasText(first) ? first : fallback;
    }

    /** The canonical target file for this configuration (prefers actual SAP file extension, supports CSV). */
    private String canonicalSapFileName(AutomaticImportConfiguration cfg, ResolvedPaths paths) {
        String configured = cfg.getConfiguredFileName();
        Path folder = paths.folderPath();

        // Prefer the actual on-disk Material Inventory file (supports MATERIAL_INVENTORY / .csv / .xlsx, case variants).
        Path actual = null;
        if (configured != null && !configured.isBlank()) {
            actual = latestSapCandidate(folder, configured);
        }
        if (actual == null) {
            actual = latestSapCandidate(folder, MATERIAL_INVENTORY_FILE);
        }
        if (actual != null) {
            return stripDuplicateSuffix(actual.getFileName().toString());
        }

        Path standard = folder.resolve(MATERIAL_INVENTORY_FILE).normalize();
        if (Files.isRegularFile(standard)) {
            return MATERIAL_INVENTORY_FILE;
        }
        if (configured != null && !isDynamicFileName(configured)) {
            return stripDuplicateSuffix(configured.trim());
        }
        // LATEST/AUTO mode: use the newest received file, normalizing it to the canonical name.
        Path newest = latestEligibleFile(folder, null);
        return newest == null ? MATERIAL_INVENTORY_FILE
                : stripDuplicateSuffix(newest.getFileName().toString());
    }

    /** Newest eligible file whose normalized base name matches the canonical SAP inventory file. */
    private Path latestSapCandidate(Path folder, String canonicalName) {
        String canonicalBase = normalizeSapBaseName(canonicalName);
        List<Path> matching = listEligibleFiles(folder).stream()
                .filter(p -> normalizeSapBaseName(p.getFileName().toString()).equals(canonicalBase))
                .sorted(Comparator
                        .comparingLong(AutomaticImportService::lastModifiedMillis).reversed()
                        .thenComparingLong(AutomaticImportService::safeFileSize).reversed()
                        .thenComparing(p -> p.getFileName().toString()))
                .toList();
        return matching.isEmpty() ? null : matching.get(0);
    }

    /** Old browser-download duplicates are deleted only after the new canonical file is valid. */
    private void removeDuplicateSapFiles(Path folder, String canonicalName, Path canonical) {
        String canonicalBase = normalizeSapBaseName(canonicalName);
        for (Path duplicate : listEligibleFiles(folder)) {
            if (duplicate.equals(canonical)) continue;
            if (!normalizeSapBaseName(duplicate.getFileName().toString()).equals(canonicalBase)) continue;
            try {
                Files.deleteIfExists(duplicate);
                log.info("Removed duplicate SAP inventory file: {}", duplicate.getFileName());
            } catch (IOException e) {
                log.warn("Could not remove duplicate SAP inventory file {}: {}", duplicate.getFileName(), e.getMessage());
            }
        }
    }

    private static List<Path> listEligibleFiles(Path folder) {
        try (var stream = Files.list(folder)) {
            return stream.filter(p -> isEligibleInventoryFile(p, null)).toList();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to scan SAP import folder '" + folder + "': " + e.getMessage(), e);
        }
    }

    private static Path latestEligibleFile(Path folder, String fileNamePattern) {
        return listEligibleFiles(folder).stream()
                .filter(p -> fileNamePattern == null
                        || p.getFileName().toString().toLowerCase(Locale.ROOT)
                                .matches(fileNamePattern.replace("*", ".*").toLowerCase(Locale.ROOT)))
                .max(Comparator
                        .comparingLong(AutomaticImportService::lastModifiedMillis)
                        .thenComparingLong(AutomaticImportService::safeFileSize)
                        .thenComparing(p -> p.getFileName().toString()))
                .orElse(null);
    }

    /**
     * Normalizes a SAP inventory file name so MATERIAL_INVENTORY, MATERIAL_INVENTORY.csv,
     * Material_Inventory (1).xlsx, and case/duplicate variants map to the same identity.
     */
    private static String normalizeSapBaseName(String fileName) {
        String name = fileName == null ? "" : fileName.trim();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.replaceAll("(?i)\\s*\\(\\d+\\)\\s*$", "").replaceAll("(?i)[_\\-]\\d+$", "").trim();
        String normalized = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
        normalized = normalized.replaceAll("^_+|_+$", "");
        return normalized.isBlank() ? "material_inventory" : normalized;
    }

    /**
     * Removes Windows/browser duplicate download suffixes so all versions map to one file.
     */
    private static String stripDuplicateSuffix(String fileName) {
        String name = fileName == null ? "" : fileName.trim();
        String extension = "";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            extension = name.substring(dot);
            name = name.substring(0, dot);
        }
        name = name.replaceAll("(?i)\\s*\\(\\d+\\)\\s*$", "").replaceAll("(?i)[_\\-]\\d+$", "").trim();
        return name + extension;
    }

    private static void replacePhysicalFile(Path staged, Path canonical) throws IOException {
        try {
            Files.move(staged, canonical, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(staged, canonical, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Confirms the staged/new file is a readable workbook before the old file is replaced. */
    private static void validateSpreadsheet(byte[] bytes, String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        boolean looksLikeCsv = lower.endsWith(".csv") || looksLikeCsvContent(bytes);
        if (lower.endsWith(".csv")) {
            if (new String(bytes, StandardCharsets.UTF_8).isBlank()) {
                throw new IllegalArgumentException("Incoming SAP CSV file is empty: " + fileName);
            }
            return;
        }
        try (InputStream in = new ByteArrayInputStream(bytes); Workbook wb = WorkbookFactory.create(in)) {
            if (wb.getNumberOfSheets() == 0) {
                throw new IllegalArgumentException("Incoming SAP Excel file has no sheets: " + fileName);
            }
            boolean hasHeader = false;
            for (int i = 0; i < wb.getNumberOfSheets() && !hasHeader; i++) {
                Sheet sheet = wb.getSheetAt(i);
                Row firstRow = sheet == null ? null : sheet.getRow(0);
                hasHeader = firstRow != null && firstRow.getPhysicalNumberOfCells() > 0;
            }
            if (!hasHeader) {
                throw new IllegalArgumentException("Incoming SAP Excel file has no header row: " + fileName);
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            // Extensionless/CSV-named files: allow valid CSV content even if extension is missing/misleading.
            if (looksLikeCsv) {
                if (new String(bytes, StandardCharsets.UTF_8).isBlank()) {
                    throw new IllegalArgumentException("Incoming SAP CSV file is empty: " + fileName);
                }
                return;
            }
            throw new IllegalArgumentException("Incoming file is not a valid Excel/CSV SAP inventory file: " + fileName
                    + " (" + e.getMessage() + ")", e);
        }
    }

    private static boolean looksLikeCsvContent(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return false;
        int sample = Math.min(bytes.length, 512);
        int printable = 0;
        int commas = 0;
        int semis = 0;
        int tabs = 0;
        for (int i = 0; i < sample; i++) {
            byte b = bytes[i];
            if (b == 0) return false; // binary (likely xlsx/xls)
            if (b == '\n' || b == '\r' || b == '\t' || (b >= 32 && b < 127)) printable++;
            if (b == ',') commas++;
            if (b == ';') semis++;
            if (b == '\t') tabs++;
        }
        return printable >= sample * 0.9 && (commas + semis + tabs) > 0;
    }

    public ResolvedPaths validateAndResolvePaths(
            String folderPathStr,
            String fileNameStr,
            String fullFilePathStr,
            boolean verifyExistsAndReadable) {

        if (folderPathStr == null || folderPathStr.isBlank()) {
            throw new IllegalArgumentException("Configured folder path is required");
        }
        if (fileNameStr == null || fileNameStr.isBlank()) {
            throw new IllegalArgumentException("Configured file name is required");
        }

        // Prevent path traversal sequences in raw inputs
        if (containsTraversal(folderPathStr) || containsTraversal(fileNameStr) || containsTraversal(fullFilePathStr)) {
            throw new IllegalArgumentException("Path traversal ('..') is not allowed in import paths");
        }

        if (fileNameStr.contains("/") || fileNameStr.contains("\\")) {
            throw new IllegalArgumentException("File name must not contain directory separators: " + fileNameStr);
        }

        Path folder = validateSyntaxPath(folderPathStr.trim()).toAbsolutePath().normalize();

        // Enforce authorized directory whitelist
        boolean allowed = allowedBaseDirectories.stream().anyMatch(folder::startsWith);
        if (!allowed) {
            throw new IllegalArgumentException("Directory '" + folder + "' is not an authorized import directory");
        }

        boolean isDynamic = isDynamicFileName(fileNameStr);

        if (verifyExistsAndReadable) {
            if (!Files.exists(folder)) {
                throw new IllegalArgumentException("Configured import folder does not exist: " + folder);
            }
            if (!Files.isDirectory(folder)) {
                throw new IllegalArgumentException("Configured import folder path is not a directory: " + folder);
            }
            if (!Files.isReadable(folder)) {
                throw new IllegalArgumentException("Insufficient permissions to read folder: " + folder);
            }
        }

        // Folder scan mode: newest eligible file by the OS last-modified timestamp (never by file name).
        if (isDynamic && verifyExistsAndReadable) {
            Path found = resolveNewestEligibleFile(folder, fileNameStr);
            return new ResolvedPaths(folder, found.getFileName().toString(), found);
        }

        String lowerFile = fileNameStr.trim().toLowerCase(Locale.ROOT);
        boolean validExt = isDynamic || SUPPORTED_EXTENSIONS.stream().anyMatch(lowerFile::endsWith)
                || "material_inventory".equals(normalizeSapBaseName(fileNameStr));
        if (!validExt) {
            throw new IllegalArgumentException("Unsupported file format for '" + fileNameStr
                    + "'. Only .xlsx, .xls and .csv files are supported.");
        }

        Path file = folder.resolve(isDynamic ? "LATEST" : fileNameStr.trim()).normalize();

        if (fullFilePathStr != null && !fullFilePathStr.isBlank() && !isDynamic) {
            Path explicitFile = validateSyntaxPath(fullFilePathStr.trim()).toAbsolutePath().normalize();
            if (!explicitFile.equals(file)) {
                // Ensure explicit file is inside the configured folder and has a valid extension
                if (!explicitFile.startsWith(folder)) {
                    throw new IllegalArgumentException("Configured file path must reside inside the configured folder path");
                }
                String expName = explicitFile.getFileName() != null ? explicitFile.getFileName().toString() : "";
                String expLower = expName.toLowerCase(Locale.ROOT);
                boolean expValid = SUPPORTED_EXTENSIONS.stream().anyMatch(expLower::endsWith)
                        || "material_inventory".equals(normalizeSapBaseName(expName));
                if (!expValid) {
                    throw new IllegalArgumentException("Unsupported file format for '" + expName
                            + "'. Only .xlsx, .xls and .csv files are supported.");
                }
                file = explicitFile;
                fileNameStr = expName;
            }
        }

        if (!file.startsWith(folder)) {
            throw new IllegalArgumentException("Resolved file path escapes the configured folder path");
        }

        if (verifyExistsAndReadable) {
            if (!Files.exists(folder)) {
                throw new IllegalArgumentException("Configured import folder does not exist: " + folder);
            }
            if (!Files.isDirectory(folder)) {
                throw new IllegalArgumentException("Configured import folder path is not a directory: " + folder);
            }
            if (!Files.isReadable(folder)) {
                throw new IllegalArgumentException("Insufficient permissions to read folder: " + folder);
            }
            if (!Files.exists(file)) {
                throw new IllegalArgumentException("Configured SAP inventory Excel file does not exist: " + file);
            }
            if (!Files.isRegularFile(file)) {
                throw new IllegalArgumentException("Configured SAP inventory path is not a regular file: " + file);
            }
            if (!Files.isReadable(file)) {
                throw new IllegalArgumentException("Insufficient permissions to read SAP inventory file: " + file);
            }
        }

        return new ResolvedPaths(folder, fileNameStr.trim(), file);
    }

    private static boolean isDynamicFileName(String fileName) {
        if (fileName == null) return false;
        String value = fileName.trim();
        return value.equalsIgnoreCase("AUTO") || value.equalsIgnoreCase("LATEST") || value.contains("*");
    }

    /** Resolves the newest eligible source file using the filesystem timestamp, with deterministic tie-breakers. */
    private Path resolveNewestEligibleFile(Path folder, String fileNamePattern) {
        String pattern = (fileNamePattern.equalsIgnoreCase("AUTO")
                || fileNamePattern.equalsIgnoreCase("LATEST")
                || fileNamePattern.trim().equals("*"))
                ? null
                : fileNamePattern.replace("*", ".*").toLowerCase(Locale.ROOT);

        try (var stream = Files.list(folder)) {
            Optional<Path> latest = stream
                    .filter(p -> isEligibleInventoryFile(p, pattern))
                    .max(Comparator
                            .comparingLong(AutomaticImportService::lastModifiedMillis)
                            .thenComparingLong(AutomaticImportService::safeFileSize)
                            .thenComparing(p -> p.getFileName().toString()));
            if (latest.isPresent()) {
                return latest.get();
            }
        } catch (IOException e) {
            throw new IllegalStateException("Unable to scan import folder '" + folder + "': " + e.getMessage(), e);
        }
        throw new IllegalArgumentException("No supported inventory file found in '" + folder
                + "'. Supported extensions: .xlsx, .xls, .csv");
    }

    private static boolean isEligibleInventoryFile(Path path, String pattern) {
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) return false;
        String name = path.getFileName().toString();
        String lower = name.toLowerCase(Locale.ROOT);
        if (name.startsWith("~$") || lower.endsWith(".tmp")) return false;
        boolean supportedExt = SUPPORTED_EXTENSIONS.stream().anyMatch(lower::endsWith);
        String base = normalizeSapBaseName(name);
        boolean knownMaterialInventoryName = "material_inventory".equals(base);
        // Support MATERIAL_INVENTORY (no extension), .csv/.CSV, and configured SAP names with CSV/Excel extension.
        if (!supportedExt && !knownMaterialInventoryName) return false;
        return pattern == null || lower.matches(pattern) || (knownMaterialInventoryName && pattern != null);
    }

    private static long lastModifiedMillis(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static long safeFileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return 0L;
        }
    }

    /**
     * Reads the latest contents of the Excel file from disk, verifying that it is non-empty,
     * not locked by another process, and not actively being copied/written.
     */
    private FileSnapshot readLatestStableFile(Path filePath) {
        int maxAttempts = 3;
        Exception lastError = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                BasicFileAttributes attrs1 = Files.readAttributes(filePath, BasicFileAttributes.class);
                long size1 = attrs1.size();
                if (size1 <= 0) {
                    throw new IllegalArgumentException("Configured Excel file is empty (0 bytes): " + filePath.getFileName());
                }

                // Short stability check to ensure file is not mid-copy
                if (attempt == 1) {
                    Thread.sleep(60);
                }
                BasicFileAttributes attrs2 = Files.readAttributes(filePath, BasicFileAttributes.class);
                if (attrs2.size() != size1 || !attrs2.lastModifiedTime().equals(attrs1.lastModifiedTime())) {
                    throw new IOException("File is currently being modified or copied: " + filePath.getFileName());
                }

                // Verify file is not exclusively locked by another process and read fresh bytes
                try (RandomAccessFile raf = new RandomAccessFile(filePath.toFile(), "r");
                     FileChannel channel = raf.getChannel()) {
                    try (FileLock ignored = channel.tryLock(0L, Long.MAX_VALUE, true)) {
                        // Shared lock acquired
                    } catch (Exception lockEx) {
                        // On some filesystems shared lock on read-only channel may throw NonWritableChannelException;
                        // if it's OverlappingFileLockException or IOException due to OS lock, retry
                        if (lockEx instanceof IOException) {
                            throw (IOException) lockEx;
                        }
                    }
                    long length = channel.size();
                    if (length <= 0) {
                        throw new IllegalArgumentException("Configured Excel file is empty (0 bytes): " + filePath.getFileName());
                    }
                    byte[] bytes = Files.readAllBytes(filePath);
                    OffsetDateTime modifiedAt = OffsetDateTime.ofInstant(attrs2.lastModifiedTime().toInstant(), ZoneId.systemDefault());
                    OffsetDateTime createdAt = OffsetDateTime.ofInstant(attrs2.creationTime().toInstant(), ZoneId.systemDefault());
                    return new FileSnapshot(bytes, bytes.length, modifiedAt, createdAt, sha256(bytes));
                }
            } catch (IllegalArgumentException e) {
                throw e;
            } catch (Exception e) {
                lastError = e;
                if (attempt < maxAttempts) {
                    try {
                        Thread.sleep(150L * attempt);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
        throw new IllegalStateException("File '" + filePath.getFileName() + "' is locked or being written by another process: "
                + (lastError != null ? lastError.getMessage() : "unreadable"));
    }

    private Set<String> resolveImportScope(AutomaticImportConfiguration cfg, String importType) {
        Set<String> userScope = null;
        if ("MANUAL".equals(importType) && currentUserService.username().isPresent()) {
            userScope = currentUserService.allowedPlants();
        }

        Set<String> configScope = null;
        if (cfg.getScopePlantName() != null && !cfg.getScopePlantName().isBlank() && !"All".equalsIgnoreCase(cfg.getScopePlantName())) {
            configScope = new HashSet<>(Set.of(cfg.getScopePlantName().trim()));
        } else if (cfg.getScopeBuCode() != null && !cfg.getScopeBuCode().isBlank() && !"All".equalsIgnoreCase(cfg.getScopeBuCode())) {
            configScope = new HashSet<>();
            for (Plant p : plantRepo.findAll()) {
                if (cfg.getScopeBuCode().equalsIgnoreCase(p.getBuCode())) {
                    configScope.add(p.getName());
                }
            }
        }

        if (userScope == null && configScope == null) {
            return null; // Full organization scope
        }
        if (userScope != null && configScope != null) {
            Set<String> intersection = new HashSet<>(userScope);
            intersection.retainAll(configScope);
            return intersection;
        }
        return userScope != null ? userScope : configScope;
    }

    // =========================================================================
    // Persistence Helpers
    // =========================================================================

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ImportHistory saveHistoryNewTx(ImportHistory h) {
        return historyRepo.save(h);
    }

    /**
     * Response for Scenario A (unchanged current file). No history row is written, but the run
     * still returns a complete DTO and updates the configuration status.
     */
    private ImportHistoryDto noChangeResult(AutomaticImportConfiguration cfg, PreparedSapFile prepared,
                                            String importType, String actor, OffsetDateTime startedAt,
                                            OffsetDateTime completedAt, long durationMs) {
        ImportHistory transientResult = new ImportHistory();
        transientResult.setId(cfg.getCurrentFileHistoryId());
        transientResult.setConfigurationId(cfg.getId());
        transientResult.setFileName(prepared.fileName());
        transientResult.setFilePath(prepared.filePath().toString());
        if (prepared.snapshot() != null) {
            transientResult.setFileSize(prepared.snapshot().size());
            transientResult.setFileModifiedAt(prepared.snapshot().modifiedAt());
            transientResult.setFileSha256(prepared.snapshot().sha256());
            transientResult.setNewFileSha256(prepared.snapshot().sha256());
        }
        transientResult.setPreviousFileSha256(prepared.previousSha256());
        transientResult.setFileReplaced(false);
        transientResult.setFileEvent(EVENT_NO_CHANGE);
        transientResult.setImportType(importType);
        transientResult.setImportStartedAt(startedAt);
        transientResult.setImportCompletedAt(completedAt);
        transientResult.setStatus("SKIPPED");
        transientResult.setErrorMessage(MESSAGE_NO_CHANGE);
        transientResult.setExecutedBy(actor);
        transientResult.setExecutionDuration(durationMs);
        return toHistoryDto(transientResult);
    }

    /**
     * Persists the lifecycle of the physical file currently in the SAP folder. This is separate
     * from import_history so a new file with a previously-seen SHA-256 is still detected.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persistCurrentFileLifecycleNewTx(Long configId, String event, Path filePath,
                                                  FileSnapshot fileSnap, OffsetDateTime observedAt,
                                                  Long historyId, boolean processed) {
        configRepo.findById(configId).ifPresent(c -> {
            if (EVENT_NONE.equals(event)) {
                c.setCurrentFilePresent(false);
                c.setCurrentFileProcessedAt(observedAt);
            } else if (fileSnap != null) {
                c.setCurrentFilePresent(true);
                c.setCurrentFilePath(filePath.toString());
                c.setCurrentFileSha256(fileSnap.sha256());
                c.setCurrentFileSize(fileSnap.size());
                c.setCurrentFileModifiedAt(fileSnap.modifiedAt());
                c.setCurrentFileCreatedAt(fileSnap.createdAt());
                if (processed) {
                    c.setCurrentFileProcessedAt(observedAt);
                    if (historyId != null) c.setCurrentFileHistoryId(historyId);
                } else if (c.getCurrentFileProcessedAt() == null) {
                    c.setCurrentFileProcessedAt(observedAt);
                }
            }
            c.setUpdatedAt(observedAt);
            configRepo.save(c);
        });
    }

    /** Legacy lock setter kept for compatibility; execution uses the atomic variant below. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void acquireDbLockNewTx(Long configId, String actor, OffsetDateTime now) {
        configRepo.findById(configId).ifPresent(c -> {
            c.setLockAcquiredAt(now);
            c.setLockedBy(actor);
            c.setLastExecutionAt(now);
            c.setLastImportStatus("RUNNING");
            configRepo.save(c);
        });
    }

    /**
     * Atomically claims the import lock under a pessimistic database lock so scheduler
     * and manual triggers on different application instances cannot import together.
     */
    public boolean tryAcquireDbLockNewTx(Long configId, String actor, OffsetDateTime now) {
        return configRepo.claimLock(configId, actor, now, now.minusMinutes(LOCK_TIMEOUT_MINUTES)) == 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finalizeConfigAfterRunNewTx(
            Long configId,
            boolean success,
            OffsetDateTime completedAt,
            FileSnapshot fileSnap,
            String status,
            String message) {
        configRepo.findById(configId).ifPresent(c -> {
            c.setLastExecutionAt(completedAt);
            if (c.getFirstExecutionAt() == null) {
                c.setFirstExecutionAt(completedAt);
            }
            if (success) {
                c.setLastSuccessfulImportAt(completedAt);
                if (fileSnap != null) {
                    c.setLastImportedFileModifiedAt(fileSnap.modifiedAt());
                    c.setLastImportedFileSize(fileSnap.size());
                    c.setLastImportedFileSha256(fileSnap.sha256());
                }
            }
            if (c.isEnabled()) {
                c.setNextExecutionAt(nextEnabledRun(c, scheduleRows(c.getId()), completedAt));
            } else {
                c.setNextExecutionAt(null);
            }
            c.setLastImportStatus(status);
            c.setLastImportMessage(truncate(message, 2000));
            c.setUpdatedAt(completedAt);
            AutomaticImportConfiguration saved = configRepo.save(c);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void releaseDbLockNewTx(Long configId) {
        configRepo.findById(configId).ifPresent(c -> {
            c.setLockAcquiredAt(null);
            c.setLockedBy(null);
            configRepo.save(c);
        });
    }

    private AutomaticImportConfiguration getOrCreateConfigEntity(Long organizationId) {
        Long orgId = organizationId != null ? organizationId : 1L;
        return configRepo.findByOrganizationId(orgId).orElseGet(() -> {
            AutomaticImportConfiguration c = defaultTransientConfig(orgId);
            return configRepo.save(c);
        });
    }

    private AutomaticImportConfiguration defaultTransientConfig(Long organizationId) {
        AutomaticImportConfiguration c = new AutomaticImportConfiguration();
        c.setOrganizationId(organizationId != null ? organizationId : 1L);
        c.setEnabled(false);
        c.setConfiguredFolderPath(defaultFolder);
        c.setConfiguredFileName(defaultFile);
        c.setConfiguredFilePath(defaultFolder + "\\" + defaultFile);
        c.setImportFrequencyHours(defaultFrequencyHours);
        c.setScheduledStartTime(defaultStartTime);
        c.setTimezone("Asia/Kolkata");
        c.setImportMode(MODE_UPSERT);
        c.setSkipUnchangedFile(true);
        c.setLastImportStatus("DISABLED");
        c.setCreatedBy("system");
        return c;
    }

    private String currentUsernameOrSystem() {
        try {
            return currentUserService.username().orElse("system");
        } catch (Exception e) {
            return "system";
        }
    }

    private String normalizeAutomaticImportMode(String requested) {
        // The scheduler always uses the same "update existing & add new" import path.
        if (requested == null || requested.isBlank()) return MODE_UPSERT;
        String value = requested.trim().toUpperCase(Locale.ROOT);
        if (value.equals(MODE_UPSERT) || value.equals("REPLACE") || value.equals(MODE_REPLACE_IN_SCOPE) || value.equals("ADD")) {
            return MODE_UPSERT;
        }
        throw new IllegalArgumentException("Unsupported importMode '" + requested
                + "'. Automatic import supports update existing & add new only.");
    }

    private static void validateStartTime(String startTime) {
        try {
            LocalTime.parse(startTime);
        } catch (DateTimeParseException | NullPointerException e) {
            throw new IllegalArgumentException("scheduledStartTime must be a valid HH:mm time (e.g. 06:00)");
        }
    }

    /** Next occurrence of the configured start time, stepped by the persisted frequency. */
    private OffsetDateTime nextExecutionAt(OffsetDateTime from, String startTime, int frequencyHours) {
        String time = startTime != null && !startTime.matches("\\d{2}:\\d{2}") ? defaultStartTime : startTime;
        if (time == null || time.isBlank()) time = defaultStartTime;
        LocalTime localTime;
        try {
            localTime = LocalTime.parse(time);
        } catch (DateTimeParseException e) {
            localTime = LocalTime.of(6, 0);
        }
        ZoneId zone;
        try {
            zone = ZoneId.of(schedulerZone);
        } catch (RuntimeException e) {
            zone = ZoneId.systemDefault();
        }
        ZonedDateTime candidate = ZonedDateTime.of(from.atZoneSameInstant(zone).toLocalDate(), localTime, zone);
        int hours = Math.max(1, frequencyHours);
        while (!candidate.toInstant().isAfter(from.toInstant())) {
            candidate = candidate.plusHours(hours);
        }
        return candidate.toOffsetDateTime();
    }

    private static String sha256(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 digest is unavailable", e);
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) return null;
        return value.length() > max ? value.substring(0, max) : value;
    }

    private static boolean containsTraversal(String path) {
        if (path == null) return false;
        String normalized = path.replace('/', '\\');
        return normalized.contains("..\\") || normalized.contains("\\..") || normalized.equals("..");
    }

    private static Path validateSyntaxPath(String rawPath) {
        try {
            return Paths.get(rawPath);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Invalid file system path: " + rawPath);
        }
    }

    private ImportHistory latestHistory(AutomaticImportConfiguration c) {
        if (c == null || c.getId() == null) return null;
        return historyRepo.findFirstByConfigurationIdOrderByImportStartedAtDesc(c.getId()).orElse(null);
    }

    private static String uiImportMode(String code) {
        if (code == null || MODE_UPSERT.equalsIgnoreCase(code)) return "upsert";
        if ("REPLACE".equalsIgnoreCase(code) || MODE_REPLACE_IN_SCOPE.equalsIgnoreCase(code)) return "replace";
        if ("ADD".equalsIgnoreCase(code)) return "add";
        return "upsert";
    }

    private static String statusCode(AutomaticImportConfiguration c) {
        String status = c.getLastImportStatus();
        if (status == null || status.isBlank() || "IDLE".equalsIgnoreCase(status)) {
            status = c.isEnabled() ? "WAITING_FOR_NEXT_IMPORT" : "DISABLED";
        } else {
            status = status.toUpperCase(Locale.ROOT);
        }
        if (!c.isEnabled() && "WAITING_FOR_NEXT_IMPORT".equals(status)) {
            status = "DISABLED";
        }
        return status;
    }

    private static String uiStatus(AutomaticImportConfiguration c, String code) {
        if (c.getConfiguredFolderPath() == null || c.getConfiguredFolderPath().isBlank()
                || c.getConfiguredFileName() == null || c.getConfiguredFileName().isBlank()) {
            return "Not Configured";
        }
        return switch (code) {
            case "RUNNING" -> "Import Running";
            case "FAILED" -> "Import Failed";
            case "SUCCESS" -> "Import Successful";
            case "SKIPPED", "WAITING_FOR_NEXT_IMPORT" -> "Waiting for Next Import";
            default -> c.isEnabled() ? "Waiting for Next Import" : "Disabled";
        };
    }

    private AutomaticImportConfigDto toConfigDto(AutomaticImportConfiguration c) {
        ImportHistory last = latestHistory(c);
        String importModeCode = c.getImportMode() == null ? MODE_UPSERT : c.getImportMode().toUpperCase(Locale.ROOT);
        String startTime = c.getScheduledStartTime() != null && !c.getScheduledStartTime().isBlank()
                ? c.getScheduledStartTime() : defaultStartTime;
        return new AutomaticImportConfigDto(
                c.getId(),
                c.getOrganizationId(),
                c.isEnabled(),
                c.getConfiguredFolderPath(),
                c.getConfiguredFileName(),
                c.getConfiguredFilePath(),
                c.getImportFrequencyHours(),
                uiImportMode(importModeCode),
                c.isSkipUnchangedFile(),
                c.getScopeBuCode(),
                c.getScopePlantName(),
                c.getFirstExecutionAt(),
                c.getLastExecutionAt(),
                c.getLastSuccessfulImportAt(),
                c.getNextExecutionAt(),
                c.getLastImportStatus(),
                c.getLastImportMessage(),
                c.getCreatedAt(),
                c.getUpdatedAt(),
                c.getCreatedBy(),
                c.getUpdatedBy(),
                startTime,
                c.getLastImportedFileSha256(),
                c.getConfiguredFolderPath(),
                c.getConfiguredFileName(),
                c.getImportFrequencyHours(),
                startTime,
                isDynamicFileName(c.getConfiguredFileName()) ? "AUTO" : "SAPSTOCK",
                last != null && last.getFileModifiedAt() != null ? last.getFileModifiedAt().toString() : null,
                last != null ? last.getFileSize() : null,
                importModeCode,
                c.getTimezone()
        );
    }

    private AutomaticImportStatusDto toStatusDto(AutomaticImportConfiguration c) {
        ImportHistory last = latestHistory(c);
        String code = statusCode(c);
        String uiStatus = uiStatus(c, code);
        String importModeCode = c.getImportMode() == null ? MODE_UPSERT : c.getImportMode().toUpperCase(Locale.ROOT);
        String startTime = c.getScheduledStartTime() != null && !c.getScheduledStartTime().isBlank()
                ? c.getScheduledStartTime() : defaultStartTime;
        boolean configured = c.getConfiguredFolderPath() != null && !c.getConfiguredFolderPath().isBlank()
                && c.getConfiguredFileName() != null && !c.getConfiguredFileName().isBlank();
        int frequency = c.getImportFrequencyHours();
        String fileHash = last != null && last.getFileSha256() != null
                ? last.getFileSha256() : c.getLastImportedFileSha256();
        OffsetDateTime next = c.isEnabled()
                ? nextEnabledRun(c, scheduleRows(c.getId()), OffsetDateTime.now())
                : null;
        return new AutomaticImportStatusDto(
                c.isEnabled(),
                uiStatus,
                c.getConfiguredFolderPath(),
                c.getConfiguredFileName(),
                c.getConfiguredFilePath(),
                frequency,
                uiImportMode(importModeCode),
                c.getFirstExecutionAt(),
                c.getLastExecutionAt(),
                c.getLastSuccessfulImportAt(),
                next,
                c.getLastImportMessage(),
                configured,
                code,
                c.getConfiguredFolderPath(),
                c.getConfiguredFileName(),
                frequency,
                startTime,
                startTime,
                frequency == 24 ? "Every 24 Hours" : "Every " + frequency + " Hours",
                last != null ? last.getFileName() : null,
                last != null ? last.getFileSize() : null,
                last != null ? last.getFileModifiedAt() : null,
                fileHash,
                code,
                c.getLastExecutionAt(),
                c.getLastSuccessfulImportAt(),
                "FAILED".equals(code) ? c.getLastImportMessage() : null,
                last == null ? 0 : last.getRecordsRead(),
                last == null ? 0 : (last.getRecordsInserted() > 0 ? last.getRecordsInserted() : last.getAddedRecords()),
                last == null ? 0 : last.getRecordsUpdated(),
                last == null ? 0 : (last.getRecordsSkipped() > 0 ? last.getRecordsSkipped() : last.getFailedRecords()),
                next,
                importModeCode
        );
    }

    private ImportHistoryDto toHistoryDto(ImportHistory h) {
        int recordsRead = h.getRecordsRead() > 0 ? h.getRecordsRead() : h.getTotalRecords();
        int recordsInserted = h.getRecordsInserted() > 0 ? h.getRecordsInserted() : h.getAddedRecords();
        int recordsUpdated = h.getRecordsUpdated() > 0 ? h.getRecordsUpdated() : h.getUpdatedRecords();
        int recordsSkipped = h.getRecordsSkipped() > 0 ? h.getRecordsSkipped() : h.getFailedRecords();
        return new ImportHistoryDto(
                h.getId(),
                h.getConfigurationId(),
                h.getFileName(),
                h.getFilePath(),
                h.getFileSize(),
                h.getFileModifiedAt(),
                h.getImportType(),
                h.getImportStartedAt(),
                h.getImportCompletedAt(),
                h.getTotalRecords(),
                h.getSuccessfulRecords(),
                h.getFailedRecords(),
                h.getAddedRecords(),
                h.getUpdatedRecords(),
                h.getStatus(),
                h.getErrorMessage(),
                h.getExecutedBy(),
                h.getExecutionDuration(),
                h.getImportCompletedAt() == null ? h.getImportStartedAt() : h.getImportCompletedAt(),
                h.getErrorMessage(),
                h.getFileSha256(),
                h.getFileModifiedAt(),
                h.getImportStartedAt(),
                h.getImportCompletedAt(),
                recordsRead,
                recordsInserted,
                recordsUpdated,
                recordsSkipped,
                h.getPreviousFileSha256(),
                h.getNewFileSha256() != null ? h.getNewFileSha256() : h.getFileSha256(),
                h.isFileReplaced(),
                h.getFileEvent(),
                eventStatus(h)
        );
    }

    /** Clear run outcome derived from the persisted detection event and import status. */
    private static String eventStatus(ImportHistory history) {
        String status = history.getStatus() == null ? "" : history.getStatus().toUpperCase(Locale.ROOT);
        if (status.contains("FAIL") || status.contains("ERROR")) return EVENT_IMPORT_FAILED;
        if (status.contains("SUCCESS") || "OK".equals(status)) return EVENT_IMPORT_SUCCESS;
        if (EVENT_NO_CHANGE.equalsIgnoreCase(history.getFileEvent())) return EVENT_NO_CHANGE;
        if (EVENT_NEW_FILE.equalsIgnoreCase(history.getFileEvent())
                || EVENT_REPLACED.equalsIgnoreCase(history.getFileEvent())) {
            return history.getFileEvent().toUpperCase(Locale.ROOT);
        }
        if (EVENT_NONE.equalsIgnoreCase(history.getFileEvent())) return EVENT_NONE;
        return status.contains("SKIP") ? EVENT_NO_CHANGE : EVENT_NONE;
    }
}
