package com.unichem.inventory.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Warms the shared calculated-inventory cache in the background so the first dashboard is fast. */
@Component
@RequiredArgsConstructor
public class DashboardCacheWarmer {
    private static final Logger log = LoggerFactory.getLogger(DashboardCacheWarmer.class);
    private final InventoryService inventory;

    @EventListener(ApplicationReadyEvent.class)
    public void warm() {
        Thread t = new Thread(() -> {
            try {
                inventory.warmCache();
            } catch (Exception e) {
                log.debug("Dashboard cache warm-up skipped: {}", e.getMessage());
            }
        }, "dashboard-cache-warmer");
        t.setDaemon(true);
        t.start();
    }
}
