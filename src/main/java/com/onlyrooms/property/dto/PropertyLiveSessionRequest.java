package com.onlyrooms.property.dto;

import jakarta.validation.constraints.NotNull;

public record PropertyLiveSessionRequest(

        @NotNull(message = "Live session state is required")
        Boolean live

) {
}
