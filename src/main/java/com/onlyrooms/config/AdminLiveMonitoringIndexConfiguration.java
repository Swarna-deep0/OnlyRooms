package com.onlyrooms.config;

import com.onlyrooms.property.entity.Property;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;

@Configuration
public class AdminLiveMonitoringIndexConfiguration {
    @Bean
    ApplicationRunner adminLiveMonitoringIndexes(MongoTemplate mongo) {
        return args -> {
            // These are additive, non-unique indexes; no existing index is removed.
            mongo.indexOps(Property.class).createIndex(new Index()
                    .on("verificationStatus", Sort.Direction.ASC)
                    .on("status", Sort.Direction.ASC)
                    .on("liveSession", Sort.Direction.ASC)
                    .on("landlordId", Sort.Direction.ASC)
                    .named("idx_admin_live_owners"));
            mongo.indexOps(Property.class).createIndex(new Index()
                    .on("landlordId", Sort.Direction.ASC)
                    .on("createdAt", Sort.Direction.DESC)
                    .on("_id", Sort.Direction.DESC)
                    .named("idx_admin_owner_properties_created_id"));
        };
    }
}
