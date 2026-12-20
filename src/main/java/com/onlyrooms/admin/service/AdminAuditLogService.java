package com.onlyrooms.admin.service;

import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.admin.repository.AdminAuditLogRepository;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.UUID;

@Service
public class AdminAuditLogService {

    private final AdminAuditLogRepository repository;

    public AdminAuditLogService(AdminAuditLogRepository repository) {
        this.repository = repository;
    }

    public String begin(
            String adminId,
            String action,
            String propertyId,
            String propertyName,
            String landlordId,
            String requestId,
            String reason,
            String details) {

        requireValue(adminId, "Administrator ID");
        requireValue(action, "Action");

        String operationId = UUID.randomUUID().toString();

        repository.save(new AdminAuditLog(
                operationId,
                propertyId,
                propertyName,
                landlordId,
                requestId,
                action,
                "REQUESTED",
                adminId,
                reason,
                details
        ));

        return operationId;
    }

    public void complete(
            String operationId,
            String adminId,
            String action,
            String propertyId,
            String propertyName,
            String landlordId,
            String requestId,
            String reason,
            String details) {

        recordOutcome(
                operationId, adminId, action, propertyId,
                propertyName, landlordId, requestId,
                reason, details, "COMPLETED"
        );
    }

    public void fail(
            String operationId,
            String adminId,
            String action,
            String propertyId,
            String propertyName,
            String landlordId,
            String requestId,
            String reason,
            String details) {

        recordOutcome(
                operationId, adminId, action, propertyId,
                propertyName, landlordId, requestId,
                reason, details, "FAILED"
        );
    }

    private void recordOutcome(
            String operationId,
            String adminId,
            String action,
            String propertyId,
            String propertyName,
            String landlordId,
            String requestId,
            String reason,
            String details,
            String outcome) {

        requireValue(operationId, "Operation ID");
        requireValue(adminId, "Administrator ID");
        requireValue(action, "Action");

        repository.save(new AdminAuditLog(
                operationId,
                propertyId,
                propertyName,
                landlordId,
                requestId,
                action,
                outcome,
                adminId,
                reason,
                details
        ));
    }

    private void requireValue(String value, String field) {
        if (!StringUtils.hasText(value)) {
            throw new IllegalArgumentException(field + " is required.");
        }
    }
}