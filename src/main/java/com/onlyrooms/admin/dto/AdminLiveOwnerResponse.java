package com.onlyrooms.admin.dto;

/** Only the owner identity needed by the administrator's monitoring screen. */
public record AdminLiveOwnerResponse(
        String ownerId,
        String ownerName,
        long livePropertyCount) {
}
