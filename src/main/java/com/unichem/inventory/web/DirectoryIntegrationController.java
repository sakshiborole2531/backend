package com.unichem.inventory.web;

import com.unichem.inventory.dto.Dtos.DirectoryConfigRequest;
import com.unichem.inventory.dto.Dtos.DirectoryConfigResponse;
import com.unichem.inventory.dto.Dtos.DirectoryImportResponse;
import com.unichem.inventory.dto.Dtos.DirectorySyncHistoryResponse;
import com.unichem.inventory.dto.Dtos.DirectoryTestResponse;
import com.unichem.inventory.service.DirectoryIntegrationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/** Configuration &rarr; Directory Integration (LDAP/AD settings + AD CSV import). Admin/master-data editors only. */
@RestController
@RequestMapping("/api/configuration/directory")
@PreAuthorize("hasAuthority('masters.edit')")
@RequiredArgsConstructor
public class DirectoryIntegrationController {

    private final DirectoryIntegrationService directory;

    @GetMapping
    public DirectoryConfigResponse configuration() {
        return directory.getConfiguration();
    }

    @PutMapping
    public DirectoryConfigResponse save(@RequestBody DirectoryConfigRequest request) {
        return directory.saveConfiguration(request);
    }

    @PostMapping("/test-connection")
    public DirectoryTestResponse testConnection() {
        return directory.testConnection();
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public DirectoryImportResponse importUsers(@RequestParam("file") MultipartFile file,
                                               @RequestParam(value = "deactivateMissing", defaultValue = "false") boolean deactivateMissing) {
        return directory.importUsers(file, deactivateMissing);
    }

    @GetMapping("/sync-history")
    public com.unichem.inventory.dto.Dtos.DirectoryHistoryPageResponse syncHistory(
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String trigger,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return directory.getHistoryPage(from, to, status, trigger, q, page, size);
    }
}
