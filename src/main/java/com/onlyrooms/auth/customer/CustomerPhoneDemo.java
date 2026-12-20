package com.onlyrooms.auth.customer;

import com.mongodb.client.model.IndexOptions;
import java.util.Date;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;
import static com.mongodb.client.model.Filters.*;

/** Console authentication is deliberately limited to an isolated loopback demo. */
@Configuration(proxyBeanMethods = false)
public class CustomerPhoneDemo {
    private final MongoTemplate mongo;
    private final Environment environment;
    private final boolean configured;
    private volatile boolean ready;
    public CustomerPhoneDemo(MongoTemplate mongo, Environment environment,
            @Value("${onlyrooms.customer-phone-auth.demo-enabled:false}") boolean configured) {
        this.mongo = mongo; this.environment = environment; this.configured = configured;
    }
    public boolean enabled() {
        return ready && configured && !environment.acceptsProfiles(Profiles.of("prod", "production"));
    }
    @Bean
    ApplicationRunner customerPhoneIndexes() {
        return args -> {
            if (!configured || environment.acceptsProfiles(Profiles.of("prod", "production"))) return;
            String bind = environment.getProperty("server.address", "");
            if (!"127.0.0.1".equals(bind) && !"::1".equals(bind))
                throw new IllegalStateException("Customer console OTP requires an explicit loopback server.address.");
            // Preserve global contact uniqueness and nullable email support; never drop indexes.
            var indexes = mongo.getCollection("users").listIndexes().into(new java.util.ArrayList<Document>());
            for (String field : java.util.List.of("email", "phone")) {
                Document key = new Document(field, 1);
                Document filter = new Document(field, new Document("$type", "string"));
                boolean valid = indexes.stream().anyMatch(index -> key.equals(index.get("key"))
                        && Boolean.TRUE.equals(index.get("unique")) && filter.equals(index.get("partialFilterExpression")));
                boolean incompatible = indexes.stream().anyMatch(index -> key.equals(index.get("key"))
                        && Boolean.TRUE.equals(index.get("unique")) && !filter.equals(index.get("partialFilterExpression")));
                if (!valid || incompatible) throw new IllegalStateException("Customer phone authentication requires compatible unique contact indexes.");
            }
            mongo.getCollection("customer_login_challenges").createIndex(new Document("deleteAt", 1),
                    new IndexOptions().name("ttl_customer_login_challenges").expireAfter(0L, TimeUnit.SECONDS));
            mongo.getCollection("customer_demo_sessions").createIndex(new Document("expiresAt", 1),
                    new IndexOptions().name("ttl_customer_demo_sessions").expireAfter(0L, TimeUnit.SECONDS));
            ready = true;
        };
    }
    public void requireLocal(String address) {
        if (!enabled() || !("127.0.0.1".equals(address) || "::1".equals(address)
                || "0:0:0:0:0:0:0:1".equals(address)))
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Phone sign-in is unavailable.");
    }
    public String open(String userId, long seconds) {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Phone sign-in is unavailable.");
        String id = UUID.randomUUID().toString();
        mongo.getCollection("customer_demo_sessions").insertOne(new Document("_id", id)
                .append("userId", userId).append("expiresAt", new Date(System.currentTimeMillis() + seconds * 1000L)));
        return id;
    }
    public boolean valid(Jwt jwt) {
        if (!enabled() || !"TENANT".equals(jwt.getClaimAsString("role"))) return false;
        String id = jwt.getClaimAsString("customerDemoSession");
        if (id == null || !id.matches("[0-9a-f-]{36}")) return false;
        try {
            return mongo.getCollection("customer_demo_sessions").find(and(eq("_id", id), eq("userId", jwt.getSubject()),
                    gt("expiresAt", new Date()))).projection(new Document("_id", 1)).first() != null;
        } catch (com.mongodb.MongoException unavailable) { return false; }
    }
    public void close(Jwt jwt) {
        String id = jwt.getClaimAsString("customerDemoSession");
        if (id != null) mongo.getCollection("customer_demo_sessions").deleteOne(and(eq("_id", id), eq("userId", jwt.getSubject())));
    }
}
