package com.onlyrooms.landlord.service;

import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.landlord.entity.HostApplication;
import com.onlyrooms.landlord.entity.HostApplicationStatus;
import com.onlyrooms.landlord.entity.LandlordProfile;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** A bounded, idempotent outbox projection; no multi-document transaction required. */
@Service
public class HostApplicationAuditExporter {
    private static final Logger log = LoggerFactory.getLogger(HostApplicationAuditExporter.class);
    private final MongoTemplate mongo;
    private final HostApplicationFeature feature;

    public HostApplicationAuditExporter(MongoTemplate mongo, HostApplicationFeature feature) {
        this.mongo = mongo;
        this.feature = feature;
    }

    public boolean tryExport(LandlordProfile profile) {
        HostApplication application = profile.getHostApplication();
        if (application == null || !application.auditPending()) return true;
        if (application.status() == HostApplicationStatus.PENDING
                || application.reviewedAt() == null || application.reviewedBy() == null) {
            return false;
        }

        try {
            String action = application.status() == HostApplicationStatus.APPROVED
                    ? "HOST_APPLICATION_APPROVAL" : "HOST_APPLICATION_REJECTION";
            // The same review can be exported after a crash without creating duplicate events.
            Query event = Query.query(Criteria.where("_id").is("host-review-" + application.id()));
            Update insert = new Update()
                    .setOnInsert("operationId", application.id())
                    .setOnInsert("landlordId", profile.getUserId())
                    .setOnInsert("requestId", application.id())
                    .setOnInsert("action", action)
                    .setOnInsert("outcome", "COMPLETED")
                    .setOnInsert("adminId", application.reviewedBy())
                    .setOnInsert("reason", application.rejectionReason())
                    .setOnInsert("details", "Manual demo host application for "
                            + application.fullName() + " (" + application.landlordType() + "): "
                            + application.address() + ", " + application.city() + ", "
                            + application.state() + " " + application.postalCode()
                            + ". This is not identity verification.")
                    .setOnInsert("occurredAt", application.reviewedAt());
            if (!mongo.upsert(event, insert, AdminAuditLog.class).wasAcknowledged()) {
                return false;
            }

            Query pending = Query.query(Criteria.where("_id").is(profile.getId())
                    .and("hostApplication.applicationId").is(application.id())
                    .and("hostApplication.revision").is(application.revision())
                    .and("hostApplication.auditPending").is(true));
            if (!mongo.updateFirst(pending,
                    new Update().set("hostApplication.auditPending", false),
                    LandlordProfile.class).wasAcknowledged()) {
                return false;
            }
            profile.setHostApplication(application.auditRecorded());
            return true;
        } catch (RuntimeException unavailable) {
            // A review has already committed. Preserve the durable retry marker and return
            // its confirmed state; notification/audit availability must not imply rollback.
            log.warn("Host application audit export deferred for {}", application.id());
            return false;
        }
    }

    @Scheduled(fixedDelay = 5000L, initialDelay = 5000L)
    public void recoverPending() {
        if (!feature.enabled()) return;
        try {
            Query query = Query.query(Criteria.where("hostApplication.auditPending").is(true))
                    .with(Sort.by(Sort.Direction.ASC, "hostApplication.reviewedAt", "_id"))
                    .limit(50);
            List<LandlordProfile> pending = mongo.find(query, LandlordProfile.class);
            for (LandlordProfile profile : pending) tryExport(profile);
        } catch (RuntimeException unavailable) {
            log.debug("Host application audit recovery will retry.");
        }
    }
}
