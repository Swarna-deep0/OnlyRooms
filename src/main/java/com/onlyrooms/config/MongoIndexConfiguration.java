
package com.onlyrooms.config;

import org.bson.Document;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;

@Configuration
public class MongoIndexConfiguration {

    @Bean
    public ApplicationRunner locationChangeRequestIndex(
            MongoTemplate mongoTemplate) {

        return args -> mongoTemplate
                .indexOps("location_change_requests")
                .ensureIndex(
                        new Index()
                                .on("propertyId", Sort.Direction.ASC)
                                .unique()
                                .partial(
                                        PartialIndexFilter.of(
                                                new Document(
                                                        "status",
                                                        "PENDING"
                                                )
                                        )
                                )
                                .named(
                                        "uq_pending_location_change_per_property"
                                )
                );
    }

    // Indexes supporting administrator audit-history retrieval.
    @Bean
    public ApplicationRunner adminAuditHistoryIndexes(
            MongoTemplate mongoTemplate) {

        return args -> {
            var indexOperations =
                    mongoTemplate.indexOps("admin_audit_logs");

            indexOperations.ensureIndex(
                    new Index()
                            .on("occurredAt", Sort.Direction.DESC)
                            .on("_id", Sort.Direction.DESC)
                            .named("idx_audit_occurred_id")
            );

            indexOperations.ensureIndex(
                    new Index()
                            .on("propertyId", Sort.Direction.ASC)
                            .on("occurredAt", Sort.Direction.DESC)
                            .on("_id", Sort.Direction.DESC)
                            .named("idx_audit_property_occurred_id")
            );

            indexOperations.ensureIndex(
                    new Index()
                            .on("operationId", Sort.Direction.ASC)
                            .named("operationId")
            );
        };
    }
}
