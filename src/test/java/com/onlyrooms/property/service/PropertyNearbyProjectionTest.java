package com.onlyrooms.property.service;

import com.onlyrooms.landlord.repository.LandlordProfileRepository;
import com.onlyrooms.property.dto.NearbyPropertyResponse;
import com.onlyrooms.property.entity.Property;
import com.onlyrooms.property.entity.PropertyAvailabilityStatus;
import com.onlyrooms.property.entity.PropertyType;
import com.onlyrooms.property.repository.PropertyRepository;
import com.onlyrooms.user.repository.UserRepository;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver;
import org.springframework.data.mongodb.core.convert.QueryMapper;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.query.Query;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Uses Spring's real BSON-to-entity converter on the projected document.
 * MongoDB predicate execution and index selection are covered separately by ITs.
 */
class PropertyNearbyProjectionTest {

    private static final Set<String> PUBLIC_FIELDS = Set.of(
            "_id", "propertyName", "propertyType", "description",
            "address", "city", "state", "latitude", "longitude",
            "availabilityStatus", "nightlyPrice", "roomPhotos",
            "hourlyStayAvailable", "dailyStayAvailable",
            "roomDescription", "amenities"
    );

    private final MongoTemplate mongo = mock(MongoTemplate.class);
    private final PropertyRepository properties = mock(PropertyRepository.class);
    private final LandlordProfileRepository profiles = mock(LandlordProfileRepository.class);
    private final UserRepository users = mock(UserRepository.class);

    private PropertyService service;
    private MongoMappingContext context;
    private MappingMongoConverter converter;

    @BeforeEach
    void setUp() throws Exception {
        MongoCustomConversions conversions = MongoCustomConversions.create(adapter ->
                adapter.bigDecimal(MongoCustomConversions.BigDecimalRepresentation.DECIMAL128));
        context = new MongoMappingContext();
        context.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
        context.afterPropertiesSet();
        converter = new MappingMongoConverter(NoOpDbRefResolver.INSTANCE, context);
        converter.setCustomConversions(conversions);
        converter.afterPropertiesSet();
        service = new PropertyService(properties, profiles, users, mongo);
    }

    @Test
    void projectsBsonBeforeMappingAndPreservesEveryPublicResponseField() {
        Document stored = populatedDocument();
        AtomicReference<Property> materialized = returnProjected(stored);

        List<NearbyPropertyResponse> results = service.findNearbyProperties(
                22.5726, 88.3639, 5, true, false);

        assertEquals(1, results.size());
        NearbyPropertyResponse result = results.getFirst();
        assertAll(
                () -> assertEquals(stored.getObjectId("_id").toHexString(), result.getId()),
                () -> assertEquals("Projection Hotel", result.getPropertyName()),
                () -> assertEquals(PropertyType.HOTEL, result.getPropertyType()),
                () -> assertEquals("Public description", result.getDescription()),
                () -> assertEquals("12 Park Street", result.getAddress()),
                () -> assertEquals("Kolkata", result.getCity()),
                () -> assertEquals("West Bengal", result.getState()),
                () -> assertEquals(Double.valueOf(22.5726), result.getLatitude()),
                () -> assertEquals(Double.valueOf(88.3639), result.getLongitude()),
                () -> assertEquals(PropertyAvailabilityStatus.AVAILABLE, result.getAvailabilityStatus()),
                () -> assertEquals(new BigDecimal("1800.50"), result.getNightlyPrice()),
                () -> assertEquals(List.of("https://example.test/room.jpg"), result.getRoomPhotos()),
                () -> assertTrue(result.isHourlyStayAvailable()),
                () -> assertFalse(result.isDailyStayAvailable()),
                () -> assertEquals("Double room", result.getRoomDescription()),
                () -> assertEquals(List.of("Wi-Fi", "Parking"), result.getAmenities())
        );

        // These values exist in the stored fixture but must never reach the
        // entity materialized for this public query.
        assertAll(
                () -> assertNull(materialized.get().getLandlordId()),
                () -> assertNull(materialized.get().getReviewedBy()),
                () -> assertNull(materialized.get().getAdminSuspensionReason()),
                () -> assertNull(materialized.get().getPendingSessionEvent()),
                () -> assertNull(materialized.get().getWriteRevision()),
                () -> assertNull(materialized.get().getLocation())
        );
        verifyOnlyOneRead();
    }

    @Test
    void missingLegacyFieldsRetainTheirExistingDefaults() {
        Document stored = populatedDocument();
        stored.put("_id", "legacy-property-id");
        for (String field : List.of("hourlyStayAvailable", "dailyStayAvailable",
                "nightlyPrice", "roomDescription", "roomPhotos", "amenities")) {
            stored.remove(field);
        }
        returnProjected(stored);

        NearbyPropertyResponse result = service.findNearbyProperties(
                22.5726, 88.3639, 5, false, false).getFirst();

        assertAll(
                () -> assertEquals("legacy-property-id", result.getId()),
                () -> assertFalse(result.isHourlyStayAvailable()),
                () -> assertTrue(result.isDailyStayAvailable()),
                () -> assertEquals(List.of(), result.getRoomPhotos()),
                () -> assertEquals(List.of(), result.getAmenities()),
                () -> assertNull(result.getNightlyPrice()),
                () -> assertNull(result.getRoomDescription())
        );
        verifyOnlyOneRead();
    }

    @Test
    void nullPhotoAndAmenityListsStillProduceEmptyPublicLists() {
        Document stored = populatedDocument();
        stored.put("roomPhotos", null);
        stored.put("amenities", null);
        returnProjected(stored);

        NearbyPropertyResponse result = service.findNearbyProperties(
                22.5726, 88.3639, 5, true, false).getFirst();

        assertEquals(List.of(), result.getRoomPhotos());
        assertEquals(List.of(), result.getAmenities());
        verifyOnlyOneRead();
    }

    @Test
    void allStayAndCategoryQueriesRetainVisibilityRadiusAndResultLimits() {
        when(mongo.find(any(Query.class), eq(Property.class))).thenReturn(List.of());
        for (boolean hourly : new boolean[] {false, true}) {
            for (boolean apartment : new boolean[] {false, true}) {
                assertEquals(List.of(), service.findNearbyProperties(
                        22.5726, 88.3639, 25, hourly, apartment));

                ArgumentCaptor<Query> captured = ArgumentCaptor.forClass(Query.class);
                verify(mongo).find(captured.capture(), eq(Property.class));
                Query query = captured.getValue();
                assertProjection(query);
                assertEquals(100, query.getLimit());
                assertEquals(0L, query.getSkip());
                // $nearSphere supplies nearest-first ordering; do not add a
                // competing explicit sort when reducing returned fields.
                assertTrue(query.getSortObject().isEmpty());

                Document filter = new QueryMapper(converter).getMappedObject(
                        query.getQueryObject(), context.getPersistentEntity(Property.class));
                assertAll(
                        () -> assertEquals("VERIFIED", filter.get("verificationStatus")),
                        () -> assertEquals("ACTIVE", filter.get("status")),
                        () -> assertEquals("AVAILABLE", filter.get("availabilityStatus")),
                        () -> assertEquals(new Document("$ne", true), filter.get("archived")),
                        () -> assertEquals(new Document("$ne", true), filter.get("adminSuspended")),
                        () -> assertEquals(new Document("$in", Arrays.asList(true, null)),
                                filter.get("liveSession")),
                        () -> assertTrue(filter.containsKey("pendingLocationReservation")),
                        () -> assertNull(filter.get("pendingLocationReservation")),
                        () -> assertTrue(filter.containsKey("pendingLocationDecision")),
                        () -> assertNull(filter.get("pendingLocationDecision")),
                        () -> assertEquals(apartment ? "APARTMENT" : "HOTEL", filter.get("propertyType"))
                );

                Document near = filter.get("location", Document.class)
                        .get("$nearSphere", Document.class);
                Document geometry = near.get("$geometry", Document.class);
                assertEquals("Point", geometry.getString("type"));
                assertEquals(List.of(88.3639, 22.5726), geometry.get("coordinates"));
                assertEquals(25_000.0, ((Number) near.get("$maxDistance")).doubleValue());

                if (hourly) {
                    assertEquals(true, filter.get("hourlyStayAvailable"));
                    assertFalse(filter.containsKey("$or"));
                } else {
                    assertFalse(filter.containsKey("hourlyStayAvailable"));
                    assertEquals(List.of(new Document("dailyStayAvailable", true),
                            new Document("dailyStayAvailable", new Document("$exists", false))),
                            filter.get("$or"));
                }
                verifyNoMoreInteractions(mongo);
                clearInvocations(mongo);
            }
        }
        verifyNoInteractions(properties, profiles, users);
    }

    private AtomicReference<Property> returnProjected(Document stored) {
        AtomicReference<Property> materialized = new AtomicReference<>();
        when(mongo.find(any(Query.class), eq(Property.class))).thenAnswer(invocation -> {
            Query query = invocation.getArgument(0);
            assertProjection(query);
            Document projected = new Document();
            // Apply the actual query's inclusion document before invoking
            // Spring's converter, rather than returning a complete mocked entity.
            for (String field : query.getFieldsObject().keySet()) {
                if (stored.containsKey(field)) projected.put(field, stored.get(field));
            }
            Property result = converter.read(Property.class, projected);
            materialized.set(result);
            return List.of(result);
        });
        return materialized;
    }

    private static void assertProjection(Query query) {
        Document fields = query.getFieldsObject();
        assertEquals(PUBLIC_FIELDS, fields.keySet());
        fields.values().forEach(value -> assertEquals(1, value));
    }

    private void verifyOnlyOneRead() {
        verify(mongo).find(any(Query.class), eq(Property.class));
        verifyNoMoreInteractions(mongo);
        verifyNoInteractions(properties, profiles, users);
    }

    private static Document populatedDocument() {
        return new Document("_id", new ObjectId("507f1f77bcf86cd799439011"))
                .append("propertyName", "Projection Hotel")
                .append("propertyType", "HOTEL")
                .append("description", "Public description")
                .append("address", "12 Park Street")
                .append("city", "Kolkata")
                .append("state", "West Bengal")
                .append("latitude", 22.5726)
                .append("longitude", 88.3639)
                .append("location", new Document("type", "Point")
                        .append("coordinates", List.of(88.3639, 22.5726)))
                .append("availabilityStatus", "AVAILABLE")
                .append("nightlyPrice", new Decimal128(new BigDecimal("1800.50")))
                .append("roomPhotos", List.of("https://example.test/room.jpg"))
                .append("hourlyStayAvailable", true)
                .append("dailyStayAvailable", false)
                .append("roomDescription", "Double room")
                .append("amenities", List.of("Wi-Fi", "Parking"))
                .append("verificationStatus", "VERIFIED")
                .append("status", "ACTIVE")
                .append("liveSession", true)
                .append("landlordId", "private-owner")
                .append("reviewedBy", "private-reviewer")
                .append("adminSuspensionReason", "Historical private reason")
                .append("pendingSessionEvent", new Document("operationId", "private-operation"))
                .append("writeRevision", 99L);
    }
}
