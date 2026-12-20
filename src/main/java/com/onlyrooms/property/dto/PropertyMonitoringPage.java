package com.onlyrooms.property.dto;

import java.util.List;

public record PropertyMonitoringPage<T>(

        List<T> items,
        int page,
        int size,
        long totalItems,
        long totalPages

) {
}
