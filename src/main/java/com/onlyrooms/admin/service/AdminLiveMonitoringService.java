package com.onlyrooms.admin.service;

import com.onlyrooms.admin.dto.AdminLiveOwnerPage;
import com.onlyrooms.admin.dto.AdminLiveOwnerResponse;
import com.onlyrooms.admin.dto.AdminOwnerPropertiesResponse;
import com.onlyrooms.property.dto.PropertyMonitoringResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationOperation;
import org.springframework.data.mongodb.core.query.BasicQuery;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AdminLiveMonitoringService {

    private final MongoTemplate mongo;
    private final UserRepository users;

    public AdminLiveMonitoringService(MongoTemplate mongo, UserRepository users) {
        this.mongo = mongo;
        this.users = users;
    }

    public AdminLiveOwnerPage getOwners(String adminId, int page, int size) {
        requireAdmin(adminId);
        long offset = validatePagination(page, size);

        // Group BEFORE pagination: an owner with many properties is one row.
        // The facet gives both the owner page and owner count from this query.
        Document row = mongo.aggregate(
                ownerAggregation(offset, size), Property.class, Document.class
        ).getUniqueMappedResult();

        List<Document> groups = row == null
                ? List.of() : row.getList("items", Document.class, List.of());
        long total = totalFromFacet(row);
        List<String> ids = groups.stream()
                .map(group -> group.getString("_id")).toList();

        // One batch lookup, not one user query per hotel/owner.
        Map<String, String> names = new HashMap<>();
        if (!ids.isEmpty()) {
            for (User owner : users.findAllById(ids)) {
                names.put(owner.getId(), displayName(owner));
            }
        }

        List<AdminLiveOwnerResponse> items = groups.stream().map(group -> {
            String ownerId = group.getString("_id");
            return new AdminLiveOwnerResponse(
                    ownerId,
                    names.getOrDefault(ownerId, "Owner account unavailable"),
                    ((Number) group.get("livePropertyCount")).longValue()
            );
        }).toList();

        return new AdminLiveOwnerPage(items, page, size, total, pages(total, size));
    }

    public AdminOwnerPropertiesResponse getOwnerProperties(
            String adminId, String ownerId, String scope, int page, int size) {
        requireAdmin(adminId);
        long offset = validatePagination(page, size);
        if (ownerId == null || ownerId.isBlank() || ownerId.length() > 256) {
            throw badRequest("A valid owner ID is required");
        }
        if (!"live".equals(scope) && !"all".equals(scope)) {
            throw badRequest("Scope must be live or all");
        }

        // 'all' is an explicit administrator-only management view. It must
        // never feed the default live list or a customer discovery endpoint.
        Document filter = "live".equals(scope) ? liveFilter() : new Document();
        filter.put("landlordId", ownerId);
        Query countQuery = new BasicQuery(filter);
        long total = mongo.count(countQuery, Property.class);
        Query query = new BasicQuery(filter)
                .with(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id")))
                .skip(offset).limit(size);
        List<PropertyMonitoringResponse> items = mongo.find(query, Property.class)
                .stream().map(PropertyMonitoringResponse::from).toList();
        String name = users.findById(ownerId)
                .map(AdminLiveMonitoringService::displayName)
                .orElse("Owner account unavailable");

        return new AdminOwnerPropertiesResponse(
                ownerId, name, scope, items, page, size, total, pages(total, size)
        );
    }

    static Aggregation ownerAggregation(long offset, int size) {
        List<AggregationOperation> operations = new ArrayList<>();
        operations.add(context -> new Document("$match", liveFilter()));
        operations.add(context -> new Document("$group", new Document(
                "_id", "$landlordId").append("livePropertyCount", new Document("$sum", 1))));
        operations.add(context -> new Document("$sort", new Document("_id", 1)));
        operations.add(context -> new Document("$facet", new Document(
                "items", List.of(new Document("$skip", offset), new Document("$limit", size)))
                .append("totals", List.of(new Document("$count", "value")))));
        return Aggregation.newAggregation(operations);
    }

    static Document liveFilter() {
        // Retain the existing legacy null/missing-session compatibility here.
        // A missing value has the same meaning as Property.isSessionLive().
        // Occupancy is separate: a live but occupied hotel is still monitorable.
        return new Document("verificationStatus", "VERIFIED")
                .append("status", "ACTIVE")
                .append("archived", new Document("$ne", true))
                .append("adminSuspended", new Document("$ne", true))
                .append("liveSession", new Document("$in", Arrays.asList(true, null)))
                .append("pendingLocationReservation", null)
                .append("pendingLocationDecision", null)
                .append("landlordId", new Document("$type", "string").append("$ne", ""));
    }

    private void requireAdmin(String adminId) {
        if (adminId == null || adminId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is required");
        }
        User admin = users.findById(adminId).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication is no longer valid"));
        if (admin.getRole() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Administrator access is required");
        }
    }

    private static long validatePagination(int page, int size) {
        long offset = (long) page * size;
        if (page < 0 || size < 1 || size > 100 || offset > 100_000L) {
            throw badRequest("Page must be nonnegative, size must be 1 to 100, and offset must not exceed 100000");
        }
        return offset;
    }

    private static long totalFromFacet(Document row) {
        if (row == null) return 0L;
        List<Document> totals = row.getList("totals", Document.class, List.of());
        return totals.isEmpty() ? 0L : ((Number) totals.get(0).get("value")).longValue();
    }

    private static long pages(long total, int size) {
        return total / size + (total % size == 0 ? 0 : 1);
    }

    private static String displayName(User owner) {
        String name = owner.getFullName();
        return name == null || name.isBlank() ? "Unnamed owner" : name.strip();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
