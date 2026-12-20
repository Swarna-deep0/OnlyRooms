package com.onlyrooms.property.service;

import com.onlyrooms.property.entity.Property;
import java.util.Objects;

import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class PropertyAtomicWriter {

    private final MongoTemplate mongoTemplate;

    public PropertyAtomicWriter(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /*
     * Callers must complete ownership, authorization and
     * business-state validation before invoking this method.
     *
     * Only the supplied fields and revision are updated.
     * The entire property document is never replaced.
     */
    public Property update(Property snapshot, Update changes) {

        Objects.requireNonNull(snapshot, "Property is required");
        Objects.requireNonNull(changes, "Update is required");

        if (snapshot.getId() == null
                || snapshot.getId().isBlank()) {

            throw new IllegalArgumentException(
                    "Persisted property ID is required"
            );
        }

        Long currentRevision = snapshot.getWriteRevision();

        long nextRevision = currentRevision == null
                ? 1L
                : Math.addExact(currentRevision, 1L);

        Query query = new Query(
                Criteria.where("_id")
                        .is(snapshot.getId())
                        .and("writeRevision")
                        .is(currentRevision)
        );

        changes.set("writeRevision", nextRevision);

        Property updated = mongoTemplate.findAndModify(
                query,
                changes,
                FindAndModifyOptions.options().returnNew(true),
                Property.class
        );

        if (updated == null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Property state has changed. Refresh and try again."
            );
        }

        return updated;
    }
}
