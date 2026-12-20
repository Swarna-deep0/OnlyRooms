package com.onlyrooms.landlord.service;

import com.onlyrooms.landlord.dto.LandlordProfileRequest;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import java.time.LocalDateTime;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Targeted writes preserve review decisions and work with legacy profile IDs. */
@Component
public class LandlordProfileWriter {
    private final MongoTemplate mongo;

    public LandlordProfileWriter(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    public LandlordProfile updateDetails(
            LandlordProfile expected, LandlordProfileRequest request) {
        Query query = new Query(base(expected)
                .and("profileLocked").ne(true)
                .and("hostApplication.status").ne(HostApplicationStatus.PENDING)
                .and("landlordType").is(expected.getLandlordType())
                .and("address").is(expected.getAddress())
                .and("city").is(expected.getCity())
                .and("state").is(expected.getState())
                .and("postalCode").is(expected.getPostalCode())
                .and("updatedAt").is(expected.getUpdatedAt()));
        Update update = new Update()
                .set("landlordType", request.getLandlordType().trim())
                .set("address", request.getAddress().trim())
                .set("city", request.getCity().trim())
                .set("state", request.getState().trim())
                .set("postalCode", request.getPostalCode().trim())
                .set("updatedAt", LocalDateTime.now());
        return requiredUpdate(query, update);
    }

    public LandlordProfile setLocked(LandlordProfile expected, boolean locked) {
        Criteria state = base(expected).and("profileLocked");
        if (expected.isProfileLocked()) state.is(true); else state.ne(true);
        Query query = new Query(state.and("updatedAt").is(expected.getUpdatedAt()));
        return requiredUpdate(query, new Update().set("profileLocked", locked)
                .set("updatedAt", LocalDateTime.now()));
    }

    public void synchronizeDocumentVerification(LandlordProfile profile) {
        // A demo application is a separate, explicitly selected review workflow.
        // This condition also closes the race with a concurrently submitted application.
        mongo.updateFirst(new Query(base(profile).and("hostApplication").is(null)),
                new Update().set("verificationStatus", profile.getVerificationStatus())
                        .set("updatedAt", profile.getUpdatedAt()), LandlordProfile.class);
    }

    private Criteria base(LandlordProfile profile) {
        return Criteria.where("_id").is(profile.getId()).and("userId").is(profile.getUserId());
    }

    private LandlordProfile requiredUpdate(Query query, Update update) {
        LandlordProfile saved = mongo.findAndModify(query, update,
                FindAndModifyOptions.options().returnNew(true), LandlordProfile.class);
        if (saved == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The host profile changed. Refresh it before trying again.");
        }
        return saved;
    }
}
