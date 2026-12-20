package com.onlyrooms.config;

import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertySessionEvent;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;

import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling
public class PropertySessionConfiguration {

    @Bean
    public ApplicationRunner propertySessionActivityIndexes(
            MongoTemplate mongoTemplate) {

        return args -> {

            mongoTemplate.indexOps(Property.class)
                    .ensureIndex(
                            new Index()
                                    .on("createdAt", Sort.Direction.DESC)
                                    .on("_id", Sort.Direction.DESC)
                                    .named(
                                            "idx_property_monitoring_created_id"
                                    )
                    );

            var indexes = mongoTemplate.indexOps(
                    PropertySessionEvent.class
            );

            indexes.ensureIndex(
                    new Index()
                            .on("propertyId", Sort.Direction.ASC)
                            .on("transitionRevision", Sort.Direction.DESC)
                            .named("idx_session_property_revision")
            );

            // Match the complete property-history sort, including its ID
            // tie-breaker. Keep the existing index for compatible upgrades.
            indexes.ensureIndex(
                    new Index()
                            .on("propertyId", Sort.Direction.ASC)
                            .on("transitionRevision", Sort.Direction.DESC)
                            .on("_id", Sort.Direction.DESC)
                            .named("idx_session_property_revision_id")
            );

            indexes.ensureIndex(
                    new Index()
                            .on("landlordId", Sort.Direction.ASC)
                            .on("occurredAt", Sort.Direction.DESC)
                            .on("_id", Sort.Direction.DESC)
                            .named("idx_session_landlord_occurred")
            );

            indexes.ensureIndex(
                    new Index()
                            .on("occurredAt", Sort.Direction.DESC)
                            .on("_id", Sort.Direction.DESC)
                            .named("idx_session_occurred_id")
            );
        };
    }
}
