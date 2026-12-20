package com.onlyrooms.admin.dto;

import com.onlyrooms.property.dto.PropertyMonitoringResponse;
import java.util.List;

public record AdminOwnerPropertiesResponse(
        String ownerId,
        String ownerName,
        String scope,
        List<PropertyMonitoringResponse> items,
        int page,
        int size,
        long totalItems,
        long totalPages) {
    public AdminOwnerPropertiesResponse {
        items = List.copyOf(items);
    }
}
