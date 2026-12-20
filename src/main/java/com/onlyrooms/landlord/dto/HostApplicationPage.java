package com.onlyrooms.landlord.dto;

import java.util.List;

public record HostApplicationPage(
        List<HostApplicationResponse> items, int page, int size,
        long totalElements, int totalPages) { }
