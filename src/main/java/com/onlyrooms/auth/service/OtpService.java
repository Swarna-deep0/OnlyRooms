package com.onlyrooms.auth.service;

import com.onlyrooms.auth.delivery.OtpDeliveryService;
import com.onlyrooms.auth.entity.OtpChallenge;
import com.onlyrooms.auth.entity.OtpPurpose;
import com.onlyrooms.auth.repository.OtpRepository;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.tenant.entity.TenantProfile;
import com.onlyrooms.tenant.repository.TenantProfileRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

@Service
public class OtpService {

    private static final int OTP_LENGTH = 6;
    private static final int OTP_EXPIRY_MINUTES = 5;
    private static final int RESEND_COOLDOWN_SECONDS = 60;
    private static final int MAX_ATTEMPTS = 5;

    private final OtpRepository otpRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final OtpDeliveryService otpDeliveryService;
    private final TenantProfileRepository tenantProfileRepository;
    private final LandlordProfileRepository landlordProfileRepository;

    private final SecureRandom secureRandom = new SecureRandom();

    public OtpService(
            OtpRepository otpRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            OtpDeliveryService otpDeliveryService,
            TenantProfileRepository tenantProfileRepository,
            LandlordProfileRepository landlordProfileRepository) {

        this.otpRepository = otpRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.otpDeliveryService = otpDeliveryService;
        this.tenantProfileRepository = tenantProfileRepository;
        this.landlordProfileRepository = landlordProfileRepository;
    }

    // Existing email/phone OTP functionality

    public String requestOtp(String destination, OtpPurpose purpose) {
        return requestOtp(destination, purpose, false);
    }

    public String requestCustomerOtp(String destination, OtpPurpose purpose) {
        validateGenericOtpPurpose(purpose);
        try {
            requestOtp(destination, purpose, true);
        } catch (ResponseStatusException ex) {
            // Do not reveal absence, other roles, verification state or cooldown.
            if (!ex.getStatusCode().is4xxClientError()) throw ex;
        }
        return "If verification is needed, a code will be sent to your contact.";
    }

    private String requestOtp(String destination, OtpPurpose purpose, boolean customerOnly) {
        validateGenericOtpPurpose(purpose);

        destination = normalizeDestination(destination, purpose);

        User user = findUser(destination, purpose, customerOnly);

        if (purpose == OtpPurpose.EMAIL_VERIFICATION
                && user.isEmailVerified()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Email is already verified."
            );
        }

        if (purpose == OtpPurpose.PHONE_VERIFICATION
                && user.isPhoneVerified()) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Phone number is already verified."
            );
        }

        Instant now = Instant.now();

        List<OtpChallenge> activeChallenges =
                otpRepository.findByUserIdAndPurposeAndConsumedFalse(
                        user.getId(), purpose
                );

        for (OtpChallenge challenge : activeChallenges) {

            if (Duration.between(
                    challenge.getLastSentAt(), now).getSeconds()
                    < RESEND_COOLDOWN_SECONDS) {

                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Please wait 60 seconds before requesting another OTP."
                );
            }

            challenge.setConsumed(true);
            otpRepository.save(challenge);
        }

        String otp = generateOtp();

        String otpHash = passwordEncoder.encode(otp);

        OtpChallenge challenge = new OtpChallenge(
                user.getId(),
                destination,
                purpose,
                otpHash,
                now,
                now.plus(Duration.ofMinutes(OTP_EXPIRY_MINUTES)),
                now
        );

        otpRepository.save(challenge);

        otpDeliveryService.sendOtp(destination, otp, purpose);

        return "OTP sent successfully. It expires in 5 minutes.";
    }

    public String verifyOtp(String destination, String otp, OtpPurpose purpose) {
        return verifyOtp(destination, otp, purpose, false);
    }

    public String verifyCustomerOtp(String destination, String otp, OtpPurpose purpose) {
        validateGenericOtpPurpose(purpose);
        try {
            return verifyOtp(destination, otp, purpose, true);
        } catch (ResponseStatusException ex) {
            if (!ex.getStatusCode().is4xxClientError()) throw ex;
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unable to verify the code. Check it or request a new one.");
        }
    }

    private String verifyOtp(String destination, String otp, OtpPurpose purpose, boolean customerOnly) {
        validateGenericOtpPurpose(purpose);

        destination = normalizeDestination(destination, purpose);

        User user = findUser(destination, purpose, customerOnly);

        Instant now = Instant.now();

        OtpChallenge challenge = otpRepository
                .findFirstByUserIdAndPurposeAndConsumedFalseOrderByCreatedAtDesc(
                        user.getId(), purpose
                )
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "No active OTP found."
                ));

        if (!challenge.getDestination().equals(destination)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid OTP destination."
            );
        }

        if (!now.isBefore(challenge.getExpiresAt())) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "OTP has expired. Please request a new OTP."
            );
        }

        if (challenge.getAttempts() >= MAX_ATTEMPTS) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Maximum OTP attempts exceeded."
            );
        }

        boolean matches = passwordEncoder.matches(
                otp, challenge.getOtpHash()
        );

        if (!matches) {

            challenge.setAttempts(challenge.getAttempts() + 1);

            if (challenge.getAttempts() >= MAX_ATTEMPTS) {
                challenge.setConsumed(true);
            }

            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Incorrect OTP."
            );
        }

        challenge.setConsumed(true);
        otpRepository.save(challenge);

        if (purpose == OtpPurpose.EMAIL_VERIFICATION) {
            user.setEmailVerified(true);
        } else {
            user.setPhoneVerified(true);
        }

        userRepository.save(user);

        return "OTP verified successfully.";
    }

    // Tenant profile unlock: request OTP

    public String requestTenantProfileUnlockOtp(String userId) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."
                ));

        if (user.getRole() != UserRole.TENANT) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only tenants can unlock tenant profiles."
            );
        }

        if (!user.isEmailVerified()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Verify your email before unlocking your profile."
            );
        }

        String email = normalizeDestination(
                user.getEmail(),
                OtpPurpose.EMAIL_VERIFICATION
        );

        TenantProfile profile = tenantProfileRepository
                .findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Tenant profile not found."
                ));

        if (!profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Tenant profile is already unlocked."
            );
        }

        Instant now = Instant.now();

        List<OtpChallenge> activeChallenges =
                otpRepository.findByUserIdAndPurposeAndConsumedFalse(
                        userId,
                        OtpPurpose.TENANT_PROFILE_UNLOCK
                );

        for (OtpChallenge challenge : activeChallenges) {

            if (Duration.between(
                    challenge.getLastSentAt(), now).getSeconds()
                    < RESEND_COOLDOWN_SECONDS) {

                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Please wait 60 seconds before requesting another OTP."
                );
            }

            challenge.setConsumed(true);
            otpRepository.save(challenge);
        }

        String otp = generateOtp();

        String otpHash = passwordEncoder.encode(otp);

        OtpChallenge challenge = new OtpChallenge(
                userId,
                email,
                OtpPurpose.TENANT_PROFILE_UNLOCK,
                otpHash,
                now,
                now.plus(Duration.ofMinutes(OTP_EXPIRY_MINUTES)),
                now
        );

        otpRepository.save(challenge);

        otpDeliveryService.sendOtp(
                email,
                otp,
                OtpPurpose.TENANT_PROFILE_UNLOCK
        );

        return "Tenant profile unlock OTP sent successfully. It expires in 5 minutes.";
    }

    // Tenant profile unlock: verify OTP

    public String verifyTenantProfileUnlockOtp(
            String userId,
            String otp) {

        if (otp == null || !otp.matches("\\d{6}")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Enter a valid six-digit OTP."
            );
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."
                ));

        if (user.getRole() != UserRole.TENANT) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only tenants can unlock tenant profiles."
            );
        }

        if (!user.isEmailVerified()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Verified email is required."
            );
        }

        TenantProfile profile = tenantProfileRepository
                .findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Tenant profile not found."
                ));

        if (!profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Tenant profile is already unlocked."
            );
        }

        OtpChallenge challenge = otpRepository
                .findFirstByUserIdAndPurposeAndConsumedFalseOrderByCreatedAtDesc(
                        userId,
                        OtpPurpose.TENANT_PROFILE_UNLOCK
                )
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "No active unlock OTP found."
                ));

        String email = normalizeDestination(
                user.getEmail(),
                OtpPurpose.EMAIL_VERIFICATION
        );

        if (!challenge.getDestination().equals(email)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid OTP destination."
            );
        }

        Instant now = Instant.now();

        if (!now.isBefore(challenge.getExpiresAt())) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "OTP expired. Request a new OTP."
            );
        }

        if (challenge.getAttempts() >= MAX_ATTEMPTS) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Maximum OTP attempts exceeded."
            );
        }

        boolean matches = passwordEncoder.matches(
                otp,
                challenge.getOtpHash()
        );

        if (!matches) {

            challenge.setAttempts(challenge.getAttempts() + 1);

            if (challenge.getAttempts() >= MAX_ATTEMPTS) {
                challenge.setConsumed(true);
            }

            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Incorrect OTP."
            );
        }

        challenge.setConsumed(true);
        otpRepository.save(challenge);

        return "Tenant profile unlock OTP verified successfully.";
    }

    // Landlord profile unlock: request OTP

    public String requestLandlordProfileUnlockOtp(String userId) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."
                ));

        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only landlords can unlock landlord profiles."
            );
        }

        if (!user.isEmailVerified()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Verify your email before unlocking your profile."
            );
        }

        String email = normalizeDestination(
                user.getEmail(),
                OtpPurpose.EMAIL_VERIFICATION
        );

        LandlordProfile profile = landlordProfileRepository
                .findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found."
                ));

        if (!profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Landlord profile is already unlocked."
            );
        }

        Instant now = Instant.now();

        List<OtpChallenge> activeChallenges =
                otpRepository.findByUserIdAndPurposeAndConsumedFalse(
                        userId,
                        OtpPurpose.LANDLORD_PROFILE_UNLOCK
                );

        for (OtpChallenge challenge : activeChallenges) {

            if (Duration.between(
                    challenge.getLastSentAt(), now).getSeconds()
                    < RESEND_COOLDOWN_SECONDS) {

                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        "Please wait 60 seconds before requesting another OTP."
                );
            }

            challenge.setConsumed(true);
            otpRepository.save(challenge);
        }

        String otp = generateOtp();

        String otpHash = passwordEncoder.encode(otp);

        OtpChallenge challenge = new OtpChallenge(
                userId,
                email,
                OtpPurpose.LANDLORD_PROFILE_UNLOCK,
                otpHash,
                now,
                now.plus(Duration.ofMinutes(OTP_EXPIRY_MINUTES)),
                now
        );

        otpRepository.save(challenge);

        otpDeliveryService.sendOtp(
                email,
                otp,
                OtpPurpose.LANDLORD_PROFILE_UNLOCK
        );

        return "Landlord profile unlock OTP sent successfully. It expires in 5 minutes.";
    }

    // Landlord profile unlock: verify OTP

    public String verifyLandlordProfileUnlockOtp(
            String userId,
            String otp) {

        if (otp == null || !otp.matches("\\d{6}")) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Enter a valid six-digit OTP."
            );
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."
                ));

        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only landlords can unlock landlord profiles."
            );
        }

        if (!user.isEmailVerified()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Verified email is required."
            );
        }

        LandlordProfile profile = landlordProfileRepository
                .findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found."
                ));

        if (!profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Landlord profile is already unlocked."
            );
        }

        OtpChallenge challenge = otpRepository
                .findFirstByUserIdAndPurposeAndConsumedFalseOrderByCreatedAtDesc(
                        userId,
                        OtpPurpose.LANDLORD_PROFILE_UNLOCK
                )
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "No active landlord profile unlock OTP found."
                ));

        String email = normalizeDestination(
                user.getEmail(),
                OtpPurpose.EMAIL_VERIFICATION
        );

        if (!challenge.getDestination().equals(email)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid OTP destination."
            );
        }

        Instant now = Instant.now();

        if (!now.isBefore(challenge.getExpiresAt())) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "OTP expired. Request a new OTP."
            );
        }

        if (challenge.getAttempts() >= MAX_ATTEMPTS) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Maximum OTP attempts exceeded."
            );
        }

        boolean matches = passwordEncoder.matches(
                otp,
                challenge.getOtpHash()
        );

        if (!matches) {

            challenge.setAttempts(challenge.getAttempts() + 1);

            if (challenge.getAttempts() >= MAX_ATTEMPTS) {
                challenge.setConsumed(true);
            }

            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Incorrect OTP."
            );
        }

        challenge.setConsumed(true);
        otpRepository.save(challenge);

        return "Landlord profile unlock OTP verified successfully.";
    }

    // Forgot password: request OTP

    public String requestPasswordResetOtp(String email) {
        return requestPasswordResetOtp(email, false);
    }

    public String requestCustomerPasswordResetOtp(String email) {
        return requestPasswordResetOtp(email, true);
    }

    private String requestPasswordResetOtp(String email, boolean customerOnly) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);

        User user = (customerOnly
                ? userRepository.findByEmailAndRole(normalizedEmail, UserRole.TENANT)
                : userRepository.findByEmail(normalizedEmail)).orElse(null);

        if (user == null || (customerOnly && user.getRole() != UserRole.TENANT)
                || user.getHostAuthMode() != null || !user.isEmailVerified()) {
            return "If a verified account exists for this email, a password reset OTP has been sent.";
        }

        Instant now = Instant.now();

        List<OtpChallenge> activeChallenges =
                otpRepository.findByUserIdAndPurposeAndConsumedFalse(
                        user.getId(), OtpPurpose.PASSWORD_RESET
                );

        for (OtpChallenge challenge : activeChallenges) {

            if (Duration.between(
                    challenge.getLastSentAt(), now).getSeconds()
                    < RESEND_COOLDOWN_SECONDS) {

                return "If a verified account exists for this email, a password reset OTP has been sent.";
            }

            challenge.setConsumed(true);
            otpRepository.save(challenge);
        }

        String otp = generateOtp();

        OtpChallenge challenge = new OtpChallenge(
                user.getId(),
                normalizedEmail,
                OtpPurpose.PASSWORD_RESET,
                passwordEncoder.encode(otp),
                now,
                now.plus(Duration.ofMinutes(OTP_EXPIRY_MINUTES)),
                now
        );

        otpRepository.save(challenge);

        otpDeliveryService.sendOtp(
                normalizedEmail,
                otp,
                OtpPurpose.PASSWORD_RESET
        );

        return "If a verified account exists for this email, a password reset OTP has been sent.";
    }

    // Forgot password: verify OTP and update password

    public String resetPassword(String email, String otp, String newPassword, String confirmPassword) {
        return resetPassword(email, otp, newPassword, confirmPassword, false);
    }

    public String resetCustomerPassword(String email, String otp, String newPassword, String confirmPassword) {
        try {
            return resetPassword(email, otp, newPassword, confirmPassword, true);
        } catch (ResponseStatusException ex) {
            if (!ex.getStatusCode().is4xxClientError()) throw ex;
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unable to reset your password. Check the details or request a new code.");
        }
    }

    private String resetPassword(String email, String otp, String newPassword, String confirmPassword,
                                 boolean customerOnly) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);

        if (!newPassword.equals(confirmPassword)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "New password and confirmation password do not match."
            );
        }

        int passwordBytes = newPassword.getBytes(
                StandardCharsets.UTF_8
        ).length;

        if (passwordBytes > 72) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Password must not exceed 72 UTF-8 bytes."
            );
        }

        User user = (customerOnly
                ? userRepository.findByEmailAndRole(normalizedEmail, UserRole.TENANT)
                : userRepository.findByEmail(normalizedEmail))
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Invalid or expired password reset OTP."
                ));

        if ((customerOnly && user.getRole() != UserRole.TENANT) || user.getHostAuthMode() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Invalid or expired password reset OTP.");
        }
        if (!user.isEmailVerified()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Email must be verified before resetting the password.");
        }

        Instant now = Instant.now();

        OtpChallenge challenge = otpRepository
                .findFirstByUserIdAndPurposeAndConsumedFalseOrderByCreatedAtDesc(
                        user.getId(),
                        OtpPurpose.PASSWORD_RESET
                )
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Invalid or expired password reset OTP."
                ));

        if (!challenge.getDestination().equals(normalizedEmail)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid or expired password reset OTP."
            );
        }

        if (!now.isBefore(challenge.getExpiresAt())) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "OTP has expired. Please request a new one."
            );
        }

        if (challenge.getAttempts() >= MAX_ATTEMPTS) {

            challenge.setConsumed(true);
            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Maximum OTP attempts exceeded."
            );
        }

        boolean matches = passwordEncoder.matches(
                otp, challenge.getOtpHash()
        );

        if (!matches) {

            challenge.setAttempts(challenge.getAttempts() + 1);

            if (challenge.getAttempts() >= MAX_ATTEMPTS) {
                challenge.setConsumed(true);
            }

            otpRepository.save(challenge);

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Incorrect OTP."
            );
        }

        challenge.setConsumed(true);
        otpRepository.save(challenge);

        user.setPassword(passwordEncoder.encode(newPassword));
        userRepository.save(user);

        return "Password reset successfully. You can now log in.";
    }

    private void validateGenericOtpPurpose(OtpPurpose purpose) {

        if (purpose != OtpPurpose.EMAIL_VERIFICATION
                && purpose != OtpPurpose.PHONE_VERIFICATION) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "This OTP purpose requires a dedicated endpoint."
            );
        }
    }

    private String generateOtp() {

        int number = secureRandom.nextInt(1_000_000);

        return String.format("%06d", number);
    }

    private User findUser(String destination, OtpPurpose purpose, boolean customerOnly) {

        User user = (customerOnly
                ? (purpose == OtpPurpose.EMAIL_VERIFICATION
                    ? userRepository.findByEmailAndRole(destination, UserRole.TENANT)
                    : userRepository.findByPhoneAndRole(destination, UserRole.TENANT))
                : (purpose == OtpPurpose.EMAIL_VERIFICATION
                    ? userRepository.findByEmail(destination)
                    : userRepository.findByPhone(destination)))
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "No registered user found."
                ));
        if (customerOnly && user.getRole() != UserRole.TENANT) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No registered user found.");
        }
        if (user.getHostAuthMode() != null) throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST, "Use the original sign-in method for this account.");
        return user;
    }

    private String normalizeDestination(
            String destination,
            OtpPurpose purpose) {

        String normalized = destination.trim();

        if (purpose == OtpPurpose.EMAIL_VERIFICATION) {
            return normalized.toLowerCase(Locale.ROOT);
        }

        return normalized;
    }
}