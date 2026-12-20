package com.onlyrooms.admin.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class PropertySuspensionRequest {

    @NotBlank(message = "Suspension reason is required")
    @Size(
            min = 5,
            max = 500,
            message = "Suspension reason must contain 5 to 500 characters"
    )
    private String reason;

    public String getReason() {
        return reason;
    }

    public void setReason(String reason) {
        this.reason = reason;
    }
}