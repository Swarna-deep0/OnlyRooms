package com.onlyrooms.auth.host;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class HostAuthFeature {
    private final boolean configured;
    private final Environment environment;
    private final String clientId;
    private volatile boolean indexesReady;

    public HostAuthFeature(Environment environment,
            @Value("${onlyrooms.host-auth.enabled:false}") boolean configured,
            @Value("${onlyrooms.host-auth.google-client-id:}") String clientId) {
        this.environment = environment;
        this.configured = configured;
        this.clientId = clientId.trim();
    }

    public boolean configured() {
        return configured && !environment.acceptsProfiles(Profiles.of("prod", "production"));
    }
    public boolean enabled() { return configured() && indexesReady; }
    public boolean googleEnabled() {
        return enabled() && clientId.matches("[A-Za-z0-9-]{5,200}\\.apps\\.googleusercontent\\.com");
    }
    public String clientId() { return googleEnabled() ? clientId : ""; }
    public void markIndexesReady() { indexesReady = true; }
    public void requireEnabled() {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Host sign-in is not configured in this environment.");
    }
    public void requireGoogle() {
        if (!googleEnabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Google sign-in is not configured.");
    }
}
