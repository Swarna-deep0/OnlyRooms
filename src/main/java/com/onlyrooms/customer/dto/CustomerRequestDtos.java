package com.onlyrooms.customer.dto;

import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.customer.entity.CustomerSupportRequest;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class CustomerRequestDtos {
    private CustomerRequestDtos() { }

    public enum StayType { DAILY, HOURLY }
    public enum BookingStatus { REQUESTED, CANCELLED }
    public enum SupportStatus { OPEN, RESOLVED }

    public record AccountResponse(String id, String fullName, String email,
            String phone, UserRole role, boolean emailVerified, boolean phoneVerified) {
        public static AccountResponse from(User user) {
            return new AccountResponse(user.getId(), user.getFullName(), user.getEmail(),
                    user.getPhone(), user.getRole(), user.isEmailVerified(), user.isPhoneVerified());
        }
    }

    public record BookingCreateRequest(
            @NotBlank @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$") String requestId,
            @NotBlank @Size(max = 100) String propertyId,
            @NotNull StayType stayType,
            @NotNull Instant startsAt,
            @NotNull Instant endsAt,
            @Min(1) @Max(20) int guests,
            @Size(max = 1000) String note) { }

    public record CancelRequest(@NotNull @PositiveOrZero Long expectedRevision) { }

    public record SupportCreateRequest(
            @NotBlank @Pattern(regexp = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$") String requestId,
            @NotBlank @Size(min = 5, max = 120) String subject,
            @NotBlank @Size(min = 10, max = 2000) String message) { }

    public record SupportUpdateRequest(
            @NotNull @PositiveOrZero Long expectedRevision,
            @NotNull SupportStatus status,
            @NotBlank @Size(max = 2000) String reply) { }

    public record Page<T>(List<T> items, int page, int size, long totalElements, long totalPages) {
        public Page { items = List.copyOf(items); }
        public static <T> Page<T> of(List<T> items, int page, int size, long count) {
            return new Page<>(items, page, size, count, count == 0 ? 0 : 1 + (count - 1) / size);
        }
    }

    public record BookingHistoryEntry(BookingStatus status, Instant occurredAt) { }

    public record BookingResponse(String id, String propertyId, String propertyName,
            String requesterId, String requesterName, StayType stayType,
            Instant startsAt, Instant endsAt, int guests, String note,
            BookingStatus status, BigDecimal nightlyPriceSnapshot, String currency,
            Instant createdAt, Instant updatedAt, long revision,
            List<BookingHistoryEntry> history) {
        public static BookingResponse from(CustomerBookingRequest request) {
            return new BookingResponse(request.id(), request.propertyId(), request.propertyName(),
                    request.requesterId(), request.requesterName(), request.stayType(),
                    request.startsAt(), request.endsAt(), request.guests(), request.note(),
                    request.status(), request.nightlyPriceSnapshot(), request.currency(),
                    request.createdAt(), request.updatedAt(), request.revision(),
                    request.activity().stream().map(event ->
                            new BookingHistoryEntry(event.status(), event.occurredAt())).toList());
        }
    }

    public record SupportReply(String message, Instant occurredAt, SupportStatus status) { }

    public record SupportResponse(String id, String requesterId, String requesterName,
            String subject, String message, SupportStatus status,
            Instant createdAt, Instant updatedAt, long revision, List<SupportReply> replies) {
        public static SupportResponse from(CustomerSupportRequest request) {
            return new SupportResponse(request.id(), request.requesterId(), request.requesterName(),
                    request.subject(), request.message(), request.status(), request.createdAt(),
                    request.updatedAt(), request.revision(), request.activity().stream()
                    .filter(event -> event.reply() != null)
                    .map(event -> new SupportReply(event.reply(), event.occurredAt(), event.status()))
                    .toList());
        }
    }
}
