package com.gxp.appstudio.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the application. Secrets have no default: the application does not start without them.
 *
 * @param jwtSecret       at least 32 characters, from the environment
 * @param timeZone        zone for dates such as "today"
 * @param sessionMinutes  how long a sign-in stays valid without a renewal
 * @param passwordMinimum smallest length of a password
 * @param passwordDays    days until a password has to be changed
 * @param lockAfter       failed sign-ins until the account is locked
 * @param remindHours     hours before the due time when a reminder is sent
 * @param escalateTo      role that is told about an overdue step
 * @param maxFileMb       largest attachment
 */
@ConfigurationProperties("appstudio")
public record AppStudioProperties(String jwtSecret, String timeZone, int sessionMinutes, int passwordMinimum, int passwordDays, int lockAfter,
        int remindHours, String escalateTo, int maxFileMb) {

    public AppStudioProperties {
        if (jwtSecret == null || jwtSecret.length() < 32) {
            throw new IllegalArgumentException("Set APPSTUDIO_JWT_SECRET to a random value of at least 32 characters");
        }
    }
}
