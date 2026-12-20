package com.onlyrooms.property.service;

import com.onlyrooms.property.entity.Property;

import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PropertySessionRecoveryService {

    private static final Logger log =
            LoggerFactory.getLogger(
                    PropertySessionRecoveryService.class
            );

    private final MongoTemplate mongoTemplate;
    private final PropertySessionActivityService activityService;

    public PropertySessionRecoveryService(
            MongoTemplate mongoTemplate,
            PropertySessionActivityService activityService) {

        this.mongoTemplate = mongoTemplate;
        this.activityService = activityService;
    }

    @Scheduled(
            fixedDelayString =
                    "${onlyrooms.session.recovery.delay-ms:5000}",
            initialDelayString =
                    "${onlyrooms.session.recovery.initial-delay-ms:5000}"
    )
    public void recoverPendingEvents() {

        Query query = new Query(
                Criteria.where("pendingSessionEvent").ne(null)
        );

        query.with(Sort.by(Sort.Direction.ASC, "_id"));

        try (Stream<Property> properties =
                     mongoTemplate.stream(query, Property.class)) {

            properties.forEach(this::recoverProperty);

        } catch (RuntimeException exception) {

            log.warn(
                    "Session activity recovery scan failed. "
                            + "Recovery will retry. Error type: {}",
                    exception.getClass().getSimpleName()
            );
        }
    }

    private void recoverProperty(Property property) {

        if (property.getPendingSessionEvent() == null) {
            return;
        }

        try {

            activityService.flushPending(property);

        } catch (ResponseStatusException exception) {

            if (exception.getStatusCode()
                    .equals(HttpStatus.CONFLICT)) {

                log.debug(
                        "Concurrent session recovery detected "
                                + "for property {}",
                        property.getId()
                );

                return;
            }

            log.warn(
                    "Session event recovery deferred for property {}. "
                            + "HTTP status: {}",
                    property.getId(),
                    exception.getStatusCode()
            );

        } catch (RuntimeException exception) {

            log.warn(
                    "Session event recovery deferred for property {}. "
                            + "Error type: {}",
                    property.getId(),
                    exception.getClass().getSimpleName()
            );
        }
    }
}
