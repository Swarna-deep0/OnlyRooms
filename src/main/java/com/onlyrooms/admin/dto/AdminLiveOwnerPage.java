package com.onlyrooms.admin.dto;

import java.util.List;

public record AdminLiveOwnerPage(
        List<AdminLiveOwnerResponse> items,
        int page,
        int size,
        long totalItems,
        long totalPages) {
    public AdminLiveOwnerPage {
        items = List.copyOf(items);
    }
}
