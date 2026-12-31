package com.gxp.appstudio.config;

import com.gxp.appstudio.service.SeedService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

/** First start on an empty schema: roles and one administrator, or the sample data with the profile "demo". */
@Component
public class SeedRunner implements ApplicationRunner {

    private final SeedService seed;
    private final Environment environment;

    public SeedRunner(SeedService seed, Environment environment) {
        this.seed = seed;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!seed.empty()) {
            return;
        }
        if (environment.acceptsProfiles(Profiles.of("demo"))) {
            seed.demo(environment.getRequiredProperty("APPSTUDIO_DEMO_PASSWORD"));
        } else {
            seed.first(environment.getRequiredProperty("APPSTUDIO_ADMIN_USER"), environment.getRequiredProperty("APPSTUDIO_ADMIN_NAME"), environment.getRequiredProperty("APPSTUDIO_ADMIN_PASSWORD"));
        }
    }
}
