package com.onlyrooms.admin.entity;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

@Document(collection = "admin_audit_logs")
public class AdminAuditLog {

    @Id
    private String id;

    @Indexed
    private String operationId;

    @Indexed
    private String propertyId;

    private String propertyName;
    private String landlordId;
    private String requestId;

    @Indexed
    private String action;

    private String outcome;
    private String adminId;
    private String reason;
    private String details;

    @Indexed
    private LocalDateTime occurredAt;

    public AdminAuditLog() {
    }

    public AdminAuditLog(
            String operationId,
            String propertyId,
            String propertyName,
            String landlordId,
            String requestId,
            String action,
            String outcome,
            String adminId,
            String reason,
            String details) {

        this.operationId = operationId;
        this.propertyId = propertyId;
        this.propertyName = propertyName;
        this.landlordId = landlordId;
        this.requestId = requestId;
        this.action = action;
        this.outcome = outcome;
        this.adminId = adminId;
        this.reason = reason;
        this.details = details;
        this.occurredAt = LocalDateTime.now();
    }

    public String getId() { return id; }

    public void setId(String id) {
        this.id = id;
    }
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