package com.onlyrooms.auth.host;

import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import static org.junit.jupiter.api.Assertions.*;

class HostIdentityPolicyTest {
    @Test void legacyContactRulesRemainUnchanged() {
        User user = new User("Existing", "existing@example.test", "9999999999", "hash", UserRole.LANDLORD);
        assertFalse(HostIdentityPolicy.ready(user));
        user.setEmailVerified(true);
        assertFalse(HostIdentityPolicy.ready(user));
        user.setPhoneVerified(true);
        assertTrue(HostIdentityPolicy.ready(user));
        assertFalse(HostIdentityPolicy.needsName(user));
    }
    @Test void demoPhoneDoesNotAssertRealContactVerification() {
        User user = new User("", null, "9999999998", null, UserRole.LANDLORD);
        user.setHostAuthMode(HostAuthMode.DEMO_PHONE);
        assertTrue(HostIdentityPolicy.ready(user));
        assertFalse(user.isPhoneVerified()); assertFalse(user.isEmailVerified());
        assertTrue(HostIdentityPolicy.needsName(user));
        user.setFullName("Demo Host"); assertFalse(HostIdentityPolicy.needsName(user));
        user.setRole(UserRole.ADMIN); assertFalse(HostIdentityPolicy.ready(user));
    }
    @Test void googleRequiresSubjectAndVerifiedEmailNotPhone() {
        User user = new User("", "host@gmail.com", null, null, UserRole.LANDLORD);
        user.setHostAuthMode(HostAuthMode.GOOGLE);
        user.setEmailVerified(true);
        assertFalse(HostIdentityPolicy.ready(user));
        user.setGoogleSubject("google-subject"); assertTrue(HostIdentityPolicy.ready(user));
        assertFalse(user.isPhoneVerified());
    }
    @Test void disabledAndProductionFeaturesRefuseNewSessions() {
        for (String profile : new String[]{"prod", "production"}) {
            MockEnvironment env = new MockEnvironment(); env.setActiveProfiles(profile);
            HostAuthFeature feature = new HostAuthFeature(env, true, "example-client.apps.googleusercontent.com");
            feature.markIndexesReady(); assertFalse(feature.enabled()); assertFalse(feature.googleEnabled());
        }
        HostAuthFeature feature = new HostAuthFeature(new MockEnvironment(), true, "example-client.apps.googleusercontent.com");
        assertFalse(feature.enabled()); feature.markIndexesReady(); assertTrue(feature.enabled()); assertTrue(feature.googleEnabled());
    }
    @Test void missingGoogleClientIdDoesNotBreakPhoneMode() {
        HostAuthFeature feature = new HostAuthFeature(new MockEnvironment(), true, "");
        feature.markIndexesReady(); assertTrue(feature.enabled()); assertFalse(feature.googleEnabled());
    }
    @Test void globalRequestLimiterIsBounded() {
        HostQuickAuthService.RateLimit limit = new HostQuickAuthService.RateLimit(2);
        limit.take(); limit.take();
        assertEquals(429, assertThrows(org.springframework.web.server.ResponseStatusException.class, limit::take).getStatusCode().value());
    }
}
