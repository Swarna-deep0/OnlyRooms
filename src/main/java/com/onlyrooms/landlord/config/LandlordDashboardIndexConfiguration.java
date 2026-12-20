package com.onlyrooms.landlord.config;

import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.property.entity.Property;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;

/** Additive indexes only. Existing request and property indexes are retained. */
@Configuration(proxyBeanMethods = false)
public class LandlordDashboardIndexConfiguration {
    @Bean
    public ApplicationRunner landlordDashboardIndexes(MongoTemplate mongo) {
        return args -> {
            mongo.indexOps(Property.class).ensureIndex(new Index()
                    .on("landlordId", Sort.Direction.ASC)
                    .on("verificationStatus", Sort.Direction.ASC)
                    .on("createdAt", Sort.Direction.DESC)
                    .on("_id", Sort.Direction.DESC)
                    .named("idx_landlord_property_verification_created_id"));
            // Existing idx_booking_landlord_created_id serves the mixed-status list.
            // This companion supports incoming counts without reading request activity.
            mongo.indexOps(CustomerBookingRequest.class).ensureIndex(new Index()
                    .on("landlordId", Sort.Direction.ASC)
                    .on("status", Sort.Direction.ASC)
                    .on("propertyId", Sort.Direction.ASC)
                    .named("idx_landlord_booking_incoming_property"));
        };
    }
}
