
package com.onlyrooms.landlord.service;

import com.onlyrooms.landlord.dto.LandlordProfileRequest;
import com.onlyrooms.landlord.dto.LandlordProfileResponse;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LandlordService {

    private final LandlordProfileRepository landlordRepository;
    private final UserRepository userRepository;
    private final LandlordProfileWriter writer;

    public LandlordService(
            LandlordProfileRepository landlordRepository,
            UserRepository userRepository,
            LandlordProfileWriter writer) {

        this.landlordRepository = landlordRepository;
        this.userRepository = userRepository;
        this.writer = writer;
    }

    public LandlordProfileResponse createProfile(
            String userId,
            LandlordProfileRequest request) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "User not found"));

        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only landlords can create landlord profiles");
        }

        if (landlordRepository.existsByUserId(userId)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Landlord profile already exists");
        }

        LandlordProfile profile =
                new LandlordProfile(
                        userId,
                        request.getLandlordType().trim());

        applyRequest(profile, request);

        // The existing _id index prevents concurrent first submissions for this owner,
        // including deployments where automatic annotation indexes were not enabled.
        // Existing profile IDs are not changed.
        profile.setId("landlord-" + userId);

        try {
            return new LandlordProfileResponse(
                    landlordRepository.insert(profile));
        } catch (DuplicateKeyException ex) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Landlord profile already exists");
        }
    }

    public LandlordProfileResponse getProfile(String userId) {

        LandlordProfile profile = landlordRepository
                .findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found"));

        return new LandlordProfileResponse(profile);
    }

    public LandlordProfileResponse updateProfile(
            String userId,
            LandlordProfileRequest request) {

        LandlordProfile profile = landlordRepository
                .findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found"));

        if (profile.isProfileLocked()) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Profile is locked. Unlock it using OTP first.");
        }

        if (profile.getHostApplication() != null
                && profile.getHostApplication().status() == HostApplicationStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Your host profile is awaiting review. Wait for the decision before editing it.");
        }

        return new LandlordProfileResponse(writer.updateDetails(profile, request));
    }

    private void applyRequest(
            LandlordProfile profile,
            LandlordProfileRequest request) {

        profile.setLandlordType(request.getLandlordType().trim());
        profile.setAddress(request.getAddress().trim());
        profile.setCity(request.getCity().trim());
        profile.setState(request.getState().trim());
        profile.setPostalCode(request.getPostalCode().trim());
    }

    public String lockProfile(String userId) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."));

        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only landlords can lock landlord profiles.");
        }

        LandlordProfile profile = landlordRepository.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found."));

        if (user.getHostAuthMode() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Passwordless host profiles use administrator review protection instead of email OTP locking.");
        }

        if (!profile.isProfileLocked()) {
            writer.setLocked(profile, true);
        }

        return "Landlord profile locked successfully.";
    }

    public String unlockProfile(String userId) {

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "User not found."));

        if (user.getRole() != UserRole.LANDLORD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Only landlords can unlock landlord profiles.");
        }

        LandlordProfile profile = landlordRepository.findByUserId(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Landlord profile not found."));

        if (profile.isProfileLocked()) {
            writer.setLocked(profile, false);
        }

        return "Landlord profile unlocked successfully.";
    }
}
