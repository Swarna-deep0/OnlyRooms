package com.onlyrooms.landlord.service;

import com.onlyrooms.landlord.dto.HostApplicationCapabilities;
import com.onlyrooms.landlord.dto.HostApplicationDecisionRequest;
import com.onlyrooms.landlord.dto.HostApplicationPage;
import com.onlyrooms.landlord.dto.HostApplicationResponse;
import com.onlyrooms.landlord.entity.HostApplication;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import com.onlyrooms.landlord.entity.LandlordVerificationStatus;
import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.auth.host.HostIdentityPolicy;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;

@Service
public class HostApplicationService {
    private final LandlordProfileRepository profiles;
    private final UserRepository users;
    private final MongoTemplate mongo;
    private final HostApplicationFeature feature;
    private final HostApplicationAuditExporter audit;

    public HostApplicationService(LandlordProfileRepository profiles, UserRepository users,
            MongoTemplate mongo, HostApplicationFeature feature,
            HostApplicationAuditExporter audit) {
        this.profiles = profiles;
        this.users = users;
        this.mongo = mongo;
        this.feature = feature;
        this.audit = audit;
    }

    public HostApplicationCapabilities capabilities() {
        return feature.capabilities();
    }

    public HostApplicationResponse getForLandlord(String landlordId) {
        feature.requireEnabled();
        requireRole(landlordId, UserRole.LANDLORD);
        LandlordProfile profile = findOwnProfile(landlordId);
        if (profile.getHostApplication() == null) {
            throw missing("No host application has been submitted.");
        }
        return HostApplicationResponse.from(profile);
    }

    public HostApplicationResponse submit(String landlordId) {
        feature.requireEnabled();
        User landlord = requireRole(landlordId, UserRole.LANDLORD);
        requireVerifiedContacts(landlord);
        LandlordProfile profile = findOwnProfile(landlordId);
        if (profile.isProfileLocked()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Unlock your host profile before submitting an application.");
        }
        if (profile.getVerificationStatus() == LandlordVerificationStatus.VERIFIED) {
            throw conflict("Your host profile is already verified.");
        }
        HostApplication previous = profile.getHostApplication();
        if (previous != null && previous.status() == HostApplicationStatus.PENDING) {
            throw conflict("Your host application is already awaiting review.");
        }
        if (previous != null && previous.auditPending() && !audit.tryExport(profile)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Your previous review is recorded; its audit is synchronizing. Please retry shortly.");
        }
        requireCompleteProfile(profile);

        LocalDateTime now = LocalDateTime.now();
        HostApplication application = new HostApplication(UUID.randomUUID().toString(), 0,
                HostApplicationStatus.PENDING, landlord.getFullName(), profile.getLandlordType(),
                profile.getAddress(), profile.getCity(), profile.getState(), profile.getPostalCode(),
                now, null, null, null, false);
        Criteria expected = Criteria.where("_id").is(profile.getId())
                .and("userId").is(landlordId)
                .and("profileLocked").ne(true)
                .and("landlordType").is(profile.getLandlordType())
                .and("address").is(profile.getAddress())
                .and("city").is(profile.getCity())
                .and("state").is(profile.getState())
                .and("postalCode").is(profile.getPostalCode())
                .and("updatedAt").is(profile.getUpdatedAt())
                .and("hostApplication.applicationId").is(previous == null ? null : previous.id())
                .and("hostApplication.status").ne(HostApplicationStatus.PENDING)
                .and("hostApplication.auditPending").ne(true);
        if (profile.getVerificationStatus() == LandlordVerificationStatus.PENDING) {
            // Older profiles may omit this field; their entity default is PENDING.
            expected.and("verificationStatus").in(Arrays.asList(LandlordVerificationStatus.PENDING, null));
        } else {
            expected.and("verificationStatus").is(profile.getVerificationStatus());
        }
        LandlordProfile saved = mongo.findAndModify(new Query(expected),
                new Update().set("hostApplication", application)
                        .set("verificationStatus", LandlordVerificationStatus.PENDING)
                        .set("updatedAt", now),
                FindAndModifyOptions.options().returnNew(true), LandlordProfile.class);
        if (saved == null) throw conflict("The host profile changed. Refresh before submitting again.");
        return HostApplicationResponse.from(saved);
    }

    public HostApplicationPage listForAdmin(String adminId, HostApplicationStatus status,
            int page, int size) {
        feature.requireEnabled();
        requireRole(adminId, UserRole.ADMIN);
        if (page < 0 || page > 100000 || size < 1 || size > 100 || status == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid application pagination.");
        }
        Query countQuery = Query.query(Criteria.where("hostApplication.status").is(status));
        long total = mongo.count(countQuery, LandlordProfile.class);
        Query query = Query.query(Criteria.where("hostApplication.status").is(status))
                .with(Sort.by(Sort.Direction.ASC, "hostApplication.submittedAt", "_id"))
                .skip((long) page * size).limit(size);
        List<HostApplicationResponse> items = mongo.find(query, LandlordProfile.class)
                .stream().map(HostApplicationResponse::from).toList();
        int totalPages = (int) Math.min(Integer.MAX_VALUE, (total + size - 1) / size);
        return new HostApplicationPage(items, page, size, total, totalPages);
    }

    public HostApplicationResponse review(String adminId, String applicationId,
            HostApplicationDecisionRequest request, boolean approved) {
        feature.requireEnabled();
        requireRole(adminId, UserRole.ADMIN);
        if (request == null || request.expectedRevision() == null || request.expectedRevision() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Expected revision is required.");
        }
        if (!StringUtils.hasText(applicationId) || applicationId.length() > 100) {
            throw missing("Host application not found.");
        }
        String reason = approved ? null : trimReason(request.reason());
        LandlordProfile profile = mongo.findOne(Query.query(
                Criteria.where("hostApplication.applicationId").is(applicationId)), LandlordProfile.class);
        if (profile == null || profile.getHostApplication() == null) {
            throw missing("Host application not found.");
        }
        HostApplication application = profile.getHostApplication();
        if (application.status() != HostApplicationStatus.PENDING
                || application.revision() != request.expectedRevision()) {
            throw conflict("This application changed or has already been reviewed. Refresh the queue.");
        }
        if (approved) requireVerifiedContacts(requireRole(profile.getUserId(), UserRole.LANDLORD));
        LocalDateTime now = LocalDateTime.now();
        HostApplication decision = application.decision(approved ? HostApplicationStatus.APPROVED
                : HostApplicationStatus.REJECTED, adminId, reason, now);
        Query expected = Query.query(Criteria.where("_id").is(profile.getId())
                .and("userId").is(profile.getUserId())
                .and("hostApplication.applicationId").is(applicationId)
                .and("hostApplication.revision").is(request.expectedRevision())
                .and("hostApplication.status").is(HostApplicationStatus.PENDING));
        LandlordProfile saved = mongo.findAndModify(expected,
                new Update().set("hostApplication", decision)
                        .set("verificationStatus", approved ? LandlordVerificationStatus.VERIFIED
                                : LandlordVerificationStatus.REJECTED)
                        .set("updatedAt", now),
                FindAndModifyOptions.options().returnNew(true), LandlordProfile.class);
        if (saved == null) throw conflict("Another administrator reviewed this application. Refresh the queue.");
        audit.tryExport(saved);
        return HostApplicationResponse.from(saved);
    }

    private LandlordProfile findOwnProfile(String landlordId) {
        return profiles.findByUserId(landlordId)
                .orElseThrow(() -> missing("Create your host profile before submitting an application."));
    }

    private User requireRole(String userId, UserRole role) {
        User user = users.findById(userId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.FORBIDDEN, "This account is not available."));
        if (user.getRole() != role) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account cannot perform that action.");
        }
        return user;
    }

    private void requireVerifiedContacts(User user) {
        if (!HostIdentityPolicy.ready(user) || HostIdentityPolicy.needsName(user)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Complete host authentication and your name before submitting a host application.");
        }
    }

    private void requireCompleteProfile(LandlordProfile profile) {
        if (!StringUtils.hasText(profile.getLandlordType()) || !StringUtils.hasText(profile.getAddress())
                || !StringUtils.hasText(profile.getCity()) || !StringUtils.hasText(profile.getState())
                || !StringUtils.hasText(profile.getPostalCode())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Complete your host profile first.");
        }
    }

    private String trimReason(String supplied) {
        String reason = supplied == null ? "" : supplied.trim();
        if (reason.length() < 5 || reason.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A rejection reason between 5 and 500 characters is required.");
        }
        return reason;
    }

    private ResponseStatusException missing(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
