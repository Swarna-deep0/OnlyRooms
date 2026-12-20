package com.onlyrooms.admin.repository;

import com.onlyrooms.admin.entity.AdminAuditLog;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface AdminAuditLogRepository
        extends MongoRepository<AdminAuditLog, String> {

    List<AdminAuditLog> findAllByOrderByOccurredAtDesc(Pageable pageable);

    List<AdminAuditLog> findByPropertyIdOrderByOccurredAtDesc(
            String propertyId,
            Pageable pageable
    );

    List<AdminAuditLog> findByOperationIdOrderByOccurredAtAsc(
            String operationId
    );

    long countByPropertyId(String propertyId);
}