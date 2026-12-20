
package com.onlyrooms.admin.service;

import com.onlyrooms.admin.dto.AdminAuditHistoryResponse;
import com.onlyrooms.admin.dto.AdminAuditLogResponse;
import com.onlyrooms.admin.entity.AdminAuditLog;
import com.onlyrooms.admin.repository.AdminAuditLogRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

@Service
public class AdminAuditHistoryService {

    private final AdminAuditLogRepository repository;

    public AdminAuditHistoryService(AdminAuditLogRepository repository) {
        this.repository = repository;
    }

    public AdminAuditHistoryResponse getHistory(
            int page,
            int size,
            String propertyId) {

        if (page < 0) {
            throw new IllegalArgumentException("Page must be zero or greater.");
        }

        if (size < 1 || size > 100) {
            throw new IllegalArgumentException(
                    "Page size must be between 1 and 100."
            );
        }

        PageRequest pageable = PageRequest.of(
                page,
                size,
                Sort.by(Sort.Direction.DESC, "id")
        );

        List<AdminAuditLog> logs;
        long totalItems;

        if (StringUtils.hasText(propertyId)) {
            String normalizedPropertyId = propertyId.trim();

            logs = repository.findByPropertyIdOrderByOccurredAtDesc(
                    normalizedPropertyId,
                    pageable
            );

            totalItems = repository.countByPropertyId(
                    normalizedPropertyId
            );
        } else {
            logs = repository.findAllByOrderByOccurredAtDesc(pageable);
            totalItems = repository.count();
        }

        List<AdminAuditLogResponse> items = logs.stream()
                .map(AdminAuditLogResponse::new)
                .toList();

        return new AdminAuditHistoryResponse(
                items,
                page,
                size,
                totalItems
        );
    }
}
