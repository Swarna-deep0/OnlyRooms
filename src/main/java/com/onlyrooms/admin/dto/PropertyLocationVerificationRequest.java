package com.onlyrooms.admin.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/** Explicit confirmation of an existing location, never a location edit. */
public record PropertyLocationVerificationRequest(
        @NotNull @AssertTrue Boolean confirmed,
        @NotBlank @Size(min = 5, max = 500) String reason,
        @NotNull @PositiveOrZero Long expectedRevision,
        @NotNull Double expectedLatitude,
        @NotNull Double expectedLongitude,
        @NotNull @Size(max = 1000) String expectedAddress,
        @Size(max = 200) String expectedCity,
        @Size(max = 200) String expectedState,
        @Size(max = 30) String expectedPostalCode) {
}
