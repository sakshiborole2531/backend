package com.gxp.appstudio.service;

import java.util.Map;

/** The permissions of the original application with their names. */
public final class Permissions {

    public static final Map<String, String> ALL = Map.ofEntries(Map.entry("app.create", "Create applications"), Map.entry("app.design", "Design forms, data and logic"),
            Map.entry("wf.design", "Design workflows"), Map.entry("app.publish", "Build and deploy"), Map.entry("val.edit", "Write validation documents and run tests"),
            Map.entry("val.review", "Review validation documents"), Map.entry("val.approve", "Approve validation and releases"),
            Map.entry("change.manage", "Raise change controls and periodic reviews"), Map.entry("record.create", "Create and submit records"),
            Map.entry("record.view", "View records"), Map.entry("audit.view", "View audit trail"), Map.entry("master.edit", "Maintain master data"),
            Map.entry("user.manage", "Manage users and roles"), Map.entry("integ.manage", "Manage integrations"), Map.entry("repo.manage", "Manage repository"),
            Map.entry("notify.manage", "Manage notifications"), Map.entry("admin.config", "Configure the platform"), Map.entry("export", "Export data"));

    private Permissions() {
    }
}
