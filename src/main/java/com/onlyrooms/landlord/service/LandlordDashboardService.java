package com.onlyrooms.landlord.service;

import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.BookingStatus;
import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.customer.service.CustomerAccessService;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.OwnedProperty;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.RequestPage;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.StatusUpdate;
import com.onlyrooms.landlord.dto.LandlordDashboardDtos.Summary;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyStatus;
import com.onlyrooms.property.entity.PropertyVerificationStatus;
import com.onlyrooms.user.entity.UserRole;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Autowired;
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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/** Reads the existing collections; only request status/history may be written here. */
@Service
public class LandlordDashboardService {
    private static final Sort NEWEST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id"));
    private final MongoTemplate mongo;
    private final CustomerAccessService access;
    private final Clock clock;

    @Autowired
    public LandlordDashboardService(MongoTemplate mongo, CustomerAccessService access) {
        this(mongo, access, Clock.systemUTC());
    }

    LandlordDashboardService(MongoTemplate mongo, CustomerAccessService access, Clock clock) {
        this.mongo = mongo;
        this.access = access;
        this.clock = clock;
    }

    public RequestPage requests(String owner, int page, int size) {
        requireOwner(owner);
        validatePage(page, size);
        List<String> ids = eligiblePropertyIds(owner);
        if (ids.isEmpty()) return RequestPage.of(List.of(), page, size, 0, 0);

        long count = mongo.count(Query.query(requestOwnership(owner, ids)), CustomerBookingRequest.class);
        long incoming = incomingCount(owner, ids);
        Query query = Query.query(requestOwnership(owner, ids)).with(NEWEST)
                .skip((long) page * size).limit(size);
        List<BookingResponse> items = mongo.find(query, CustomerBookingRequest.class)
                .stream().map(BookingResponse::from).toList();
        return RequestPage.of(items, page, size, count, incoming);
    }

    public BookingResponse request(String owner, String id) {
        requireOwner(owner);
        CustomerBookingRequest request = ownedRequest(owner, validateId(id));
        requireEligibleProperty(owner, request.propertyId());
        return BookingResponse.from(request);
    }

    public BookingResponse updateRequest(String owner, String id, StatusUpdate update) {
        requireOwner(owner);
        String safeId = validateId(id);
        if (update == null || update.status() != BookingStatus.CANCELLED
                || update.expectedRevision() == null || update.expectedRevision() < 0) {
            throw badRequest("Choose Cancelled and provide the current request revision.");
        }
        CustomerBookingRequest current = ownedRequest(owner, safeId);
        // This is a current property check, not a snapshot from when the customer booked.
        // MongoDB standalone cannot transact this check with another collection. The
        // following CAS commits request status, revision and activity together.
        requireEligibleProperty(owner, current.propertyId());
        if (current.status() == BookingStatus.CANCELLED) return BookingResponse.from(current);
        if (current.status() != BookingStatus.REQUESTED
                || current.revision() != update.expectedRevision()) throw changed();

        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Query match = Query.query(Criteria.where("_id").is(safeId)
                .and("landlordId").is(owner).and("propertyId").is(current.propertyId())
                .and("status").is(BookingStatus.REQUESTED)
                .and("revision").is(update.expectedRevision()));
        Update change = new Update().set("status", BookingStatus.CANCELLED).set("updatedAt", now)
                .inc("revision", 1).push("activity", new CustomerBookingRequest.Activity(
                        owner, BookingStatus.CANCELLED, now));
        CustomerBookingRequest saved = mongo.findAndModify(match, change,
                FindAndModifyOptions.options().returnNew(true), CustomerBookingRequest.class);
        if (saved != null) return BookingResponse.from(saved);

        CustomerBookingRequest latest = ownedRequest(owner, safeId);
        requireEligibleProperty(owner, latest.propertyId());
        if (latest.status() == BookingStatus.CANCELLED) return BookingResponse.from(latest);
        throw changed();
    }

    public List<OwnedProperty> properties(String owner, String status) {
        requireOwner(owner);
        if (status != null && !"VERIFIED".equals(status)) {
            throw badRequest("The supported property status filter is VERIFIED.");
        }
        Criteria filter = status == null ? Criteria.where("landlordId").is(owner) : eligibleProperties(owner);
        return mongo.find(Query.query(filter).with(NEWEST), Property.class)
                .stream().map(OwnedProperty::new).toList();
    }

    public Summary summary(String owner) {
        requireOwner(owner);
        Query query = Query.query(Criteria.where("landlordId").is(owner));
        // One owner-scoped projected read supplies all property counters and the
        // eligible ID set. Photos, locations, pending events and activity are not read.
        query.fields().include("_id", "verificationStatus", "status", "archived");
        // Match the existing catalogue's effective state explicitly: Property's
        // Java initializer makes an absent legacy status ACTIVE, but not an
        // explicitly stored null. Counts and request eligibility use that same rule.
        List<Document> owned = mongo.find(query, Document.class, mongo.getCollectionName(Property.class));
        List<String> eligibleIds = owned.stream().filter(LandlordDashboardService::eligible)
                .map(LandlordDashboardService::propertyId).filter(id -> id != null).toList();
        long archived = owned.stream().filter(property -> Boolean.TRUE.equals(property.get("archived"))).count();
        long pending = owned.stream().filter(property -> !Boolean.TRUE.equals(property.get("archived"))
                && ("PENDING".equals(property.get("verificationStatus"))
                    || !property.containsKey("verificationStatus"))).count();
        return new Summary(eligibleIds.size(), owned.size(), pending, archived,
                incomingCount(owner, eligibleIds));
    }

    private void requireOwner(String owner) {
        access.require(owner, UserRole.LANDLORD, false);
    }

    private List<String> eligiblePropertyIds(String owner) {
        Query query = Query.query(eligibleProperties(owner));
        query.fields().include("_id");
        return mongo.find(query, Property.class).stream().map(Property::getId).toList();
    }

    private Criteria eligibleProperties(String owner) {
        return Criteria.where("landlordId").is(owner)
                .and("verificationStatus").is(PropertyVerificationStatus.VERIFIED)
                .and("archived").ne(true)
                .orOperator(Criteria.where("status").is(PropertyStatus.ACTIVE),
                        Criteria.where("status").exists(false));
    }

    private static boolean eligible(Document property) {
        return "VERIFIED".equals(property.get("verificationStatus"))
                && ("ACTIVE".equals(property.get("status")) || !property.containsKey("status"))
                && !Boolean.TRUE.equals(property.get("archived"));
    }

    private static String propertyId(Document property) {
        Object id = property.get("_id");
        if (id instanceof ObjectId objectId) return objectId.toHexString();
        return id instanceof String value ? value : null;
    }

    private Criteria requestOwnership(String owner, List<String> ids) {
        return Criteria.where("landlordId").is(owner).and("propertyId").in(ids);
    }

    private long incomingCount(String owner, List<String> ids) {
        if (ids.isEmpty()) return 0;
        return mongo.count(Query.query(requestOwnership(owner, ids)
                .and("status").is(BookingStatus.REQUESTED)), CustomerBookingRequest.class);
    }

    private CustomerBookingRequest ownedRequest(String owner, String id) {
        CustomerBookingRequest request = mongo.findOne(Query.query(Criteria.where("_id").is(id)
                .and("landlordId").is(owner)), CustomerBookingRequest.class);
        if (request == null) throw notFound();
        return request;
    }

    private void requireEligibleProperty(String owner, String propertyId) {
        if (propertyId == null || !mongo.exists(Query.query(eligibleProperties(owner)
                .and("_id").is(propertyId)), Property.class)) throw notFound();
    }

    private String validateId(String id) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,100}")) {
            throw badRequest("A valid request ID is required.");
        }
        return id;
    }

    private void validatePage(int page, int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 50) {
            throw badRequest("Page must be between 0 and 10000; size must be between 1 and 50.");
        }
    }

    private ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking request not found.");
    }

    private ResponseStatusException changed() {
        return new ResponseStatusException(HttpStatus.CONFLICT,
                "This request changed. Refresh it before trying again.");
    }

    private ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
