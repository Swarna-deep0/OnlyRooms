package com.onlyrooms.landlord.service;

import com.onlyrooms.landlord.dto.HostApplicationCapabilities;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class HostApplicationFeature {
    private final Environment environment;
    private final boolean configured;

    public HostApplicationFeature(
            Environment environment,
            @Value("${onlyrooms.host-onboarding.demo-enabled:true}") boolean configured) {
        this.environment = environment;
        this.configured = configured;
    }

    public boolean enabled() {
        return configured && !environment.acceptsProfiles(Profiles.of("prod", "production"));
    }

    public HostApplicationCapabilities capabilities() {
        return new HostApplicationCapabilities(enabled(), "DEMO_MANUAL_REVIEW");
    }

    public void requireEnabled() {
        if (!enabled()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Demo host applications are not enabled.");
        }
    }
}
