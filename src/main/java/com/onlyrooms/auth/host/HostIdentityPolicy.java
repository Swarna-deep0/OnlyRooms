package com.onlyrooms.auth.host;

import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import org.springframework.util.StringUtils;

/** Authentication proof is distinct from administrator host verification. */
public final class HostIdentityPolicy {
    private HostIdentityPolicy() {}

    public static boolean ready(User user) {
        if (user == null) return false;
        HostAuthMode method = user.getHostAuthMode();
        if (method == null) return user.isEmailVerified() && user.isPhoneVerified();
        if (user.getRole() != UserRole.LANDLORD) return false;
        return switch (method) {
            case DEMO_PHONE -> user.getPhone() != null && user.getPhone().matches("[0-9]{10}");
            case GOOGLE -> StringUtils.hasText(user.getGoogleSubject()) && user.isEmailVerified()
                    && StringUtils.hasText(user.getEmail());
        };
    }

    public static boolean needsName(User user) {
        return user.getHostAuthMode() != null && !StringUtils.hasText(user.getFullName());
    }
}
