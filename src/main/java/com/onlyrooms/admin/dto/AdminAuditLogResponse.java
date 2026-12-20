
package com.onlyrooms.admin.dto;

import com.onlyrooms.admin.entity.AdminAuditLog;

import java.time.LocalDateTime;

public class AdminAuditLogResponse {

    private final String id;
    private final String operationId;
    private final String propertyId;
    private final String propertyName;
    private final String landlordId;
    private final String requestId;
    private final String action;
    private final String outcome;
    private final String adminId;
    private final String reason;
    private final String details;
    private final LocalDateTime occurredAt;

    public AdminAuditLogResponse(AdminAuditLog log) {
        this.id = log.getId();
        this.operationId = log.getOperationId();
        this.propertyId = log.getPropertyId();
        this.propertyName = log.getPropertyName();
        this.landlordId = log.getLandlordId();
        this.requestId = log.getRequestId();
        this.action = log.getAction();
        this.outcome = log.getOutcome();
        this.adminId = log.getAdminId();
        this.reason = log.getReason();
        this.details = log.getDetails();
        this.occurredAt = log.getOccurredAt();
    }

    public String getId() { return id; }
    public String getOperationId() { return operationId; }
    public String getPropertyId() { return propertyId; }
    public String getPropertyName() { return propertyName; }
    public String getLandlordId() { return landlordId; }
    public String getRequestId() { return requestId; }
    public String getAction() { return action; }
    public String getOutcome() { return outcome; }
    public String getAdminId() { return adminId; }
    public String getReason() { return reason; }
    public String getDetails() { return details; }
    public LocalDateTime getOccurredAt() { return occurredAt; }
}
