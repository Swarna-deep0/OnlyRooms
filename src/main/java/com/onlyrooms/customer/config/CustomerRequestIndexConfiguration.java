package com.onlyrooms.customer.config;

import com.onlyrooms.customer.entity.CustomerBookingRequest;
import com.onlyrooms.customer.entity.CustomerSupportRequest;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexOperations;

/** Indexes only the new request collections; no existing property/user data is rewritten. */
@Configuration(proxyBeanMethods = false)
public class CustomerRequestIndexConfiguration {
    @Bean
    public ApplicationRunner customerRequestIndexes(MongoTemplate mongo) {
        return args -> {
            IndexOperations bookings = mongo.indexOps(CustomerBookingRequest.class);
            bookings.ensureIndex(new Index().on("requesterId", Sort.Direction.ASC)
                    .on("requestId", Sort.Direction.ASC).unique().named("uq_booking_customer_request"));
            bookings.ensureIndex(history("requesterId", "idx_booking_customer_created_id"));
            bookings.ensureIndex(history("landlordId", "idx_booking_landlord_created_id"));
            bookings.ensureIndex(new Index().on("createdAt", Sort.Direction.DESC)
                    .on("_id", Sort.Direction.DESC).named("idx_booking_created_id"));

            IndexOperations support = mongo.indexOps(CustomerSupportRequest.class);
            support.ensureIndex(new Index().on("requesterId", Sort.Direction.ASC)
                    .on("requestId", Sort.Direction.ASC).unique().named("uq_support_customer_request"));
            support.ensureIndex(history("requesterId", "idx_support_customer_created_id"));
            support.ensureIndex(new Index().on("createdAt", Sort.Direction.DESC)
                    .on("_id", Sort.Direction.DESC).named("idx_support_created_id"));
        };
    }

    private Index history(String owner, String name) {
        return new Index().on(owner, Sort.Direction.ASC).on("createdAt", Sort.Direction.DESC)
                .on("_id", Sort.Direction.DESC).named(name);
    }
}
