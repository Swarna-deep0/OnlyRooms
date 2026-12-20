package com.onlyrooms.customer.service;

import com.onlyrooms.customer.dto.CustomerRequestDtos.Page;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportCreateRequest;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportResponse;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportStatus;
import com.onlyrooms.customer.dto.CustomerRequestDtos.SupportUpdateRequest;
import com.onlyrooms.customer.entity.CustomerSupportRequest;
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
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.onlyrooms.customer.service.CustomerRequestValidation.*;

@Service
public class CustomerSupportService {
    private final MongoTemplate mongo;
    private final CustomerAccessService access;
    private final Clock clock;

    @Autowired
    public CustomerSupportService(MongoTemplate mongo, CustomerAccessService access) {
        this(mongo, access, Clock.systemUTC());
    }

    CustomerSupportService(MongoTemplate mongo, CustomerAccessService access, Clock clock) {
        this.mongo = mongo;
        this.access = access;
        this.clock = clock;
    }

    public SupportResponse create(String actorId, SupportCreateRequest request) {
        User user = access.require(actorId, UserRole.TENANT, true);
        if (request == null) throw badRequest("Support request details are required.");
        String key = requestId(request.requestId());
        String subject = text(request.subject(), "Subject", 5, 120);
        String message = text(request.message(), "Message", 10, 2000);
        String id = documentId(actorId, key);
        CustomerSupportRequest existing = mongo.findById(id, CustomerSupportRequest.class);
        if (existing != null) return replay(existing, actorId, key, subject, message);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        CustomerSupportRequest candidate = new CustomerSupportRequest(id, key, actorId,
                user.getFullName(), subject, message, SupportStatus.OPEN, now, now, 0,
                List.of(new CustomerSupportRequest.Activity(actorId, SupportStatus.OPEN, now, null)));
        try {
            return SupportResponse.from(mongo.insert(candidate));
        } catch (DuplicateKeyException duplicate) {
            CustomerSupportRequest saved = mongo.findById(id, CustomerSupportRequest.class);
            if (saved != null) return replay(saved, actorId, key, subject, message);
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This request could not be saved. Refresh your support history before retrying.");
        }
    }

    public Page<SupportResponse> forCustomer(String actorId, int page, int size) {
        access.require(actorId, UserRole.TENANT, false);
        return list(Criteria.where("requesterId").is(actorId), page, size);
    }

    public Page<SupportResponse> forAdmin(String actorId, int page, int size) {
        access.require(actorId, UserRole.ADMIN, false);
        return list(new Criteria(), page, size);
    }

    public SupportResponse update(String actorId, String id, SupportUpdateRequest request) {
        access.require(actorId, UserRole.ADMIN, false);
        if (request == null || request.status() == null) throw badRequest("Choose a support status.");
        long expected = revision(request.expectedRevision());
        String reply = text(request.reply(), "Reply", 1, 2000);
        String requestId = text(id, "Request ID", 1, 100);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        // Revision, reply and activity are committed together on standalone MongoDB.
        Query match = Query.query(Criteria.where("_id").is(requestId).and("revision").is(expected)
                .and("activity.99").exists(false));
        Update change = new Update().set("status", request.status()).set("updatedAt", now)
                .inc("revision", 1).push("activity", new CustomerSupportRequest.Activity(
                        actorId, request.status(), now, reply));
        CustomerSupportRequest saved = mongo.findAndModify(match, change,
                FindAndModifyOptions.options().returnNew(true), CustomerSupportRequest.class);
        if (saved != null) return SupportResponse.from(saved);
        if (mongo.findById(requestId, CustomerSupportRequest.class) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Support request not found.");
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,
                "The support request changed or its reply limit was reached. Refresh before replying.");
    }

    private Page<SupportResponse> list(Criteria filter, int pageNumber, int size) {
        page(pageNumber, size);
        long count = mongo.count(Query.query(filter), CustomerSupportRequest.class);
        Query query = Query.query(filter)
                .with(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id")))
                .skip((long) pageNumber * size).limit(size);
        List<SupportResponse> items = mongo.find(query, CustomerSupportRequest.class)
                .stream().map(SupportResponse::from).toList();
        return Page.of(items, pageNumber, size, count);
    }

    private SupportResponse replay(CustomerSupportRequest existing, String actorId,
            String key, String subject, String message) {
        if (!actorId.equals(existing.requesterId()) || !key.equals(existing.requestId())
                || !subject.equals(existing.subject()) || !message.equals(existing.message())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This request identifier was already used for different support details.");
        }
        return SupportResponse.from(existing);
    }
}
