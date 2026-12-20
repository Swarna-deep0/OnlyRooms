
package com.onlyrooms.admin.dto;

import java.util.List;

public class AdminAuditHistoryResponse {

    private final List<AdminAuditLogResponse> items;
    private final int page;
    private final int size;
    private final long totalItems;
    private final int totalPages;

    public AdminAuditHistoryResponse(
            List<AdminAuditLogResponse> items,
            int page,
            int size,
            long totalItems) {

        this.items = items;
        this.page = page;
        this.size = size;
        this.totalItems = totalItems;
        this.totalPages = size == 0
                ? 0
                : (int) Math.ceil((double) totalItems / size);
    }

    public List<AdminAuditLogResponse> getItems() { return items; }
    public int getPage() { return page; }
    public int getSize() { return size; }
    public long getTotalItems() { return totalItems; }
    public int getTotalPages() { return totalPages; }
}
