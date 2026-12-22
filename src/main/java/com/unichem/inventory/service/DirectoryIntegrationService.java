package com.unichem.inventory.service;

import com.unichem.inventory.domain.AppUser;
import com.unichem.inventory.domain.DirectoryConfiguration;
import com.unichem.inventory.domain.DirectorySyncHistory;
import com.unichem.inventory.dto.Dtos.DirectoryConfigRequest;
import com.unichem.inventory.dto.Dtos.DirectoryConfigResponse;
import com.unichem.inventory.dto.Dtos.DirectoryImportResponse;
import com.unichem.inventory.dto.Dtos.DirectorySyncHistoryResponse;
import com.unichem.inventory.dto.Dtos.DirectoryTestResponse;
import com.unichem.inventory.dto.Dtos.UserCreated;
import com.unichem.inventory.dto.Dtos.UserRequest;
import com.unichem.inventory.repo.AppRoleRepository;
import com.unichem.inventory.repo.AppUserRepository;
import com.unichem.inventory.repo.DirectoryConfigurationRepository;
import com.unichem.inventory.repo.DirectorySyncHistoryRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import javax.naming.Context;
import javax.naming.NamingEnumeration;
import javax.naming.NamingException;
import javax.naming.PartialResultException;
import javax.naming.directory.Attribute;
import javax.naming.directory.Attributes;
import javax.naming.directory.InitialDirContext;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.Control;
import javax.naming.ldap.InitialLdapContext;
import javax.naming.ldap.LdapContext;
import javax.naming.ldap.PagedResultsControl;
import javax.naming.ldap.PagedResultsResponseControl;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Directory Integration: LDAP/AD configuration (encrypted bind credential), LDAP
 * connection test, and AD CSV export import/synchronization into application users.
 * Reuses UserService provisioning (temporary password + audit) for new users and
 * updates existing users in place without overwriting manually assigned roles.
 */
@Service
@RequiredArgsConstructor
public class DirectoryIntegrationService {
    private static final Logger log = LoggerFactory.getLogger(DirectoryIntegrationService.class);
    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final Set<String> ALLOWED_MIME = Set.of(
            "text/csv", "application/csv", "text/comma-separated-values",
            "text/plain", "application/vnd.ms-excel", "application/octet-stream");
    private static final String TRIGGER_MANUAL = "Manual";
    private static final String TRIGGER_SCHEDULED = "Scheduled";

    private static final Map<String, Set<String>> HEADER_ALIASES = Map.ofEntries(
            Map.entry("upn", Set.of("userprincipalname", "upn", "userprincipal", "principalname")),
            Map.entry("sam", Set.of("samaccountname", "samaccount", "username", "accountname", "logonname")),
            Map.entry("displayName", Set.of("displayname", "name", "fullname", "cn", "display")),
            Map.entry("givenName", Set.of("givenname", "firstname", "first", "gn")),
            Map.entry("surname", Set.of("surname", "sn", "lastname", "last", "familyname")),
            Map.entry("email", Set.of("email", "mail", "emailaddress", "emailaddresses")),
            Map.entry("enabled", Set.of("enabled", "accountenabled", "isenabled", "active")),
            Map.entry("uac", Set.of("useraccountcontrol", "uac")),
            Map.entry("department", Set.of("department", "dept", "departmentname")),
            Map.entry("title", Set.of("title", "jobtitle", "designation")),
            Map.entry("dn", Set.of("distinguishedname", "dn")),
            Map.entry("memberOf", Set.of("memberof", "member", "groups", "groupmembership", "memberofdn")),
            Map.entry("guid", Set.of("objectguid", "objectid", "guid", "objectuuid", "immutableid"))
    );

    private final DirectoryConfigurationRepository configurations;
    private final DirectorySyncHistoryRepository syncHistory;
    private final AppUserRepository users;
    private final AppRoleRepository roles;
    private final UserService userService;
    private final AuditService audit;
    private final CurrentUserService current;
    private final DirectoryEncryptionService encryption;

    // ------------------------------------------------------------ configuration

    public DirectoryConfigResponse getConfiguration() {
        return toResponse(configurations.findFirstByOrderByIdAsc().orElse(null));
    }

    @Transactional
    public DirectoryConfigResponse saveConfiguration(DirectoryConfigRequest req) {
        if (req == null || req.directoryType() == null || req.directoryType().isBlank()) {
            throw new IllegalArgumentException("Directory type is required");
        }
        String defaultRole = trim(req.defaultRole());
        if (defaultRole != null && !roles.existsById(defaultRole)) {
            throw new IllegalArgumentException("Unknown default role");
        }
        DirectoryConfiguration cfg = configurations.findFirstByOrderByIdAsc().orElseGet(DirectoryConfiguration::new);
        boolean isNew = cfg.getId() == null;
        String username = currentUsername();
        if (isNew) {
            cfg.setCreatedAt(OffsetDateTime.now());
            cfg.setCreatedBy(username);
        }
        cfg.setDirectoryType(req.directoryType().trim().toUpperCase(Locale.ROOT));
        cfg.setDomainOrTenant(trim(req.domainOrTenant()));
        cfg.setLdapServerEndpoint(trim(req.ldapServerEndpoint()));
        cfg.setBaseDn(trim(req.baseDn()));
        cfg.setGroupFilter(trim(req.groupFilter()));
        cfg.setDefaultRole(defaultRole);
        cfg.setAuthenticationType(req.authenticationType() == null || req.authenticationType().isBlank()
                ? "SIMPLE" : req.authenticationType().trim().toUpperCase(Locale.ROOT));
        cfg.setBindUsername(trim(req.bindUsername()));
        if (req.bindPassword() != null && !req.bindPassword().isBlank()) {
            cfg.setEncryptedBindPassword(encryption.encrypt(req.bindPassword()));
        }
        cfg.setAllowRegisteredUsersOnly(Boolean.TRUE.equals(req.allowRegisteredUsersOnly()));
        cfg.setEnabled(Boolean.TRUE.equals(req.enabled()));
        cfg.setUpdatedAt(OffsetDateTime.now());
        cfg.setUpdatedBy(username);
        DirectoryConfiguration saved = configurations.save(cfg);
        log.info("Directory configuration updated: directoryType={}, endpoint={}, enabled={}",
                saved.getDirectoryType(), saved.getLdapServerEndpoint(), saved.getEnabled());
        audit.log("Directory configuration updated",
                "type=" + saved.getDirectoryType() + ", endpoint=" + saved.getLdapServerEndpoint()
                        + ", defaultRole=" + saved.getDefaultRole() + ", enabled=" + saved.getEnabled(),
                "directory", String.valueOf(saved.getId()), null);
        return toResponse(saved);
    }

    private DirectoryConfigResponse toResponse(DirectoryConfiguration c) {
        if (c == null) {
            return new DirectoryConfigResponse(null, "LDAP", null, null, null, null, null, "SIMPLE",
                    null, false, false, false, null, null, null, null);
        }
        boolean pwdConfigured = c.getEncryptedBindPassword() != null && !c.getEncryptedBindPassword().isBlank();
        return new DirectoryConfigResponse(c.getId(), c.getDirectoryType(), c.getDomainOrTenant(),
                c.getLdapServerEndpoint(), c.getBaseDn(), c.getGroupFilter(), c.getDefaultRole(),
                c.getAuthenticationType(), c.getBindUsername(), pwdConfigured,
                Boolean.TRUE.equals(c.getAllowRegisteredUsersOnly()), Boolean.TRUE.equals(c.getEnabled()),
                c.getCreatedAt(), c.getUpdatedAt(), c.getCreatedBy(), c.getUpdatedBy());
    }

    // ------------------------------------------------------------ LDAP test connection

    public DirectoryTestResponse testConnection() {
        DirectoryConfiguration cfg = configurations.findFirstByOrderByIdAsc().orElse(null);
        if (cfg == null) {
            return new DirectoryTestResponse(false, "Directory not configured", "LDAP_CONFIGURATION_ERROR");
        }
        String endpoint = str(cfg.getLdapServerEndpoint());
        String baseDn = str(cfg.getBaseDn());
        String bindUser = str(cfg.getBindUsername());
        boolean sslEnabled = endpoint.toLowerCase(Locale.ROOT).startsWith("ldaps://");
        log.info("Directory connection test started: directoryType={}, endpoint={}, baseDn={}, sslEnabled={}, bindConfigured={}",
                cfg.getDirectoryType(), endpoint, baseDn, sslEnabled, !bindUser.isBlank());
        if (!"LDAP".equalsIgnoreCase(str(cfg.getDirectoryType()))) {
            audit.log("Directory connection test failed", "type=" + cfg.getDirectoryType(), "directory", String.valueOf(cfg.getId()), null);
            return new DirectoryTestResponse(false, "Connection test is only supported for LDAP directory type", "LDAP_CONFIGURATION_ERROR");
        }
        if (endpoint.isBlank() || baseDn.isBlank()) {
            audit.log("Directory connection test failed", "endpoint/baseDn incomplete", "directory", String.valueOf(cfg.getId()), null);
            return new DirectoryTestResponse(false, "LDAP configuration incomplete: endpoint and Base DN are required", "LDAP_CONFIGURATION_ERROR");
        }
        InitialDirContext ctx = null;
        try {
            Hashtable<String, String> env = new Hashtable<>();
            env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
            env.put(Context.PROVIDER_URL, normalizeEndpoint(endpoint));
            env.put("com.sun.jndi.ldap.connect.timeout", "5000");
            env.put("com.sun.jndi.ldap.read.timeout", "5000");
            env.put("java.naming.referral.ignore", "true");
            if (bindUser.isBlank()) {
                env.put(Context.SECURITY_AUTHENTICATION, "none");
            } else {
                String bindPassword = encryption.decrypt(cfg.getEncryptedBindPassword());
                if (bindPassword == null || bindPassword.isBlank()) {
                    audit.log("Directory connection test failed", "bind password missing", "directory", String.valueOf(cfg.getId()), null);
                    return new DirectoryTestResponse(false, "LDAP bind password is not configured. Enter the bind password and save the directory configuration.", "LDAP_CONFIGURATION_ERROR");
                }
                env.put(Context.SECURITY_AUTHENTICATION, "simple");
                env.put(Context.SECURITY_PRINCIPAL, bindUser);
                env.put(Context.SECURITY_CREDENTIALS, bindPassword);
            }
            ctx = new InitialDirContext(env);
            // Lightweight search against Base DN to verify bind + Base DN + search (lookup alone can fail on referrals/AD anonymous restrictions).
            SearchControls controls = new SearchControls();
            controls.setSearchScope(SearchControls.OBJECT_SCOPE);
            controls.setCountLimit(1);
            controls.setReturningAttributes(new String[] {"dn"});
            controls.setTimeLimit(5000);
            NamingEnumeration<?> baseResults = ctx.search(baseDn, "(objectClass=*)", controls);
            if (baseResults.hasMore()) {
                baseResults.next();
            }
            baseResults.close();
            if (!str(cfg.getGroupFilter()).isBlank()) {
                SearchControls groupControls = new SearchControls();
                groupControls.setSearchScope(SearchControls.SUBTREE_SCOPE);
                groupControls.setCountLimit(1);
                groupControls.setReturningAttributes(new String[] {"cn"});
                groupControls.setTimeLimit(5000);
                NamingEnumeration<?> results = ctx.search(baseDn,
                        "(&(objectClass=group)(cn=" + escapeLdapFilter(cfg.getGroupFilter().trim()) + "))", groupControls);
                boolean found = results.hasMore();
                results.close();
                if (!found) {
                    audit.log("Directory connection test failed", "configured group not found", "directory", String.valueOf(cfg.getId()), null);
                    return new DirectoryTestResponse(false, "LDAP connected, but configured group was not found in the Base DN", "INVALID_BASE_DN");
                }
            }
            log.info("Directory connection successful: endpoint={}, baseDn={}", endpoint, baseDn);
            audit.log("Directory connection test successful", "endpoint=" + endpoint, "directory", String.valueOf(cfg.getId()), null);
            return new DirectoryTestResponse(true, "LDAP connection successful", null);
        } catch (Exception e) {
            String errorType = classifyLdapError(e);
            String detail = rootCauseMessage(e);
            log.warn("Directory connection test failed: directoryType=LDAP, endpoint={}, baseDn={}, errorType={}, exceptionType={}, rootCause={}",
                    endpoint, baseDn, errorType, e.getClass().getSimpleName(), detail);
            audit.log("Directory connection test failed", "endpoint=" + endpoint + ", errorType=" + errorType, "directory", String.valueOf(cfg.getId()), null);
            return new DirectoryTestResponse(false, userMessageForLdapError(errorType, detail), errorType);
        } finally {
            if (ctx != null) {
                try { ctx.close(); } catch (Exception ignored) { }
            }
        }
    }

    // ------------------------------------------------------------ CSV import

    public DirectoryImportResponse importUsers(MultipartFile file, boolean deactivateMissing) {
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("CSV file is required");
        String fileName = sanitizeFileName(file.getOriginalFilename());
        if (!fileName.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw new IllegalArgumentException("Only CSV files are accepted");
        }
        if (file.getSize() > MAX_FILE_BYTES) throw new IllegalArgumentException("CSV file exceeds maximum size of 10 MB");
        String mime = file.getContentType();
        if (mime != null && !mime.isBlank() && !ALLOWED_MIME.contains(mime.split(";")[0].trim().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Invalid file type; a CSV file is required");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw new IllegalArgumentException("Unable to read uploaded CSV file");
        }
        String hash = sha256Hex(bytes);
        log.info("AD import started: fileName={}, sha256={}, size={}", fileName, hash, bytes.length);

        List<List<String>> rows;
        try {
            rows = AdCsvParser.parse(bytes);
        } catch (Exception e) {
            return failImport(fileName, hash, bytes.length, 0, "Invalid CSV file: " + safeReason(e));
        }
        Map<String, Integer> cols = headerIndex(rows.get(0));
        boolean hasStableId = cols.containsKey("guid") || cols.containsKey("upn") || cols.containsKey("sam") || cols.containsKey("email");
        if (!hasStableId) {
            return failImport(fileName, hash, bytes.length, Math.max(0, rows.size() - 1),
                    "Missing required CSV headers: expected at least one of ObjectGUID/ObjectId, UserPrincipalName, SamAccountName, Email");
        }

        return processRows(fileName, hash, bytes.length, rows, cols, deactivateMissing, TRIGGER_MANUAL);
    }

    /**
     * Shared create/update pipeline for CSV uploads and scheduled LDAP synchronisation:
     * matches by AD GUID/UPN/SAM/email, creates users through {@link UserService},
     * updates existing users without overwriting roles, optionally deactivates missing users.
     */
    private DirectoryImportResponse processRows(String fileName, String hash, long size, List<List<String>> rows,
                                                Map<String, Integer> cols, boolean deactivateMissing, String trigger) {
        if (syncHistory.existsByFileHashAndStatus(hash, "IMPORTED")) {
            int prevTotal = syncHistory.findFirstByFileHashAndStatusOrderByStartedAtDescIdDesc(hash, "IMPORTED")
                    .map(h -> h.getTotalRecords() == null ? 0 : h.getTotalRecords()).orElse(0);
            DirectorySyncHistory skipped = newHistory(fileName, hash, size, trigger);
            skipped.setStatus("SKIPPED");
            skipped.setMessage("File version already imported");
            skipped.setTotalRecords(prevTotal);
            skipped.setCompletedAt(OffsetDateTime.now());
            syncHistory.save(skipped);
            log.info("AD import skipped (already imported): fileName={}, sha256={}", fileName, hash);
            audit.log("AD directory import skipped", fileName + ": File version already imported", "directory-import", fileName, null);
            return new DirectoryImportResponse("SKIPPED", fileName, prevTotal, 0, 0, 0, 0, 0, "File version already imported");
        }

        DirectoryConfiguration cfg = configurations.findFirstByOrderByIdAsc().orElse(null);
        String groupFilter = cfg == null ? null : trim(cfg.getGroupFilter());
        boolean allowRegisteredOnly = cfg != null && Boolean.TRUE.equals(cfg.getAllowRegisteredUsersOnly());
        String defaultRole = null;
        String defaultRoleError = null;
        try {
            defaultRole = resolveDefaultRole(cfg);
        } catch (IllegalArgumentException e) {
            defaultRoleError = e.getMessage();
        }

        DirectorySyncHistory history = newHistory(fileName, hash, size, trigger);
        history.setStatus("PROCESSING");
        history = syncHistory.save(history);

        int total = Math.max(0, rows.size() - 1);
        int created = 0, updated = 0, skipped = 0, deactivated = 0, failed = 0;
        Set<String> importedKeys = new HashSet<>();
        List<String> errors = new ArrayList<>();

        for (int i = 1; i < rows.size(); i++) {
            List<String> row = rows.get(i);
            int rowNum = i + 1;
            try {
                String guid = cell(row, cols, "guid");
                String upn = cell(row, cols, "upn");
                String sam = cell(row, cols, "sam");
                String email = cell(row, cols, "email");
                String displayName = cell(row, cols, "displayName");
                String givenName = cell(row, cols, "givenName");
                String surname = cell(row, cols, "surname");
                String department = cell(row, cols, "department");
                String title = cell(row, cols, "title");
                String memberOf = cell(row, cols, "memberOf");

                if (guid.isBlank() && upn.isBlank() && sam.isBlank() && email.isBlank()) {
                    failed++;
                    errors.add("Row " + rowNum + ": missing user identifier (ObjectGUID/UserPrincipalName/SamAccountName/Email)");
                    continue;
                }
                addKey(importedKeys, "guid", guid);
                addKey(importedKeys, "upn", upn);
                addKey(importedKeys, "sam", sam);
                addKey(importedKeys, "email", email);

                if (groupFilter != null && !isGroupMember(memberOf, groupFilter)) {
                    skipped++;
                    continue;
                }

                Optional<AppUser> existing = findExisting(guid, upn, sam, email);

                if (allowRegisteredOnly) {
                    if (existing.isEmpty() || !existing.get().isActive()) {
                        skipped++;
                        continue;
                    }
                }

                EnabledInfo enabledInfo = parseEnabled(row, cols);

                if (existing.isEmpty()) {
                    if (defaultRoleError != null) throw new IllegalStateException(defaultRoleError);
                    String name = firstNonBlank(displayName, joinNonBlank(givenName, surname), sam, localPart(upn), localPart(email));
                    String username = usernameCandidate(sam, upn, email);
                    if (name.isBlank()) { failed++; errors.add("Row " + rowNum + ": missing display name"); continue; }
                    if (username.isBlank()) { failed++; errors.add("Row " + rowNum + ": missing username"); continue; }
                    String safeEmail = isPlausibleEmail(email) ? email : null;
                    UserRequest req = new UserRequest(name, username, safeEmail, null, null,
                            title.isBlank() ? null : title, department.isBlank() ? null : department, null,
                            defaultRole, null, true, Set.of(), Set.of(),
                            enabledInfo.known() ? enabledInfo.enabled() : true, null, List.of(),
                            "AD directory import", null);
                    UserCreated createdUser = userService.create(req);
                    if (!guid.isBlank()) {
                        users.findById(createdUser.id()).ifPresent(u -> {
                            u.setAdObjectGuid(guid);
                            users.save(u);
                        });
                    }
                    created++;
                } else {
                    AppUser u = existing.get();
                    String name = firstNonBlank(displayName, joinNonBlank(givenName, surname));
                    if (!name.isBlank()) u.setName(name);
                    if (isPlausibleEmail(email)) u.setEmail(email);
                    if (!title.isBlank()) u.setDesignation(title);
                    if (!department.isBlank()) u.setDepartment(department);
                    if (!guid.isBlank()) u.setAdObjectGuid(guid);
                    if (enabledInfo.known()) {
                        boolean keepActiveAdmin = !enabledInfo.enabled() && "admin".equals(u.getRoleCode())
                                && users.countOtherActiveAdmins(u.getId()) == 0;
                        u.setActive(keepActiveAdmin || enabledInfo.enabled());
                    }
                    users.save(u);
                    updated++;
                }
            } catch (Exception e) {
                failed++;
                errors.add("Row " + rowNum + ": " + safeReason(e));
                log.warn("AD import row failed: row={}, reason={}", rowNum, e.getClass().getSimpleName());
            }
        }

        if (deactivateMissing) {
            Long currentUserId = current.username().flatMap(users::findByUsernameIgnoreCase).map(AppUser::getId).orElse(null);
            for (AppUser u : users.findAllByAdObjectGuidIsNotNull()) {
                if (!u.isActive()) continue;
                if ("admin".equalsIgnoreCase(str(u.getRoleCode()))) continue;
                if ("admin".equalsIgnoreCase(str(u.getUsername())) || "system".equalsIgnoreCase(str(u.getUsername()))) continue;
                if (currentUserId != null && currentUserId.equals(u.getId())) continue;
                Set<String> mine = new HashSet<>();
                addKey(mine, "guid", u.getAdObjectGuid());
                addKey(mine, "sam", u.getUsername());
                addKey(mine, "email", u.getEmail());
                boolean present = mine.stream().anyMatch(importedKeys::contains)
                        || users.findLogin(u.getUsername()).map(x -> importedKeys.contains("upn:" + u.getUsername().toLowerCase(Locale.ROOT))).orElse(false);
                if (!present) {
                    u.setActive(false);
                    users.save(u);
                    deactivated++;
                    audit.log("Directory user deactivated", u.getUsername() + " not present in AD import " + fileName, "user", u.getUsername(), null);
                }
            }
        }

        boolean allFailed = total > 0 && failed == total;
        String status = allFailed ? "FAILED" : "IMPORTED";
        String message = allFailed ? "AD import failed for all records" : "AD users imported successfully";
        if (!errors.isEmpty()) {
            message = message + "; errors: " + String.join(" | ", errors.subList(0, Math.min(errors.size(), 20)));
        }
        history.setStatus(status);
        history.setMessage(message.length() > 2000 ? message.substring(0, 2000) : message);
        history.setTotalRecords(total);
        history.setCreatedCount(created);
        history.setUpdatedCount(updated);
        history.setSkippedCount(skipped);
        history.setDeactivatedCount(deactivated);
        history.setFailedCount(failed);
        history.setCompletedAt(OffsetDateTime.now());
        syncHistory.save(history);

        log.info("AD import completed: fileName={}, totalRecords={}, created={}, updated={}, skipped={}, deactivated={}, failed={}, status={}",
                fileName, total, created, updated, skipped, deactivated, failed, status);
        audit.log("AD directory import completed",
                fileName + ": total=" + total + ", created=" + created + ", updated=" + updated
                        + ", skipped=" + skipped + ", deactivated=" + deactivated + ", failed=" + failed,
                "directory-import", fileName, null);
        return new DirectoryImportResponse(status, fileName, total, created, updated, skipped, deactivated, failed,
                allFailed ? message : "AD users imported successfully");
    }

    // ------------------------------------------------------------ scheduled LDAP sync

    /**
     * Reads users directly from Active Directory over LDAP(S) and feeds them through the
     * same create/update pipeline as CSV imports. Called by the scheduled sync job.
     * Requires an enabled directory configuration with saved bind credentials.
     */
    public DirectoryImportResponse syncFromLdap(boolean deactivateMissing) {
        DirectoryConfiguration cfg = configurations.findFirstByOrderByIdAsc().orElse(null);
        if (cfg == null) {
            log.info("AD directory sync skipped: directory not configured");
            return new DirectoryImportResponse("SKIPPED", "LDAP sync", 0, 0, 0, 0, 0, 0, "Directory not configured");
        }
        if (!"LDAP".equalsIgnoreCase(str(cfg.getDirectoryType()))) {
            log.info("AD directory sync skipped: directoryType={} is not LDAP", cfg.getDirectoryType());
            return new DirectoryImportResponse("SKIPPED", "LDAP sync", 0, 0, 0, 0, 0, 0, "Directory type is not LDAP");
        }
        if (!Boolean.TRUE.equals(cfg.getEnabled())) {
            log.info("AD directory sync skipped: directory integration is disabled");
            return new DirectoryImportResponse("SKIPPED", "LDAP sync", 0, 0, 0, 0, 0, 0, "Directory integration is disabled");
        }
        String endpoint = str(cfg.getLdapServerEndpoint());
        String baseDn = str(cfg.getBaseDn());
        if (endpoint.isBlank() || baseDn.isBlank()) {
            log.info("AD directory sync skipped: endpoint or Base DN missing");
            return new DirectoryImportResponse("SKIPPED", "LDAP sync", 0, 0, 0, 0, 0, 0, "LDAP configuration incomplete: endpoint and Base DN are required");
        }

        List<List<String>> rows;
        try {
            rows = fetchLdapUsers(cfg);
        } catch (Exception e) {
            String errorType = classifyLdapError(e);
            log.warn("AD directory sync failed: endpoint={}, baseDn={}, errorType={}, exceptionType={}, rootCause={}",
                    endpoint, baseDn, errorType, e.getClass().getSimpleName(), rootCauseMessage(e));
            DirectorySyncHistory history = newHistory("LDAP sync",
                    sha256Hex((endpoint + "|" + rootCauseMessage(e)).getBytes(StandardCharsets.UTF_8)), null, TRIGGER_SCHEDULED);
            history.setStatus("FAILED");
            history.setMessage("LDAP sync failed: " + userMessageForLdapError(errorType, rootCauseMessage(e)));
            history.setFailedCount(1);
            history.setCompletedAt(OffsetDateTime.now());
            syncHistory.save(history);
            audit.log("AD directory sync failed", "endpoint=" + endpoint + ", errorType=" + errorType, "directory-sync", endpoint, null);
            return new DirectoryImportResponse("FAILED", "LDAP sync", 0, 0, 0, 0, 0, 1, history.getMessage());
        }

        byte[] csv = toCsvBytes(rows);
        String hash = sha256Hex(csv);
        Map<String, Integer> cols = headerIndex(rows.get(0));
        log.info("AD directory sync fetched users from LDAP: endpoint={}, records={}", endpoint, rows.size() - 1);
        return processRows("LDAP sync", hash, csv.length, rows, cols, deactivateMissing, TRIGGER_SCHEDULED);
    }

    /** Searches AD for user objects, paging through results; returns rows with the same headers as an AD CSV export. */
    private List<List<String>> fetchLdapUsers(DirectoryConfiguration cfg) throws Exception {
        String endpoint = normalizeEndpoint(str(cfg.getLdapServerEndpoint()));
        String baseDn = str(cfg.getBaseDn());
        String bindUser = str(cfg.getBindUsername());
        if (bindUser.isBlank()) {
            throw new javax.naming.AuthenticationException("LDAP bind username is not configured");
        }
        String bindPassword = encryption.decrypt(cfg.getEncryptedBindPassword());
        if (bindPassword == null || bindPassword.isBlank()) {
            throw new javax.naming.AuthenticationException("LDAP bind password is not configured");
        }

        Hashtable<String, String> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, endpoint);
        env.put(Context.SECURITY_AUTHENTICATION, "simple");
        env.put(Context.SECURITY_PRINCIPAL, bindUser);
        env.put(Context.SECURITY_CREDENTIALS, bindPassword);
        env.put("com.sun.jndi.ldap.connect.timeout", "10000");
        env.put("com.sun.jndi.ldap.read.timeout", "120000");
        env.put(Context.REFERRAL, "ignore");
        // objectGUID/objectSid are binary in AD; without this JNDI returns garbled strings.
        env.put("java.naming.ldap.attributes.binary", "objectGUID objectSid");

        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("ObjectGUID", "UserPrincipalName", "SamAccountName", "DisplayName", "Email",
                "Enabled", "Department", "Title", "DistinguishedName", "MemberOf", "GivenName", "Surname"));

        LdapContext ctx = new InitialLdapContext(env, null);
        try {
            SearchControls controls = new SearchControls();
            controls.setSearchScope(SearchControls.SUBTREE_SCOPE);
            controls.setReturningAttributes(new String[]{"objectGUID", "userPrincipalName", "sAMAccountName",
                    "displayName", "mail", "userAccountControl", "department", "title",
                    "distinguishedName", "memberOf", "givenName", "sn"});
            controls.setCountLimit(0);
            ctx.setRequestControls(new Control[]{new PagedResultsControl(500, Control.CRITICAL)});
            byte[] cookie;
            do {
                NamingEnumeration<SearchResult> results = ctx.search(baseDn, "(&(objectCategory=person)(objectClass=user))", controls);
                try {
                    while (true) {
                        try {
                            if (!results.hasMore()) break;
                            SearchResult sr = results.next();
                            Attributes attrs = sr.getAttributes();
                            String guid = guidValue(attrs);
                            String upn = attributeValue(attrs, "userPrincipalName");
                            String sam = attributeValue(attrs, "sAMAccountName");
                            String email = attributeValue(attrs, "mail");
                            if (guid.isBlank() && upn.isBlank() && sam.isBlank() && email.isBlank()) continue;
                            rows.add(Arrays.asList(guid, upn, sam,
                                    attributeValue(attrs, "displayName"), email, enabledValue(attrs),
                                    attributeValue(attrs, "department"), attributeValue(attrs, "title"),
                                    attributeValue(attrs, "distinguishedName"), memberOfValue(attrs),
                                    attributeValue(attrs, "givenName"), attributeValue(attrs, "sn")));
                        } catch (PartialResultException pre) {
                            break; // AD referral leftovers when referrals are ignored
                        }
                    }
                } finally {
                    results.close();
                }
                cookie = pagedCookie(ctx);
                ctx.setRequestControls(new Control[]{new PagedResultsControl(500, cookie, Control.CRITICAL)});
            } while (cookie != null && cookie.length > 0);
        } finally {
            try { ctx.close(); } catch (Exception ignored) { }
        }
        return rows;
    }

    private static String attributeValue(Attributes attrs, String name) throws NamingException {
        Attribute a = attrs.get(name);
        if (a == null || a.size() == 0) return "";
        Object v = a.get();
        return v == null ? "" : String.valueOf(v).trim();
    }

    private static String memberOfValue(Attributes attrs) throws NamingException {
        Attribute a = attrs.get("memberOf");
        if (a == null || a.size() == 0) return "";
        List<String> groups = new ArrayList<>();
        NamingEnumeration<?> values = a.getAll();
        while (values.hasMore()) {
            Object v = values.next();
            if (v != null) groups.add(String.valueOf(v));
        }
        return String.join(";", groups);
    }

    private static String enabledValue(Attributes attrs) throws NamingException {
        Attribute a = attrs.get("userAccountControl");
        if (a == null || a.size() == 0) return "True";
        try {
            long uac = Long.parseLong(String.valueOf(a.get()).replaceAll("[^0-9-]", ""));
            return (uac & 2L) == 0 ? "True" : "False"; // ACCOUNTDISABLE = bit 2
        } catch (Exception e) {
            return "True";
        }
    }

    static String guidValue(Attributes attrs) throws NamingException {
        Attribute a = attrs.get("objectGUID");
        if (a == null || a.size() == 0) return "";
        Object v = a.get();
        if (!(v instanceof byte[] b)) return v == null ? "" : String.valueOf(v).trim();
        if (b.length != 16) {
            StringBuilder hex = new StringBuilder();
            for (byte x : b) hex.append(String.format("%02x", x));
            return hex.toString();
        }
        // AD stores the GUID mixed-endian: first three fields are little-endian.
        return String.format("%02x%02x%02x%02x-%02x%02x-%02x%02x-%02x%02x-%02x%02x%02x%02x%02x%02x",
                b[3], b[2], b[1], b[0], b[5], b[4], b[7], b[6], b[8], b[9],
                b[10], b[11], b[12], b[13], b[14], b[15]);
    }

    private static byte[] pagedCookie(LdapContext ctx) throws NamingException {
        Control[] controls = ctx.getResponseControls();
        if (controls == null) return null;
        for (Control c : controls) {
            if (c instanceof PagedResultsResponseControl paged) {
                return paged.getCookie();
            }
        }
        return null;
    }

    static String csvEscape(String value) {
        if (value == null) return "";
        boolean quote = value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r");
        String escaped = value.replace("\"", "\"\"");
        return quote ? "\"" + escaped + "\"" : escaped;
    }

    static byte[] toCsvBytes(List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        for (List<String> row : rows) {
            List<String> cells = new ArrayList<>(row.size());
            for (String cell : row) cells.add(csvEscape(cell));
            sb.append(String.join(",", cells)).append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    public List<DirectorySyncHistoryResponse> getHistory() {
        return syncHistory.findTop100ByOrderByStartedAtDescIdDesc().stream().map(this::toHistoryResponse).toList();
    }

    /** Paged/filtered history matching the Angular sync-history table contract. */
    public com.unichem.inventory.dto.Dtos.DirectoryHistoryPageResponse getHistoryPage(
            String from, String to, String status, String trigger, String q, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = size <= 0 ? 20 : Math.min(size, 100);
        OffsetDateTime fromTs = parseBound(from, false);
        OffsetDateTime toTs = parseBound(to, true);
        String needle = q == null || q.isBlank() ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<DirectorySyncHistoryResponse> filtered = syncHistory.findAllByOrderByStartedAtDescIdDesc().stream()
                .filter(h -> fromTs == null || (h.getStartedAt() != null && !h.getStartedAt().isBefore(fromTs)))
                .filter(h -> toTs == null || (h.getStartedAt() != null && !h.getStartedAt().isAfter(toTs)))
                .filter(h -> status == null || status.isBlank() || status.equalsIgnoreCase(str(h.getStatus())))
                .filter(h -> trigger == null || trigger.isBlank() || trigger.equalsIgnoreCase(str(h.getTrigger())))
                .filter(h -> needle.isEmpty()
                        || str(h.getFileName()).toLowerCase(Locale.ROOT).contains(needle)
                        || str(h.getMessage()).toLowerCase(Locale.ROOT).contains(needle)
                        || str(h.getCreatedBy()).toLowerCase(Locale.ROOT).contains(needle)
                        || str(h.getStatus()).toLowerCase(Locale.ROOT).contains(needle))
                .map(this::toHistoryResponse)
                .toList();
        long total = filtered.size();
        int totalPages = total == 0 ? 1 : (int) Math.ceil((double) total / safeSize);
        int fromIdx = Math.min(safePage * safeSize, filtered.size());
        int toIdx = Math.min(fromIdx + safeSize, filtered.size());
        return new com.unichem.inventory.dto.Dtos.DirectoryHistoryPageResponse(
                filtered.subList(fromIdx, toIdx), total, safePage, safeSize, totalPages);
    }

    private DirectorySyncHistoryResponse toHistoryResponse(DirectorySyncHistory h) {
        return new DirectorySyncHistoryResponse(h.getId(), h.getFileName(), h.getFileHash(), h.getFileSize(),
                h.getTrigger(), h.getStartedAt(), h.getCompletedAt(),
                nullSafeInt(h.getTotalRecords()), nullSafeInt(h.getCreatedCount()), nullSafeInt(h.getUpdatedCount()),
                nullSafeInt(h.getSkippedCount()), nullSafeInt(h.getDeactivatedCount()), nullSafeInt(h.getFailedCount()),
                h.getStatus(), h.getMessage(), h.getCreatedBy());
    }

    private OffsetDateTime parseBound(String value, boolean endOfDay) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        try { return OffsetDateTime.parse(v); } catch (Exception ignored) { }
        try { return java.time.LocalDateTime.parse(v).atOffset(OffsetDateTime.now().getOffset()); } catch (Exception ignored) { }
        try {
            java.time.LocalDate d = java.time.LocalDate.parse(v);
            return (endOfDay ? d.atTime(23, 59, 59) : d.atStartOfDay()).atOffset(OffsetDateTime.now().getOffset());
        } catch (Exception ignored) { return null; }
    }

    // ------------------------------------------------------------ helpers

    private DirectoryImportResponse failImport(String fileName, String hash, long size, int total, String message) {
        DirectorySyncHistory h = newHistory(fileName, hash, size, TRIGGER_MANUAL);
        h.setStatus("FAILED");
        h.setMessage(message);
        h.setTotalRecords(total);
        h.setFailedCount(1);
        h.setCompletedAt(OffsetDateTime.now());
        syncHistory.save(h);
        log.warn("AD import failed: fileName={}, reason={}", fileName, message);
        audit.log("AD directory import failed", fileName + ": " + message, "directory-import", fileName, null);
        return new DirectoryImportResponse("FAILED", fileName, total, 0, 0, 0, 0, 1, message);
    }

    private DirectorySyncHistory newHistory(String fileName, String hash, Long size, String trigger) {
        DirectorySyncHistory h = new DirectorySyncHistory();
        h.setFileName(fileName);
        h.setFileHash(hash);
        h.setFileSize(size);
        h.setTrigger(trigger);
        h.setStartedAt(OffsetDateTime.now());
        h.setCreatedBy(currentUsername());
        return h;
    }

    private String resolveDefaultRole(DirectoryConfiguration cfg) {
        String configured = cfg == null ? null : trim(cfg.getDefaultRole());
        if (configured != null) {
            if (!roles.existsById(configured)) throw new IllegalArgumentException("Configured default role does not exist");
            return configured;
        }
        if (roles.existsById("viewer")) return "viewer";
        return roles.findAll().stream().map(r -> r.getCode()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("No role available for imported users"));
    }

    private Optional<AppUser> findExisting(String guid, String upn, String sam, String email) {
        if (!guid.isBlank()) {
            Optional<AppUser> byGuid = users.findByAdObjectGuidIgnoreCase(guid);
            if (byGuid.isPresent()) return byGuid;
        }
        if (!upn.isBlank()) {
            Optional<AppUser> byLogin = users.findLogin(upn);
            if (byLogin.isPresent()) return byLogin;
        }
        if (!sam.isBlank()) {
            Optional<AppUser> bySam = users.findByUsernameIgnoreCase(sam);
            if (bySam.isPresent()) return bySam;
        }
        if (!email.isBlank()) {
            Optional<AppUser> byEmail = users.findByEmailIgnoreCase(email);
            if (byEmail.isPresent()) return byEmail;
        }
        return Optional.empty();
    }

    private boolean isGroupMember(String memberOf, String group) {
        if (memberOf == null || memberOf.isBlank() || group == null || group.isBlank()) return false;
        String g = group.trim().toLowerCase(Locale.ROOT);
        String all = memberOf.toLowerCase(Locale.ROOT);
        if (all.contains("cn=" + g)) return true;
        for (String token : memberOf.split("[;|]")) {
            if (token.trim().equalsIgnoreCase(group.trim())) return true;
        }
        return false;
    }

    private record EnabledInfo(boolean known, boolean enabled) {}

    private EnabledInfo parseEnabled(List<String> row, Map<String, Integer> cols) {
        Integer enabledIdx = cols.get("enabled");
        if (enabledIdx != null) {
            String v = cell(row, cols, "enabled").trim().toLowerCase(Locale.ROOT);
            if (v.isBlank()) return new EnabledInfo(false, true);
            if (Set.of("true", "1", "yes", "y", "enabled", "active").contains(v)) return new EnabledInfo(true, true);
            if (Set.of("false", "0", "no", "n", "disabled", "inactive").contains(v)) return new EnabledInfo(true, false);
            return new EnabledInfo(false, true);
        }
        Integer uacIdx = cols.get("uac");
        if (uacIdx != null) {
            try {
                long uac = Long.parseLong(cell(row, cols, "uac").trim().replaceAll("[^0-9-]", ""));
                return new EnabledInfo(true, (uac & 2L) == 0);
            } catch (Exception ignored) {
                return new EnabledInfo(false, true);
            }
        }
        return new EnabledInfo(false, true);
    }

    private Map<String, Integer> headerIndex(List<String> header) {
        Map<String, Integer> byField = new HashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String normalized = normalizeHeader(header.get(i));
            if (normalized.isBlank()) continue;
            for (Map.Entry<String, Set<String>> e : HEADER_ALIASES.entrySet()) {
                if (e.getValue().contains(normalized) && !byField.containsKey(e.getKey())) {
                    byField.put(e.getKey(), i);
                }
            }
        }
        return byField;
    }

    private String normalizeHeader(String header) {
        if (header == null) return "";
        return header.replace("\uFEFF", "").replace("\"", "").trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private String cell(List<String> row, Map<String, Integer> cols, String field) {
        Integer idx = cols.get(field);
        if (idx == null || idx < 0 || idx >= row.size() || row.get(idx) == null) return "";
        return row.get(idx).trim();
    }

    private boolean isPlausibleEmail(String email) {
        return email != null && email.contains("@") && email.indexOf('@') > 0 && email.indexOf('.', email.indexOf('@')) > 0;
    }

    private String usernameCandidate(String sam, String upn, String email) {
        String candidate = firstNonBlank(sam, localPart(upn), localPart(email));
        return candidate;
    }

    private String localPart(String value) {
        if (value == null || value.isBlank()) return "";
        int at = value.indexOf('@');
        return at > 0 ? value.substring(0, at).trim() : value.trim();
    }

    private String joinNonBlank(String a, String b) {
        List<String> parts = new ArrayList<>();
        if (a != null && !a.isBlank()) parts.add(a.trim());
        if (b != null && !b.isBlank()) parts.add(b.trim());
        return String.join(" ", parts);
    }

    private void addKey(Set<String> keys, String prefix, String value) {
        if (value != null && !value.isBlank()) keys.add(prefix + ":" + value.trim().toLowerCase(Locale.ROOT));
    }

    private String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) return "upload.csv";
        String base = name.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.trim();
        return base.isBlank() ? "upload.csv" : base;
    }

    private String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash uploaded file");
        }
    }

    private String normalizeEndpoint(String endpoint) {
        String e = endpoint.trim();
        return e.toLowerCase(Locale.ROOT).startsWith("ldap://") || e.toLowerCase(Locale.ROOT).startsWith("ldaps://")
                ? e : "ldap://" + e;
    }

    private String escapeLdapFilter(String value) {
        return value.replace("\\", "\\5c").replace("*", "\\2a").replace("(", "\\28").replace(")", "\\29").replace("\0", "\\00");
    }

    private String safeReason(Exception e) {
        String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return msg.length() > 300 ? msg.substring(0, 300) : msg;
    }

    String classifyLdapError(Throwable e) {
        String all = collectExceptionText(e).toLowerCase(Locale.ROOT);
        Throwable cur = e;
        while (cur != null) {
            if (cur instanceof javax.naming.AuthenticationException) return "INVALID_CREDENTIALS";
            if (cur instanceof javax.naming.AuthenticationNotSupportedException) return "LDAP_CONFIGURATION_ERROR";
            if (cur instanceof javax.naming.NoPermissionException) return "INVALID_CREDENTIALS";
            if (cur instanceof javax.naming.InvalidNameException) return "INVALID_BASE_DN";
            if (cur instanceof javax.naming.NameNotFoundException) return "INVALID_BASE_DN";
            if (cur instanceof javax.naming.ServiceUnavailableException) return "LDAP_SERVER_UNAVAILABLE";
            if (cur instanceof java.net.SocketTimeoutException) return "CONNECTION_TIMEOUT";
            if (cur instanceof java.net.ConnectException) return "CONNECTION_REFUSED";
            if (cur instanceof java.net.UnknownHostException) return "CONNECTION_FAILED";
            if (cur instanceof javax.net.ssl.SSLHandshakeException
                    || cur instanceof java.security.cert.CertPathBuilderException || cur instanceof java.security.cert.CertificateException
                    || "sun.security.validator.ValidatorException".equals(cur.getClass().getName())) {
                if (all.contains("pkix") || all.contains("certpath") || all.contains("sun.security.validator") || all.contains("unable to find valid certification path")) {
                    return "CERTIFICATE_NOT_TRUSTED";
                }
                if (all.contains("hostname") || all.contains("identity") || all.contains("certificate_unknown") || all.contains("no subject alternative")) {
                    return "HOSTNAME_VERIFICATION_FAILED";
                }
                return "SSL_HANDSHAKE_FAILED";
            }
            if (cur instanceof javax.naming.CommunicationException) {
                if (all.contains("pkix") || all.contains("certpath") || all.contains("unable to find valid certification path")) return "CERTIFICATE_NOT_TRUSTED";
                if (all.contains("sslhandshake") || all.contains("handshake") || all.contains("certificate")) return "SSL_HANDSHAKE_FAILED";
                if (all.contains("connection refused")) return "CONNECTION_REFUSED";
                if (all.contains("timed out") || all.contains("timeout")) return "CONNECTION_TIMEOUT";
                if (all.contains("unknown host") || all.contains("name or service not known")) return "CONNECTION_FAILED";
            }
            cur = cur.getCause();
        }
        if (all.contains("invalid credentials") || all.contains("data 52e") || all.contains("data 532") || all.contains("data 533")
                || all.contains("data 773") || all.contains("data 775") || all.contains("acceptsecuritycontext")) return "INVALID_CREDENTIALS";
        if (all.contains("successful bind must be completed") || all.contains("inappropriate authentication") || all.contains("anonymous")) {
            return "INVALID_CREDENTIALS"; // AD/LDAP requiring authenticated bind
        }
        if (all.contains("invalid dn") || all.contains("naming violation") || all.contains("no such object")) return "INVALID_BASE_DN";
        if (all.contains("pkix") || all.contains("unable to find valid certification path")) return "CERTIFICATE_NOT_TRUSTED";
        if (all.contains("ssl") || all.contains("handshake")) return "SSL_HANDSHAKE_FAILED";
        if (all.contains("connection refused")) return "CONNECTION_REFUSED";
        if (all.contains("timed out") || all.contains("timeout")) return "CONNECTION_TIMEOUT";
        return "LDAP_CONFIGURATION_ERROR";
    }

    String collectExceptionText(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = e;
        int depth = 0;
        while (cur != null && depth < 10) {
            if (cur.getMessage() != null) sb.append(' ').append(cur.getMessage());
            sb.append(' ').append(cur.getClass().getName());
            cur = cur.getCause();
            depth++;
        }
        return sb.toString();
    }

    String rootCauseMessage(Throwable e) {
        Throwable cur = e;
        Throwable root = e;
        while (cur != null) { root = cur; cur = cur.getCause(); }
        String msg = root.getMessage();
        if (msg == null || msg.isBlank()) return root.getClass().getSimpleName();
        msg = msg.replace('\r', ' ').replace('\n', ' ').trim();
        return msg.length() > 300 ? msg.substring(0, 300) : msg;
    }

    String userMessageForLdapError(String errorType, String detail) {
        return switch (errorType) {
            case "INVALID_CREDENTIALS" -> "LDAP connection failed: invalid bind credentials or the server requires an authenticated bind.";
            case "CERTIFICATE_NOT_TRUSTED" -> "LDAP connection failed: SSL certificate is not trusted by the application.";
            case "HOSTNAME_VERIFICATION_FAILED" -> "LDAP connection failed: SSL certificate hostname does not match the configured endpoint.";
            case "SSL_HANDSHAKE_FAILED" -> "LDAP connection failed: SSL handshake failed. Check LDAPS certificate/truststore configuration.";
            case "CONNECTION_TIMEOUT" -> "LDAP connection failed: connection timed out.";
            case "CONNECTION_REFUSED" -> "LDAP connection failed: connection refused by the LDAP server.";
            case "LDAP_SERVER_UNAVAILABLE" -> "LDAP connection failed: LDAP server is unavailable.";
            case "INVALID_BASE_DN" -> "LDAP connection failed: Base DN is invalid or was not found.";
            case "CONNECTION_FAILED" -> "LDAP connection failed: unable to connect to the LDAP server.";
            default -> "LDAP connection failed: unable to connect/bind with the saved configuration.";
        };
    }

    private String currentUsername() {
        return current.username().orElse("system");
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v.trim();
        }
        return "";
    }

    private int nullSafeInt(Integer v) { return v == null ? 0 : v; }

    private String trim(String v) { return v == null || v.isBlank() ? null : v.trim(); }

    private String str(Object o) { return o == null ? "" : String.valueOf(o).trim(); }
}





