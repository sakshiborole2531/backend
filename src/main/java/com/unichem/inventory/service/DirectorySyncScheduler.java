package com.unichem.inventory.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Scheduled AD &rarr; application user synchronisation.
 * <p>
 * Runs on {@code app.directory.sync.cron} when {@code app.directory.sync.enabled=true}; the
 * saved directory configuration must also be enabled and have bind credentials. The sync
 * reads users from Active Directory and reuses the CSV import pipeline (create/update,
 * optional deactivation of missing users, history row with trigger {@code Scheduled}).
 */
@Component
@RequiredArgsConstructor
public class DirectorySyncScheduler {
    private static final Logger log = LoggerFactory.getLogger(DirectorySyncScheduler.class);

    private final DirectoryIntegrationService directory;

    @Value("${app.directory.sync.enabled:true}")
    private boolean syncEnabled;

    @Value("${app.directory.sync.deactivate-missing:false}")
    private boolean deactivateMissing;

    @Scheduled(cron = "${app.directory.sync.cron:0 0 2 * * *}")
    public void syncDirectoryUsers() {
        if (!syncEnabled) {
            log.debug("Scheduled AD sync is disabled (app.directory.sync.enabled=false)");
            return;
        }
        try {
            directory.syncFromLdap(deactivateMissing);
        } catch (Exception e) {
            // Never let a scheduled failure escape; details are logged by the service without secrets.
            log.warn("Scheduled AD sync failed: exceptionType={}", e.getClass().getSimpleName());
        }
    }
}
