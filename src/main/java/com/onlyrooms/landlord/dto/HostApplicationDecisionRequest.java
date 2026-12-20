package com.onlyrooms.landlord.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record HostApplicationDecisionRequest(
        @NotNull @Min(0) Long expectedRevision,
        @Size(max = 500) String reason) { }
