package com.onlyrooms.auth.host;

import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import com.mongodb.client.model.IndexOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
public class HostAuthIndexConfiguration {
    @Bean
    ApplicationRunner hostAuthIndexes(MongoTemplate mongo, HostAuthFeature feature) {
        return args -> {
            if (!feature.configured()) return;
            MongoCollection<Document> users = mongo.getCollection("users");
            List<Document> indexes = users.listIndexes().into(new ArrayList<>());
            for (String field : List.of("email", "phone", "googleSubject")) {
                String name = indexName(field);
                Document filter = new Document(field, new Document("$type", "string"));
                boolean present = indexes.stream().anyMatch(index -> name.equals(index.getString("name"))
                        && Boolean.TRUE.equals(index.getBoolean("unique"))
                        && new Document(field, 1).equals(index.get("key"))
                        && filter.equals(index.get("partialFilterExpression")));
                boolean old = indexes.stream().anyMatch(index -> new Document(field, 1).equals(index.get("key"))
                        && Boolean.TRUE.equals(index.getBoolean("unique")) && !name.equals(index.getString("name")));
                if (!present || old) throw new IllegalStateException(
                        "Host auth indexes not ready. Run the documented contact-index migration with the application stopped.");
            }
            mongo.getCollection("host_login_challenges").createIndex(new Document("expiresAt", 1),
                    new IndexOptions().name("ttl_host_login_challenges").expireAfter(0L, TimeUnit.SECONDS));
            feature.markIndexesReady();
        };
    }
    private static String indexName(String field) {
        return switch (field) {
            case "email" -> "uq_users_email_present";
            case "phone" -> "uq_users_phone_present";
            default -> "uq_users_google_subject_present";
        };
    }
}
