package com.onlyrooms.property.service;

import com.onlyrooms.property.dto.PropertyMonitoringPage;
import com.onlyrooms.property.dto.PropertyMonitoringResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertySessionEvent;
import com.onlyrooms.property.repository.PropertyRepository;

import com.onlyrooms.user.entity.User;
import com.onlyrooms.user.entity.UserRole;
import com.onlyrooms.user.repository.UserRepository;

import java.util.List;
import java.util.function.Function;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PropertySessionHistoryService {

    private final PropertyRepository properties;
    private final UserRepository users;
    private final MongoTemplate mongo;

    public PropertySessionHistoryService(
            PropertyRepository properties,
            UserRepository users,
            MongoTemplate mongo) {

        this.properties = properties;
        this.users = users;
        this.mongo = mongo;
    }

    public PropertyMonitoringPage<PropertySessionEvent>
            getOwnerHistory(
                    String landlordId,
                    String propertyId,
                    int page,
                    int size) {

        requireRole(landlordId, UserRole.LANDLORD);
        validatePagination(page, size);

        properties.findByIdAndLandlordId(
                propertyId,
                landlordId
        ).orElseThrow(() -> new ResponseStatusException(
                HttpStatus.NOT_FOUND,
                "Property not found"
        ));

        Query query = new Query(
                Criteria.where("propertyId")
                        .is(propertyId)
                        .and("landlordId")
                        .is(landlordId)
        );

        return readPage(
                query,
                PropertySessionEvent.class,
                Function.identity(),
                propertyHistorySort(),
                page,
                size
        );
    }

    public PropertyMonitoringPage<PropertySessionEvent>
            getAdminPropertyHistory(
                    String adminId,
                    String propertyId,
                    int page,
                    int size) {

        requireRole(adminId, UserRole.ADMIN);
        validatePagination(page, size);

        if (!properties.existsById(propertyId)) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Property not found"
            );
        }

        Query query = new Query(
                Criteria.where("propertyId")
                        .is(propertyId)
        );

        return readPage(
                query,
                PropertySessionEvent.class,
                Function.identity(),
                propertyHistorySort(),
                page,
                size
        );
    }

    public PropertyMonitoringPage<PropertySessionEvent>
            getAdminActivity(
                    String adminId,
                    int page,
                    int size) {

        requireRole(adminId, UserRole.ADMIN);
        validatePagination(page, size);

        return readPage(
                new Query(),
                PropertySessionEvent.class,
                Function.identity(),
                Sort.by(
                        Sort.Order.desc("occurredAt"),
                        Sort.Order.desc("_id")
                ),
                page,
                size
        );
    }

    public PropertyMonitoringPage<PropertyMonitoringResponse>
            getAdminProperties(
                    String adminId,
                    int page,
                    int size) {

        requireRole(adminId, UserRole.ADMIN);
        validatePagination(page, size);

        // Include verified, pending, rejected, suspended
        // and archived properties for admin monitoring.
        return readPage(
                new Query(),
                Property.class,
                PropertyMonitoringResponse::from,
                Sort.by(
                        Sort.Order.desc("createdAt"),
                        Sort.Order.desc("_id")
                ),
                page,
                size
        );
    }

    private Sort propertyHistorySort() {

        return Sort.by(
                Sort.Order.desc("transitionRevision"),
                Sort.Order.desc("_id")
        );
    }

    private <S, T> PropertyMonitoringPage<T> readPage(
            Query query,
            Class<S> sourceType,
            Function<S, T> mapper,
            Sort sort,
            int page,
            int size) {

        long total = mongo.count(query, sourceType);

        query.with(sort);
        query.skip((long) page * size);
        query.limit(size);

        List<T> items = mongo.find(
                        query,
                        sourceType
                ).stream()
                .map(mapper)
                .toList();

        long totalPages =
                total / size
                        + (total % size == 0 ? 0 : 1);

        return new PropertyMonitoringPage<>(
                items,
                page,
                size,
                total,
                totalPages
        );
    }

    private void validatePagination(int page, int size) {

        if (page < 0 || size < 1 || size > 100
                || (long) page * size > 100_000L) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid pagination: page must be non-negative, "
                            + "size must be between 1 and 100, "
                            + "and offset must not exceed 100000"
            );
        }
    }

    private void requireRole(
            String userId,
            UserRole requiredRole) {

        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Authentication is required"
            );
        }

        User user = users.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED,
                        "Authentication is no longer valid"
                ));

        if (user.getRole() != requiredRole) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Access denied"
            );
        }
    }
}
