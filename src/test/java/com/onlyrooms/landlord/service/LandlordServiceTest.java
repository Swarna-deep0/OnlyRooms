
package com.onlyrooms.landlord.service;

import com.onlyrooms.landlord.dto.LandlordProfileRequest;
import com.onlyrooms.landlord.dto.LandlordProfileResponse;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.HostApplication;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class LandlordServiceTest {

    private static final String LANDLORD_ID = "landlord-1";

    @Mock
    private LandlordProfileRepository landlordRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private LandlordProfileWriter writer;

    private LandlordService landlordService;

    private User landlord;

    private LandlordProfile profile;

    @BeforeEach
    void setUp() {
        landlordService = new LandlordService(
                landlordRepository,
                userRepository,
                writer
        );

        landlord = new User(
                "Test Landlord",
                "landlord@example.com",
                "9876543210",
                "encoded-password",
                UserRole.LANDLORD
        );
        landlord.setId(LANDLORD_ID);

        profile = new LandlordProfile(
                LANDLORD_ID,
                "INDIVIDUAL"
        );
        profile.setId("profile-1");
    }

    private LandlordProfileRequest validRequest() {
        LandlordProfileRequest request = new LandlordProfileRequest();

        request.setLandlordType(" INDIVIDUAL ");
        request.setAddress("  12 Test Road  ");
        request.setCity("  Kolkata  ");
        request.setState("  West Bengal  ");
        request.setPostalCode(" 700001 ");

        return request;
    }

    private ResponseStatusException assertStatus(
            HttpStatus expected,
            org.junit.jupiter.api.function.Executable action) {

        ResponseStatusException exception =
                assertThrows(ResponseStatusException.class, action);

        assertEquals(expected, exception.getStatusCode());

        return exception;
    }

    // ==========================================
    // CREATE PROFILE
    // ==========================================

    @Test
    void shouldCreateProfileForLandlord() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.existsByUserId(LANDLORD_ID))
                .thenReturn(false);

        when(landlordRepository.insert(any(LandlordProfile.class)))
                .thenAnswer(invocation -> {
                    LandlordProfile saved = invocation.getArgument(0);
                    saved.setId("profile-1");
                    return saved;
                });

        LandlordProfileResponse response =
                landlordService.createProfile(
                        LANDLORD_ID,
                        validRequest()
                );

        assertEquals(LANDLORD_ID, response.getUserId());
        assertEquals("INDIVIDUAL", response.getLandlordType());
        assertEquals("12 Test Road", response.getAddress());
        assertEquals("Kolkata", response.getCity());
        assertEquals("West Bengal", response.getState());
        assertEquals("700001", response.getPostalCode());

        assertFalse(response.isProfileLocked());

        assertEquals(
                LandlordVerificationStatus.PENDING,
                response.getVerificationStatus()
        );

        verify(landlordRepository).insert(any(LandlordProfile.class));
    }

    @Test
    void shouldReturnNotFoundWhenCreatingProfileForMissingUser() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.empty());

        assertStatus(
                HttpStatus.NOT_FOUND,
                () -> landlordService.createProfile(
                        LANDLORD_ID,
                        validRequest()
                )
        );

        verifyNoInteractions(landlordRepository);
    }

    @Test
    void shouldInsertWithOwnerBasedIdentityInsteadOfOverwritingConcurrentProfile() {
        when(userRepository.findById(LANDLORD_ID)).thenReturn(Optional.of(landlord));
        when(landlordRepository.insert(any(LandlordProfile.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        var created = landlordService.createProfile(LANDLORD_ID, validRequest());
        assertEquals("landlord-" + LANDLORD_ID, created.getId());
        verify(landlordRepository, never()).save(any(LandlordProfile.class));
    }

    @Test
    void shouldRejectProfileCreationForNonLandlord() {

        landlord.setRole(UserRole.TENANT);

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        assertStatus(
                HttpStatus.FORBIDDEN,
                () -> landlordService.createProfile(
                        LANDLORD_ID,
                        validRequest()
                )
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
    }

    @Test
    void shouldRejectDuplicateProfileCreation() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.existsByUserId(LANDLORD_ID))
                .thenReturn(true);

        assertStatus(
                HttpStatus.CONFLICT,
                () -> landlordService.createProfile(
                        LANDLORD_ID,
                        validRequest()
                )
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
    }

    @Test
    void shouldConvertDuplicateKeyExceptionToConflict() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.existsByUserId(LANDLORD_ID))
                .thenReturn(false);

        when(landlordRepository.insert(any(LandlordProfile.class)))
                .thenThrow(new DuplicateKeyException("Duplicate userId"));

        assertStatus(
                HttpStatus.CONFLICT,
                () -> landlordService.createProfile(
                        LANDLORD_ID,
                        validRequest()
                )
        );
    }

    // ==========================================
    // GET PROFILE
    // ==========================================

    @Test
    void shouldReturnExistingLandlordProfile() {

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(profile));

        LandlordProfileResponse response =
                landlordService.getProfile(LANDLORD_ID);

        assertEquals("profile-1", response.getId());
        assertEquals(LANDLORD_ID, response.getUserId());
        assertEquals("INDIVIDUAL", response.getLandlordType());
    }

    @Test
    void shouldReturnNotFoundWhenProfileDoesNotExist() {

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.empty());

        assertStatus(
                HttpStatus.NOT_FOUND,
                () -> landlordService.getProfile(LANDLORD_ID)
        );
    }

    // ==========================================
    // UPDATE PROFILE
    // ==========================================

    @Test
    void shouldUpdateUnlockedProfileAndTrimValues() {

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(profile));

        when(writer.updateDetails(eq(profile), any(LandlordProfileRequest.class)))
                .thenAnswer(invocation -> {
                    LandlordProfileRequest request = invocation.getArgument(1);
                    profile.setLandlordType(request.getLandlordType().trim());
                    profile.setAddress(request.getAddress().trim());
                    profile.setCity(request.getCity().trim());
                    profile.setState(request.getState().trim());
                    profile.setPostalCode(request.getPostalCode().trim());
                    return profile;
                });

        LandlordProfileResponse response =
                landlordService.updateProfile(
                        LANDLORD_ID,
                        validRequest()
                );

        assertEquals("INDIVIDUAL", response.getLandlordType());
        assertEquals("12 Test Road", response.getAddress());
        assertEquals("Kolkata", response.getCity());
        assertEquals("West Bengal", response.getState());
        assertEquals("700001", response.getPostalCode());

        verify(writer).updateDetails(eq(profile), any(LandlordProfileRequest.class));
    }

    @Test
    void shouldRejectUpdatingLockedProfile() {

        profile.setProfileLocked(true);

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(profile));

        assertStatus(
                HttpStatus.FORBIDDEN,
                () -> landlordService.updateProfile(
                        LANDLORD_ID,
                        validRequest()
                )
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
        verifyNoInteractions(writer);
    }

    @Test
    void shouldPreserveProfileSnapshotWhileHostApplicationAwaitsReview() {
        profile.setHostApplication(new HostApplication("application", 0,
                HostApplicationStatus.PENDING, "Owner", "INDIVIDUAL", "Original address",
                "Kolkata", "West Bengal", "700001", LocalDateTime.now(),
                null, null, null, false));
        when(landlordRepository.findByUserId(LANDLORD_ID)).thenReturn(Optional.of(profile));
        assertStatus(HttpStatus.CONFLICT,
                () -> landlordService.updateProfile(LANDLORD_ID, validRequest()));
        verifyNoInteractions(writer);
    }

    @Test
    void shouldReturnNotFoundWhenUpdatingMissingProfile() {

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.empty());

        assertStatus(
                HttpStatus.NOT_FOUND,
                () -> landlordService.updateProfile(
                        LANDLORD_ID,
                        validRequest()
                )
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
    }

    // ==========================================
    // LOCK PROFILE
    // ==========================================

    @Test
    void shouldLockUnlockedLandlordProfile() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(profile));

        when(writer.setLocked(profile, true))
                .thenAnswer(invocation -> {
                    profile.setProfileLocked(true);
                    return profile;
                });

        String result = landlordService.lockProfile(LANDLORD_ID);

        assertTrue(profile.isProfileLocked());
        assertEquals(
                "Landlord profile locked successfully.",
                result
        );

        verify(writer).setLocked(profile, true);
    }

    @Test
    void shouldNotSaveAlreadyLockedProfileAgain() {

        profile.setProfileLocked(true);

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(profile));

        String result = landlordService.lockProfile(LANDLORD_ID);

        assertTrue(profile.isProfileLocked());
        assertEquals(
                "Landlord profile locked successfully.",
                result
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
    }

    // ==========================================
    // UNLOCK PROFILE
    // ==========================================

    @Test
    void shouldUnlockLockedLandlordProfile() {

        profile.setProfileLocked(true);

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(profile));

        when(writer.setLocked(profile, false))
                .thenAnswer(invocation -> {
                    profile.setProfileLocked(false);
                    return profile;
                });

        String result = landlordService.unlockProfile(LANDLORD_ID);

        assertFalse(profile.isProfileLocked());
        assertEquals(
                "Landlord profile unlocked successfully.",
                result
        );

        verify(writer).setLocked(profile, false);
    }

    @Test
    void shouldNotSaveAlreadyUnlockedProfileAgain() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.of(profile));

        String result = landlordService.unlockProfile(LANDLORD_ID);

        assertFalse(profile.isProfileLocked());
        assertEquals(
                "Landlord profile unlocked successfully.",
                result
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
    }

    // ==========================================
    // ROLE AND MISSING-RESOURCE VALIDATION
    // ==========================================

    @Test
    void shouldRejectNonLandlordLockAttempt() {

        landlord.setRole(UserRole.TENANT);

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        assertStatus(
                HttpStatus.FORBIDDEN,
                () -> landlordService.lockProfile(LANDLORD_ID)
        );

        verifyNoInteractions(landlordRepository);
    }

    @Test
    void shouldRejectNonLandlordUnlockAttempt() {

        landlord.setRole(UserRole.TENANT);

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        assertStatus(
                HttpStatus.FORBIDDEN,
                () -> landlordService.unlockProfile(LANDLORD_ID)
        );

        verifyNoInteractions(landlordRepository);
    }

    @Test
    void shouldReturnNotFoundWhenLockingForMissingUser() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.empty());

        assertStatus(
                HttpStatus.NOT_FOUND,
                () -> landlordService.lockProfile(LANDLORD_ID)
        );

        verifyNoInteractions(landlordRepository);
    }

    @Test
    void shouldReturnNotFoundWhenUnlockingForMissingUser() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.empty());

        assertStatus(
                HttpStatus.NOT_FOUND,
                () -> landlordService.unlockProfile(LANDLORD_ID)
        );

        verifyNoInteractions(landlordRepository);
    }

    @Test
    void shouldReturnNotFoundWhenLockingWithoutProfile() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.empty());

        assertStatus(
                HttpStatus.NOT_FOUND,
                () -> landlordService.lockProfile(LANDLORD_ID)
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
    }

    @Test
    void shouldReturnNotFoundWhenUnlockingWithoutProfile() {

        when(userRepository.findById(LANDLORD_ID))
                .thenReturn(Optional.of(landlord));

        when(landlordRepository.findByUserId(LANDLORD_ID))
                .thenReturn(Optional.empty());

        assertStatus(
                HttpStatus.NOT_FOUND,
                () -> landlordService.unlockProfile(LANDLORD_ID)
        );

        verify(landlordRepository, never()).insert(any(LandlordProfile.class));
    }
}

