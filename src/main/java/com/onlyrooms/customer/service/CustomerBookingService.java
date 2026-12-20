package com.onlyrooms.customer.service;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingCreateRequest;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingStatus;
import com.onlyrooms.customer.dto.CustomerRequestDtos.Page;
import com.onlyrooms.customer.dto.CustomerRequestDtos.StayType;
import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.property.dto.NearbyPropertyResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.property.service.PropertyService;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

import static com.onlyrooms.customer.service.CustomerRequestValidation.*;

@Service
public class CustomerBookingService {
    private final MongoTemplate mongo;
    private final CustomerAccessService access;
    private final PropertyService visibility;
    private final PropertyRepository properties;
    private final Clock clock;

    @Autowired
    public CustomerBookingService(MongoTemplate mongo, CustomerAccessService access,
            PropertyService visibility, PropertyRepository properties) {
        this(mongo, access, visibility, properties, Clock.systemUTC());
    }

    CustomerBookingService(MongoTemplate mongo, CustomerAccessService access,
            PropertyService visibility, PropertyRepository properties, Clock clock) {
        this.mongo = mongo;
        this.access = access;
        this.visibility = visibility;
        this.properties = properties;
        this.clock = clock;
    }

    public BookingResponse create(String actorId, BookingCreateRequest request) {
        User customer = access.require(actorId, UserRole.TENANT, true);
        BookingCreateRequest clean = normalize(request);
        String id = documentId(actorId, clean.requestId());
        CustomerBookingRequest existing = mongo.findById(id, CustomerBookingRequest.class);
        if (existing != null) return replay(existing, actorId, clean);

        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        validateDates(clean, now);
        Property property = properties.findById(clean.propertyId()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Property is unavailable."));

        // Keep the established verification, location, suspension and live-session
        // rules in one place. This method must remain the public visibility gate.
        NearbyPropertyResponse available = visibility.getPublicPropertyById(clean.propertyId());
        if (!Objects.equals(available.getId(), clean.propertyId())
                || property.getLandlordId() == null || property.getLandlordId().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Property is unavailable.");
        }
        if (clean.stayType() == StayType.HOURLY && !available.isHourlyStayAvailable()
                || clean.stayType() == StayType.DAILY && !available.isDailyStayAvailable()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This property does not offer the selected stay type.");
        }

        CustomerBookingRequest candidate = new CustomerBookingRequest(id, clean.requestId(),
                actorId, customer.getFullName(), property.getLandlordId(), clean.propertyId(),
                available.getPropertyName(), clean.stayType(), clean.startsAt(), clean.endsAt(),
                clean.guests(), clean.note(), BookingStatus.REQUESTED,
                clean.stayType() == StayType.DAILY ? available.getNightlyPrice() : null,
                "INR", now, now, 0,
                List.of(new CustomerBookingRequest.Activity(actorId, BookingStatus.REQUESTED, now)));
        try {
            return BookingResponse.from(mongo.insert(candidate));
        } catch (DuplicateKeyException duplicate) {
            // A concurrent retry won the deterministic _id/unique-key insert.
            CustomerBookingRequest saved = mongo.findById(id, CustomerBookingRequest.class);
            if (saved != null) return replay(saved, actorId, clean);
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This request could not be saved. Refresh your booking history before retrying.");
        }
    }

    public Page<BookingResponse> forCustomer(String actorId, int page, int size) {
        access.require(actorId, UserRole.TENANT, false);
        return list(Criteria.where("requesterId").is(actorId), page, size);
    }

    public Page<BookingResponse> forLandlord(String actorId, int page, int size) {
        access.require(actorId, UserRole.LANDLORD, false);
        return list(Criteria.where("landlordId").is(actorId), page, size);
    }

    public Page<BookingResponse> forAdmin(String actorId, int page, int size) {
        access.require(actorId, UserRole.ADMIN, false);
        return list(new Criteria(), page, size);
    }

    public BookingResponse cancel(String actorId, String id, Long expectedRevision) {
        access.require(actorId, UserRole.TENANT, true);
        long expected = revision(expectedRevision);
        String requestId = text(id, "Request ID", 1, 100);
        Query ownership = Query.query(Criteria.where("_id").is(requestId)
                .and("requesterId").is(actorId));
        CustomerBookingRequest existing = mongo.findOne(ownership, CustomerBookingRequest.class);
        if (existing == null) throw notFound();
        if (existing.status() == BookingStatus.CANCELLED) return BookingResponse.from(existing);
        if (existing.revision() != expected || existing.status() != BookingStatus.REQUESTED) {
            throw changed();
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Query match = Query.query(Criteria.where("_id").is(requestId).and("requesterId").is(actorId)
                .and("revision").is(expected).and("status").is(BookingStatus.REQUESTED));
        Update update = new Update().set("status", BookingStatus.CANCELLED).set("updatedAt", now)
                .inc("revision", 1)
                .push("activity", new CustomerBookingRequest.Activity(actorId, BookingStatus.CANCELLED, now));
        CustomerBookingRequest saved = mongo.findAndModify(match, update,
                FindAndModifyOptions.options().returnNew(true), CustomerBookingRequest.class);
        if (saved != null) return BookingResponse.from(saved);
        CustomerBookingRequest latest = mongo.findOne(ownership, CustomerBookingRequest.class);
        if (latest != null && latest.status() == BookingStatus.CANCELLED) {
            return BookingResponse.from(latest);
        }
        throw changed();
    }

    private Page<BookingResponse> list(Criteria filter, int pageNumber, int size) {
        page(pageNumber, size);
        long count = mongo.count(Query.query(filter), CustomerBookingRequest.class);
        Query query = Query.query(filter)
                .with(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id")))
                .skip((long) pageNumber * size).limit(size);
        List<BookingResponse> items = mongo.find(query, CustomerBookingRequest.class)
                .stream().map(BookingResponse::from).toList();
        return Page.of(items, pageNumber, size, count);
    }

    private BookingResponse replay(CustomerBookingRequest existing, String actorId,
            BookingCreateRequest request) {
        if (!actorId.equals(existing.requesterId())
                || !request.requestId().equals(existing.requestId())
                || !request.propertyId().equals(existing.propertyId())
                || request.stayType() != existing.stayType()
                || !request.startsAt().equals(existing.startsAt())
                || !request.endsAt().equals(existing.endsAt())
                || request.guests() != existing.guests()
                || !request.note().equals(existing.note())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This request identifier was already used for different booking details.");
        }
        return BookingResponse.from(existing);
    }

    private BookingCreateRequest normalize(BookingCreateRequest request) {
        if (request == null) throw badRequest("Booking details are required.");
        if (request.stayType() == null || request.startsAt() == null || request.endsAt() == null
                || request.guests() < 1 || request.guests() > 20) {
            throw badRequest("Select a stay type, valid dates and between 1 and 20 guests.");
        }
        return new BookingCreateRequest(requestId(request.requestId()),
                text(request.propertyId(), "Property ID", 1, 100), request.stayType(),
                request.startsAt().truncatedTo(ChronoUnit.MILLIS),
                request.endsAt().truncatedTo(ChronoUnit.MILLIS), request.guests(),
                text(request.note(), "Note", 0, 1000));
    }

    private void validateDates(BookingCreateRequest request, Instant now) {
        if (request.startsAt().isBefore(now.minusSeconds(60))
                || request.startsAt().isAfter(now.plus(Duration.ofDays(365)))) {
            throw badRequest("Choose a start time within the next year.");
        }
        Duration maximum = request.stayType() == StayType.HOURLY
                ? Duration.ofHours(24) : Duration.ofDays(31);
        if (!request.endsAt().isAfter(request.startsAt())
                || request.endsAt().isAfter(request.startsAt().plus(maximum))) {
            throw badRequest(request.stayType() == StayType.HOURLY
                    ? "An hourly stay must end after it starts and last no more than 24 hours."
                    : "A daily stay must end after it starts and last no more than 31 days.");
        }
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking request not found.");
    }

    private ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "The booking request changed. Refresh your booking history and try again.");
    }
}
