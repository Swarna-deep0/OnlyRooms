package com.onlyrooms.auth.service;

import com.onlyrooms.auth.dto.LoginRequest;
import com.onlyrooms.auth.dto.LoginResponse;
import com.onlyrooms.auth.dto.HostEmailLoginResponse;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {

    public static final String CUSTOMER_LOGIN_ERROR =
            "Unable to sign in. Check your email and password or create an account.";
    public static final String CUSTOMER_VERIFY_CONTACTS =
            "Verify your email and phone before signing in.";

    // A valid cost-10 BCrypt dummy hash (same cost as PasswordConfig). The
    // dummy match is never sufficient for authentication. Avoid a fast miss
    // for unknown emails or identities belonging to a different role.
    private static final String DUMMY_PASSWORD_HASH =
            "$2b$10$qQIQjMGUAV5yTfqrcsJ2Pu87LLG7nP8ovx5m.ZlhU93ziK/2EWlwC";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       JwtService jwtService) {

        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
    }

    public LoginResponse login(LoginRequest request) {

        User user = authenticatePassword(request);
        if (!user.isEmailVerified() || !user.isPhoneVerified()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Please verify your email and phone before logging in");
        }
        return issueLogin(user);
    }

    public LoginResponse loginCustomer(LoginRequest request) {
        String email = request.getEmail() == null ? "" : request.getEmail().trim().toLowerCase(Locale.ROOT);
        String password = request.getPassword();
        if (email.isEmpty() || email.length() > 254 || password == null || password.isBlank()
                || password.length() > 72 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw customerLoginFailure();
        }
        User user = userRepository.findByEmailAndRole(email, UserRole.TENANT).orElse(null);
        boolean eligible = user != null && user.getRole() == UserRole.TENANT
                && user.getHostAuthMode() == null && user.getPassword() != null
                && user.getPassword().matches("\\A\\$2[aby]\\$(?:0[4-9]|[12][0-9]|3[01])\\$[./A-Za-z0-9]{53}\\z");
        boolean matched = passwordEncoder.matches(password,
                eligible ? user.getPassword() : DUMMY_PASSWORD_HASH);
        if (!eligible || !matched) throw customerLoginFailure();
        // Only a correctly authenticated customer may learn their own
        // contact verification state; no session is issued until both pass.
        if (!user.isEmailVerified() || !user.isPhoneVerified()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, CUSTOMER_VERIFY_CONTACTS);
        }
        return issueLogin(user);
    }

    private ResponseStatusException customerLoginFailure() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, CUSTOMER_LOGIN_ERROR);
    }

    public HostEmailLoginResponse loginHost(LoginRequest request) {
        User user = authenticatePassword(request);
        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "Invalid email or password");
        }
        if (!user.isEmailVerified() || !user.isPhoneVerified()) {
            // Only a correct password for a legacy landlord can reach this branch.
            // No bearer token or private profile data is returned until verification.
            if (user.getEmail() == null || user.getPhone() == null ||
                    !user.getPhone().matches("[0-9]{10}")) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Contact details need attention. Contact support.");
            }
            return new HostEmailLoginResponse(null,
                    new HostEmailLoginResponse.Verification(user.getEmail(), user.getPhone(),
                            user.isEmailVerified(), user.isPhoneVerified()));
        }
        return new HostEmailLoginResponse(issueLogin(user), null);
    }

    private User authenticatePassword(LoginRequest request) {
        String email = request.getEmail().trim().toLowerCase();

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Invalid email or password"
                ));

        if (user.getHostAuthMode() != null || !passwordEncoder.matches(
                request.getPassword(), user.getPassword())) {

            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid email or password"
            );
        }

        return user;
    }

    private LoginResponse issueLogin(User user) {
        String token = jwtService.generateToken(user);

        return new LoginResponse(
                "Login successful",
                token,
                jwtService.getExpirationSeconds(),
                user.getId(),
                user.getFullName(),
                user.getRole()
        );
    }
}