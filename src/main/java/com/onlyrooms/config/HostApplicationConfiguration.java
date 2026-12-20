package com.onlyrooms.config;

import com.onlyrooms.landlord.service.HostApplicationFeature;
import org.bson.Document;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class HostApplicationConfiguration {
    @Bean
    public ApplicationRunner hostApplicationIndexes(MongoTemplate mongo, HostApplicationFeature feature) {
        return args -> {
            if (!feature.enabled()) return;
            var indexes = mongo.indexOps("landlord_profiles");
            indexes.ensureIndex(new Index().on("hostApplication.applicationId", Sort.Direction.ASC)
                    .unique().partial(PartialIndexFilter.of(
                            new Document("hostApplication.applicationId", new Document("$type", "string"))))
                    .named("uq_demo_host_application_id"));
            indexes.ensureIndex(new Index().on("hostApplication.status", Sort.Direction.ASC)
                    .on("hostApplication.submittedAt", Sort.Direction.ASC)
                    .on("_id", Sort.Direction.ASC).named("idx_host_application_queue"));
            indexes.ensureIndex(new Index().on("hostApplication.auditPending", Sort.Direction.ASC)
                    .on("hostApplication.reviewedAt", Sort.Direction.ASC)
                    .on("_id", Sort.Direction.ASC).named("idx_host_application_audit_retry"));
        };
    }
}
