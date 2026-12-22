package com.unichem.inventory.service;

import com.unichem.inventory.domain.AppUser;
import com.unichem.inventory.domain.DirectoryConfiguration;
import com.unichem.inventory.domain.DirectorySyncHistory;
import com.unichem.inventory.dto.Dtos.DirectoryConfigRequest;
import com.unichem.inventory.dto.Dtos.UserCreated;
import com.unichem.inventory.dto.Dtos.UserRequest;
import com.unichem.inventory.repo.AppRoleRepository;
import com.unichem.inventory.repo.AppUserRepository;
import com.unichem.inventory.repo.DirectoryConfigurationRepository;
import com.unichem.inventory.repo.DirectorySyncHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import javax.naming.AuthenticationException;
import javax.naming.NamingException;
import javax.naming.AuthenticationNotSupportedException;
import javax.naming.CommunicationException;
import javax.naming.InvalidNameException;
import javax.naming.NameNotFoundException;
import javax.naming.ServiceUnavailableException;
import javax.naming.directory.InitialDirContext;
import javax.net.ssl.SSLHandshakeException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.cert.CertificateException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DirectoryIntegrationServiceTest {

    @Mock private DirectoryConfigurationRepository configurations;
    @Mock private DirectorySyncHistoryRepository syncHistory;
    @Mock private AppUserRepository users;
    @Mock private AppRoleRepository roles;
    @Mock private UserService userService;
    @Mock private AuditService audit;
    @Mock private CurrentUserService current;

    private DirectoryEncryptionService encryption;
    private DirectoryIntegrationService service;

    @BeforeEach
    void setUp() {
        encryption = new DirectoryEncryptionService(Base64.getEncoder().encodeToString(new byte[32]), "");
        service = new DirectoryIntegrationService(configurations, syncHistory, users, roles, userService, audit, current, encryption);
        when(current.username()).thenReturn(Optional.of("admin"));
        when(roles.existsById("viewer")).thenReturn(true);
        when(configurations.save(any(DirectoryConfiguration.class))).thenAnswer(inv -> {
            DirectoryConfiguration c = inv.getArgument(0);
            if (c.getId() == null) c.setId(1L);
            return c;
        });
        when(syncHistory.save(any(DirectorySyncHistory.class))).thenAnswer(inv -> {
            DirectorySyncHistory h = inv.getArgument(0);
            if (h.getId() == null) h.setId(10L);
            return h;
        });
        when(users.save(any(AppUser.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private DirectoryConfiguration config(String groupFilter, boolean allowRegisteredOnly) {
        DirectoryConfiguration c = new DirectoryConfiguration();
        c.setId(1L);
        c.setDirectoryType("LDAP");
        c.setLdapServerEndpoint("ldap://dc.corp.local:389");
        c.setBaseDn("DC=corp,DC=local");
        c.setGroupFilter(groupFilter);
        c.setDefaultRole("viewer");
        c.setAuthenticationType("SIMPLE");
        c.setBindUsername("svc-directory");
        c.setAllowRegisteredUsersOnly(allowRegisteredOnly);
        c.setEnabled(true);
        return c;
    }

    private MockMultipartFile csv(String content) {
        return new MockMultipartFile("file", "AD_Users.csv", "text/csv", content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void saveConfigurationEncryptsPasswordAndResponseMasksIt() {
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.empty());
        DirectoryConfigRequest req = new DirectoryConfigRequest("LDAP", "corp.local", "ldap://dc.corp.local:389",
                "DC=corp,DC=local", "GxP-App-Users", "viewer", "SIMPLE", "svc-directory", "bind-secret-123", false, true);

        var response = service.saveConfiguration(req);

        assertThat(response.passwordConfigured()).isTrue();
        assertThat(response.toString()).doesNotContain("bind-secret-123");
        ArgumentCaptor<DirectoryConfiguration> cap = ArgumentCaptor.forClass(DirectoryConfiguration.class);
        verify(configurations).save(cap.capture());
        assertThat(cap.getValue().getEncryptedBindPassword()).isNotBlank().doesNotContain("bind-secret-123");
        assertThat(encryption.decrypt(cap.getValue().getEncryptedBindPassword())).isEqualTo("bind-secret-123");
    }

    @Test
    void getConfigurationWithoutRowReturnsDefaultsWithoutPassword() {
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.empty());
        var response = service.getConfiguration();
        assertThat(response.passwordConfigured()).isFalse();
        assertThat(response.enabled()).isFalse();
        assertThat(response.directoryType()).isEqualTo("LDAP");
    }

    @Test
    void saveConfigurationWithBlankPasswordKeepsExistingCredential() {
        DirectoryConfiguration existing = config(null, false);
        existing.setEncryptedBindPassword(encryption.encrypt("old-secret"));
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.of(existing));
        DirectoryConfigRequest req = new DirectoryConfigRequest("LDAP", "corp.local", "ldap://dc.corp.local:389",
                "DC=corp,DC=local", null, "viewer", "SIMPLE", "svc-directory", "", false, true);

        service.saveConfiguration(req);

        assertThat(encryption.decrypt(existing.getEncryptedBindPassword())).isEqualTo("old-secret");
    }

    @Test
    void importCreatesNewUserViaUserService() {
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.of(config(null, false)));
        when(userService.create(any(UserRequest.class))).thenReturn(new UserCreated(55L, "john.doe", "temp"));
        AppUser created = new AppUser();
        created.setId(55L);
        when(users.findById(55L)).thenReturn(Optional.of(created));

        var result = service.importUsers(csv(
                "ObjectGUID,UserPrincipalName,SamAccountName,DisplayName,Email,Enabled,Department,Title\n"
                        + "guid-1,john.doe@corp.local,john.doe,John Doe,john.doe@corp.local,true,Stores,Manager\n"), false);

        assertThat(result.status()).isEqualTo("IMPORTED");
        assertThat(result.totalRecords()).isEqualTo(1);
        assertThat(result.created()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(0);
        ArgumentCaptor<UserRequest> reqCap = ArgumentCaptor.forClass(UserRequest.class);
        verify(userService).create(reqCap.capture());
        UserRequest req = reqCap.getValue();
        assertThat(req.username()).isEqualTo("john.doe");
        assertThat(req.name()).isEqualTo("John Doe");
        assertThat(req.email()).isEqualTo("john.doe@corp.local");
        assertThat(req.role()).isEqualTo("viewer");
        assertThat(req.designation()).isEqualTo("Manager");
        assertThat(req.department()).isEqualTo("Stores");
        assertThat(req.scopeAll()).isTrue();
        assertThat(created.getAdObjectGuid()).isEqualTo("guid-1");
    }

    @Test
    void importUpdatesExistingUserWithoutOverwritingRole() {
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.of(config(null, false)));
        AppUser existing = new AppUser();
        existing.setId(9L);
        existing.setUsername("jane");
        existing.setName("Old Name");
        existing.setRoleCode("invmgr");
        existing.setActive(true);
        when(users.findByAdObjectGuidIgnoreCase("guid-2")).thenReturn(Optional.of(existing));

        var result = service.importUsers(csv(
                "ObjectGUID,UserPrincipalName,SamAccountName,DisplayName,Email,Enabled,Department,Title\n"
                        + "guid-2,jane@corp.local,jane,Jane New,jane.new@corp.local,true,QA,Director\n"), false);

        assertThat(result.updated()).isEqualTo(1);
        assertThat(result.created()).isEqualTo(0);
        verify(userService, never()).create(any());
        assertThat(existing.getRoleCode()).isEqualTo("invmgr");
        assertThat(existing.getName()).isEqualTo("Jane New");
        assertThat(existing.getEmail()).isEqualTo("jane.new@corp.local");
        assertThat(existing.getDesignation()).isEqualTo("Director");
        assertThat(existing.getAdObjectGuid()).isEqualTo("guid-2");
    }

    @Test
    void importGroupFilterSkipsNonMember() {
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.of(config("GxP-App-Users", false)));

        var result = service.importUsers(csv(
                "ObjectGUID,UserPrincipalName,SamAccountName,DisplayName,Enabled,MemberOf\n"
                        + "guid-3,bob@corp.local,bob,Bob Smith,true,\"CN=Other-Users,OU=Groups,DC=corp,DC=local\"\n"), false);

        assertThat(result.skipped()).isEqualTo(1);
        assertThat(result.created()).isEqualTo(0);
        verify(userService, never()).create(any());
    }

    @Test
    void importDuplicateHashReturnsSkipped() {
        when(syncHistory.existsByFileHashAndStatus(anyString(), eq("IMPORTED"))).thenReturn(true);
        DirectorySyncHistory prev = new DirectorySyncHistory();
        prev.setId(3L);
        prev.setStatus("IMPORTED");
        prev.setTotalRecords(5);
        when(syncHistory.findFirstByFileHashAndStatusOrderByStartedAtDescIdDesc(anyString(), eq("IMPORTED")))
                .thenReturn(Optional.of(prev));

        var result = service.importUsers(csv("SamAccountName,DisplayName\nsomeone,Some One\n"), false);

        assertThat(result.status()).isEqualTo("SKIPPED");
        assertThat(result.message()).isEqualTo("File version already imported");
        assertThat(result.totalRecords()).isEqualTo(5);
        verify(userService, never()).create(any());
        ArgumentCaptor<DirectorySyncHistory> cap = ArgumentCaptor.forClass(DirectorySyncHistory.class);
        verify(syncHistory, atLeastOnce()).save(cap.capture());
        assertThat(cap.getValue().getStatus()).isEqualTo("SKIPPED");
    }

    @Test
    void deactivateMissingDeactivatesStaleSyncedUsersButNotAdmins() {
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.of(config(null, false)));
        when(userService.create(any(UserRequest.class))).thenReturn(new UserCreated(56L, "new.user", "temp"));

        AppUser stale = new AppUser();
        stale.setId(21L);
        stale.setUsername("old.sync");
        stale.setRoleCode("viewer");
        stale.setActive(true);
        stale.setAdObjectGuid("guid-old");
        AppUser adminSynced = new AppUser();
        adminSynced.setId(22L);
        adminSynced.setUsername("boss");
        adminSynced.setRoleCode("admin");
        adminSynced.setActive(true);
        adminSynced.setAdObjectGuid("guid-admin");
        when(users.findAllByAdObjectGuidIsNotNull()).thenReturn(List.of(stale, adminSynced));

        var result = service.importUsers(csv(
                "ObjectGUID,UserPrincipalName,SamAccountName,DisplayName,Enabled\n"
                        + "guid-new,new.user@corp.local,new.user,New User,true\n"), true);

        assertThat(result.created()).isEqualTo(1);
        assertThat(result.deactivated()).isEqualTo(1);
        assertThat(stale.isActive()).isFalse();
        assertThat(adminSynced.isActive()).isTrue();
    }
    // ------------------------------------------------------------ LDAP error classification

    @Test
    void classifyAuthenticationExceptionAsInvalidCredentials() {
        assertThat(service.classifyLdapError(new AuthenticationException("bad password"))).isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void classifyCommunicationExceptionWithPkixAsCertificateNotTrusted() {
        CommunicationException c = new CommunicationException("connect failed");
        c.setRootCause(new SSLHandshakeException("PKIX path building failed: sun.security.validator.CertPathBuilderException"));
        assertThat(service.classifyLdapError(c)).isEqualTo("CERTIFICATE_NOT_TRUSTED");
    }

    @Test
    void classifyCommunicationExceptionWithConnectExceptionAsConnectionRefused() {
        CommunicationException c = new CommunicationException("connect failed");
        c.setRootCause(new ConnectException("Connection refused"));
        assertThat(service.classifyLdapError(c)).isEqualTo("CONNECTION_REFUSED");
    }

    @Test
    void classifyCommunicationExceptionWithSocketTimeoutAsConnectionTimeout() {
        CommunicationException c = new CommunicationException("read failed");
        c.setRootCause(new SocketTimeoutException("Read timed out"));
        assertThat(service.classifyLdapError(c)).isEqualTo("CONNECTION_TIMEOUT");
    }

    @Test
    void classifyCommunicationExceptionWithUnknownHostAsConnectionFailed() {
        CommunicationException c = new CommunicationException("resolve failed");
        c.setRootCause(new UnknownHostException("ullhowindcs0001.uniwin.local"));
        assertThat(service.classifyLdapError(c)).isEqualTo("CONNECTION_FAILED");
    }

    @Test
    void classifyAdRequireBindAsInvalidCredentials() {
        NamingException n = new NamingException("[LDAP: error code 1 - 000004DC ... comment: In order to perform this operation a successful bind must be completed ...]");
        assertThat(service.classifyLdapError(n)).isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void classifyInvalidNameAsInvalidBaseDn() {
        assertThat(service.classifyLdapError(new InvalidNameException("bad DN"))).isEqualTo("INVALID_BASE_DN");
    }

    @Test
    void classifyCertificateExceptionAsCertificateNotTrusted() {
        assertThat(service.classifyLdapError(new CertificateException("unable to find valid certification path"))).isEqualTo("CERTIFICATE_NOT_TRUSTED");
    }

    @Test
    void userMessageForInvalidCredentialsDoesNotLeakPassword() {
        String msg = service.userMessageForLdapError("INVALID_CREDENTIALS", "data 52e");
        assertThat(msg).doesNotContain("password").contains("LDAP connection failed");
    }

    @Test
    void userMessageForCertificateNotTrusted() {
        String msg = service.userMessageForLdapError("CERTIFICATE_NOT_TRUSTED", "PKIX");
        assertThat(msg).contains("certificate");
    }

    // ------------------------------------------------------------ scheduled LDAP sync

    @Test
    void syncSkipsWhenDirectoryNotConfigured() {
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.empty());

        var result = service.syncFromLdap(false);

        assertThat(result.status()).isEqualTo("SKIPPED");
        assertThat(result.message()).isEqualTo("Directory not configured");
        verify(syncHistory, never()).save(any());
    }

    @Test
    void syncSkipsWhenIntegrationDisabled() {
        DirectoryConfiguration cfg = config(null, false);
        cfg.setEnabled(false);
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.of(cfg));

        var result = service.syncFromLdap(false);

        assertThat(result.status()).isEqualTo("SKIPPED");
        assertThat(result.message()).isEqualTo("Directory integration is disabled");
        verify(syncHistory, never()).save(any());
    }

    @Test
    void syncRecordsFailedHistoryWhenBindUsernameMissing() {
        DirectoryConfiguration cfg = config(null, false);
        cfg.setBindUsername("");
        when(configurations.findFirstByOrderByIdAsc()).thenReturn(Optional.of(cfg));

        var result = service.syncFromLdap(false);

        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.message()).contains("LDAP sync failed");
        ArgumentCaptor<DirectorySyncHistory> cap = ArgumentCaptor.forClass(DirectorySyncHistory.class);
        verify(syncHistory).save(cap.capture());
        assertThat(cap.getValue().getStatus()).isEqualTo("FAILED");
        assertThat(cap.getValue().getTrigger()).isEqualTo("Scheduled");
        assertThat(cap.getValue().getMessage()).doesNotContain("Mumbai");
    }

    @Test
    void csvEscapeQuotesDelimitersAndQuotes() {
        assertThat(DirectoryIntegrationService.csvEscape("plain")).isEqualTo("plain");
        assertThat(DirectoryIntegrationService.csvEscape("Doe, John")).isEqualTo("\"Doe, John\"");
        assertThat(DirectoryIntegrationService.csvEscape("say \"hi\"")).isEqualTo("\"say \"\"hi\"\"\"");
        assertThat(DirectoryIntegrationService.csvEscape(null)).isEmpty();
    }

    @Test
    void guidValueFormatsAdBinaryGuid() throws Exception {
        byte[] raw = new byte[16];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) (i + 1);
        var attrs = new javax.naming.directory.BasicAttributes();
        attrs.put("objectGUID", raw);

        assertThat(DirectoryIntegrationService.guidValue(attrs)).isEqualTo("04030201-0605-0807-090a-0b0c0d0e0f10");
    }
}
