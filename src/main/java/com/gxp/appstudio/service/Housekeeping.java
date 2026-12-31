package com.gxp.appstudio.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Timers, reminders, escalations and the end of temporary access. Run it on one server only. */
@Component
public class Housekeeping {

    private static final Logger LOG = LoggerFactory.getLogger(Housekeeping.class);

    private final WorkflowService workflow;
    private final MasterDataService masters;
    private final AccessAdminService access;

    public Housekeeping(WorkflowService workflow, MasterDataService masters, AccessAdminService access) {
        this.workflow = workflow;
        this.masters = masters;
        this.access = access;
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 60_000)
    public void run() {
        attempt("workflow", workflow::tick);
        attempt("asset access", masters::expireAccess);
        attempt("application access", access::expireGrants);
    }

    private static void attempt(String name, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            LOG.error("Housekeeping of {} failed and will be tried again", name, e);
        }
    }
}
