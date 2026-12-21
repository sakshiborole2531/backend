package com.unichem.inventory.web;

import com.unichem.inventory.dto.Dtos.DirectoryConfigResponse;
import com.unichem.inventory.dto.Dtos.DirectoryImportResponse;
import com.unichem.inventory.dto.Dtos.DirectorySyncHistoryResponse;
import com.unichem.inventory.service.DirectoryIntegrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DirectoryIntegrationControllerTest {

    private DirectoryIntegrationService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = mock(DirectoryIntegrationService.class);
        mvc = MockMvcBuilders.standaloneSetup(new DirectoryIntegrationController(service)).build();
    }

    private DirectoryConfigResponse configResponse() {
        return new DirectoryConfigResponse(1L, "LDAP", "corp.local", "ldap://dc.corp.local:389",
                "DC=corp,DC=local", "GxP-App-Users", "viewer", "SIMPLE", "svc-directory",
                true, false, true, null, null, "admin", "admin");
    }

    @Test
    void getConfigurationReturnsMaskedPasswordFlagOnly() throws Exception {
        when(service.getConfiguration()).thenReturn(configResponse());

        mvc.perform(get("/api/configuration/directory"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordConfigured").value(true))
                .andExpect(jsonPath("$.domainOrTenant").value("corp.local"))
                .andExpect(jsonPath("$.domain").value("corp.local"))
                .andExpect(jsonPath("$.ldapServer").value("ldap://dc.corp.local:389"))
                .andExpect(jsonPath("$.authentication").value("SIMPLE"))
                .andExpect(jsonPath("$.bindUsername").value("svc-directory"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("bindPassword"))));
    }

    @Test
    void putConfigurationDelegatesAndReturnsMaskedResponse() throws Exception {
        when(service.saveConfiguration(any())).thenReturn(configResponse());

        mvc.perform(put("/api/configuration/directory")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"directoryType\":\"LDAP\",\"ldapServerEndpoint\":\"ldap://dc.corp.local:389\","
                                + "\"baseDn\":\"DC=corp,DC=local\",\"defaultRole\":\"viewer\",\"bindUsername\":\"svc-directory\","
                                + "\"bindPassword\":\"secret-never-returned\",\"enabled\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordConfigured").value(true))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret-never-returned"))));
    }

    @Test
    void importDelegatesMultipartFileAndDeactivateFlag() throws Exception {
        when(service.importUsers(any(MultipartFile.class), eq(true)))
                .thenReturn(new DirectoryImportResponse("IMPORTED", "AD_Users.csv", 2, 1, 1, 0, 0, 0, "AD users imported successfully"));
        MockMultipartFile file = new MockMultipartFile("file", "AD_Users.csv", "text/csv", "a,b\n1,2".getBytes());

        mvc.perform(multipart("/api/configuration/directory/import").file(file).param("deactivateMissing", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("IMPORTED"))
                .andExpect(jsonPath("$.created").value(1))
                .andExpect(jsonPath("$.updated").value(1));
        verify(service).importUsers(any(MultipartFile.class), eq(true));
    }

    @Test
    void syncHistoryReturnsEntries() throws Exception {
        when(service.getHistoryPage(any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new com.unichem.inventory.dto.Dtos.DirectoryHistoryPageResponse(List.of(new DirectorySyncHistoryResponse(
                        1L, "AD_Users.csv", "abc123", 100L, "Manual", null, null,
                        2, 1, 1, 0, 0, 0, "IMPORTED", "AD users imported successfully", "admin")), 1L, 0, 20, 1));

        mvc.perform(get("/api/configuration/directory/sync-history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[0].status").value("IMPORTED"))
                .andExpect(jsonPath("$.entries[0].createdCount").value(1))
                .andExpect(jsonPath("$.entries[0].usersCreated").value(1))
                .andExpect(jsonPath("$.entries[0].totalUsers").value(2))
                .andExpect(jsonPath("$.totalElements").value(1));
    }
}
