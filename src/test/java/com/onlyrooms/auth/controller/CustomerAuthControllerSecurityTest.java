package com.onlyrooms.auth.controller;

import com.onlyrooms.auth.dto.LoginResponse;
import com.onlyrooms.auth.entity.OtpPurpose;
import com.onlyrooms.auth.service.AuthService;
import com.onlyrooms.auth.service.OtpService;
import com.onlyrooms.common.exception.EmailAlreadyRegisteredException;
import com.onlyrooms.common.exception.PhoneAlreadyRegisteredException;
import com.onlyrooms.config.SecurityConfig;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.service.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = CustomerAuthController.class,
        properties = "onlyrooms.cors.allowed-origins=http://localhost:8081")
@Import(SecurityConfig.class)
class CustomerAuthControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean AuthService auth;
    @MockitoBean OtpService otp;
    @MockitoBean UserService users;
    private static final String BASE = "/api/auth/customer";
    private static final String LOGIN = "{\"email\":\"demo@example.test\",\"password\":\"Password123\"}";
    private static final String REGISTRATION = """
            {"fullName":"Demo Customer","email":"demo@example.test","phone":"9876543210",
             "password":"Password123","role":"TENANT"}
            """;

    @Test void loginFailureReturnsOnlySafeErrorWithoutIdentityFields() throws Exception {
        when(auth.loginCustomer(any())).thenThrow(new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                AuthService.CUSTOMER_LOGIN_ERROR));
        mvc.perform(post(BASE + "/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.message").value(AuthService.CUSTOMER_LOGIN_ERROR))
                .andExpect(jsonPath("$.role").doesNotExist())
                .andExpect(jsonPath("$.userId").doesNotExist())
                .andExpect(jsonPath("$.fullName").doesNotExist())
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.phone").doesNotExist())
                .andExpect(jsonPath("$.trace").doesNotExist());
        verify(auth).loginCustomer(any());
        verify(auth, never()).login(any());
        verifyNoInteractions(otp, users);
    }

    @Test void successfulLoginUsesExistingCustomerResponseContract() throws Exception {
        when(auth.loginCustomer(any())).thenReturn(new LoginResponse("Login successful", "test-token", 3600,
                "tenant-1", "Demo Customer", UserRole.TENANT));
        mvc.perform(post(BASE + "/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.role").value("TENANT"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andExpect(jsonPath("$.password").doesNotExist());
    }

    @Test void invalidBodyDoesNotReachServiceAndOtherMethodsAreDenied() throws Exception {
        mvc.perform(post(BASE + "/login").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(BASE + "/login")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/login").with(jwt())).andExpect(status().isForbidden());
        mvc.perform(post(BASE + "/unknown").with(jwt())).andExpect(status().isForbidden());
        verifyNoInteractions(auth, otp, users);
    }

    @Test void customerRegistrationCannotSelectLandlordOrAdminRole() throws Exception {
        for (String role : new String[]{"LANDLORD", "ADMIN"}) {
            mvc.perform(post(BASE + "/register").contentType(MediaType.APPLICATION_JSON)
                            .content(REGISTRATION.replace("TENANT", role)))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(users);
    }

    @Test void registrationConflictsDoNotRevealWhichContactOrRoleExists() throws Exception {
        when(users.registerUser(any())).thenThrow(new EmailAlreadyRegisteredException("Email already registered"))
                .thenThrow(new PhoneAlreadyRegisteredException("Phone already registered"));
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(BASE + "/register").contentType(MediaType.APPLICATION_JSON).content(REGISTRATION))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.message").value("Unable to create an account with these details. Check them or sign in."))
                    .andExpect(jsonPath("$.role").doesNotExist())
                    .andExpect(jsonPath("$.email").doesNotExist())
                    .andExpect(jsonPath("$.phone").doesNotExist());
        }
    }

    @Test void contactVerificationAndRecoveryCallOnlyCustomerScopedServices() throws Exception {
        when(otp.requestCustomerOtp("demo@example.test", OtpPurpose.EMAIL_VERIFICATION))
                .thenReturn("If verification is needed, a code will be sent to your contact.");
        when(otp.verifyCustomerOtp("demo@example.test", "123456", OtpPurpose.EMAIL_VERIFICATION))
                .thenReturn("OTP verified successfully.");
        when(otp.requestCustomerPasswordResetOtp("demo@example.test")).thenReturn("If eligible, a code will be sent.");
        when(otp.resetCustomerPassword("demo@example.test", "123456", "NewPassword123", "NewPassword123"))
                .thenReturn("Password reset successfully. You can now log in.");
        String request = """
                {"destination":"demo@example.test","purpose":"EMAIL_VERIFICATION"}
                """;
        String verify = """
                {"destination":"demo@example.test","purpose":"EMAIL_VERIFICATION","otp":"123456"}
                """;
        String reset = """
                {"email":"demo@example.test","otp":"123456","newPassword":"NewPassword123","confirmPassword":"NewPassword123"}
                """;
        mvc.perform(post(BASE + "/request-otp").contentType(MediaType.APPLICATION_JSON).content(request))
                .andExpect(status().isOk());
        mvc.perform(post(BASE + "/verify-otp").contentType(MediaType.APPLICATION_JSON).content(verify))
                .andExpect(status().isOk());
        mvc.perform(post(BASE + "/forgot-password/request-otp").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"demo@example.test\"}"))
                .andExpect(status().isOk());
        mvc.perform(post(BASE + "/forgot-password/reset").contentType(MediaType.APPLICATION_JSON).content(reset))
                .andExpect(status().isOk());
        verify(otp).requestCustomerOtp("demo@example.test", OtpPurpose.EMAIL_VERIFICATION);
        verify(otp).verifyCustomerOtp("demo@example.test", "123456", OtpPurpose.EMAIL_VERIFICATION);
        verify(otp).requestCustomerPasswordResetOtp("demo@example.test");
        verify(otp).resetCustomerPassword("demo@example.test", "123456", "NewPassword123", "NewPassword123");
        verifyNoMoreInteractions(otp);
    }

    @Test void scopedCorsGrantsOnlyConfiguredOriginMethodAndHeaders() throws Exception {
        mvc.perform(options(BASE + "/login").header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Content-Type,Accept"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"))
                .andExpect(header().string("Access-Control-Allow-Methods", "POST"))
                .andExpect(header().string("Access-Control-Allow-Headers", "Content-Type, Accept"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(options(BASE + "/login").header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden());
        mvc.perform(options(BASE + "/login").header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "X-Untrusted-Header"))
                .andExpect(status().isForbidden());
        mvc.perform(options(BASE + "/login").header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Headers"));

        // Spring returns the permitted subset for mixed header requests. The
        // browser still rejects Authorization because it is not granted here.
        mvc.perform(options(BASE + "/login").header("Origin", "http://localhost:8081")
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:8081"))
                .andExpect(header().string("Access-Control-Allow-Methods", "POST"))
                .andExpect(header().string("Access-Control-Allow-Headers", "Content-Type"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"))
                .andExpect(content().string(""));
        mvc.perform(post(BASE + "/login").header("Origin", "https://untrusted.example")
                        .contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        verifyNoInteractions(auth, otp, users);
    }
}
