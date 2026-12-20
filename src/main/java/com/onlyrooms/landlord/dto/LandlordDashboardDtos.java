package com.onlyrooms.landlord.dto;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingStatus;
import com.onlyrooms.property.dto.PropertyResponse;
import com.onlyrooms.property.entity.Property;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.util.List;

/** Landlord-only response contracts; shared customer/admin DTOs remain unchanged. */
public final class LandlordDashboardDtos {
    private LandlordDashboardDtos() { }

    public record RequestPage(List<BookingResponse> items, int page, int size,
            long totalElements, long totalPages, long verifiedRequestCount) {
        public RequestPage { items = List.copyOf(items); }

        public static RequestPage of(List<BookingResponse> items, int page, int size,
                long count, long incoming) {
            return new RequestPage(items, page, size, count,
                    count == 0 ? 0 : 1 + (count - 1) / size, incoming);
        }
    }

    public record StatusUpdate(@NotNull BookingStatus status,
            @NotNull @PositiveOrZero Long expectedRevision) { }

    public record Summary(long verifiedProperties, long totalProperties,
            long pendingReview, long archivedProperties, long incomingVerifiedRequests) { }

    /** The alias is derived from the established session state, never a second DB flag. */
    public static final class OwnedProperty extends PropertyResponse {
        public OwnedProperty(Property property) { super(property); }

        public boolean isSessionActive() { return isLiveSession(); }
    }
}
