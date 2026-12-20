package com.onlyrooms.admin.controller;

import com.onlyrooms.admin.dto.AdminAuditHistoryResponse;
import com.onlyrooms.admin.service.AdminAuditHistoryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/audit-logs")
public class AdminAuditHistoryController {

    private final AdminAuditHistoryService auditHistoryService;

    public AdminAuditHistoryController(
            AdminAuditHistoryService auditHistoryService) {
        this.auditHistoryService = auditHistoryService;
    }

    @GetMapping
    public ResponseEntity<AdminAuditHistoryResponse> getAuditHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String propertyId) {

        if (page < 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Page must be zero or greater."
            );
        }

        if (size < 1 || size > 100) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Page size must be between 1 and 100."
            );
        }

        AdminAuditHistoryResponse response =
                auditHistoryService.getHistory(page, size, propertyId);

        return ResponseEntity.ok(response);
    }
}