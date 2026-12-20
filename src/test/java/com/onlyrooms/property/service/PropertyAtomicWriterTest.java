package com.onlyrooms.property.service;

import com.onlyrooms.property.entity.Property;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PropertyAtomicWriterTest {

    private MongoTemplate mongoTemplate;
    private PropertyAtomicWriter writer;

    @BeforeEach
    void setUp() {
        mongoTemplate = mock(MongoTemplate.class);
        writer = new PropertyAtomicWriter(mongoTemplate);
    }

    @Test
    void legacyPropertyReceivesFirstRevision() {

        Property snapshot = new Property();
        snapshot.setId("property-1");

        Property updated = new Property();
        updated.setId("property-1");
        updated.setWriteRevision(1L);

        when(mongoTemplate.findAndModify(
                any(Query.class),
                any(Update.class),
                any(FindAndModifyOptions.class),
                eq(Property.class)
        )).thenReturn(updated);

        Property result = writer.update(
                snapshot,
                new Update().set("liveSession", false)
        );

        ArgumentCaptor<Query> queryCaptor =
                ArgumentCaptor.forClass(Query.class);

        ArgumentCaptor<Update> updateCaptor =
                ArgumentCaptor.forClass(Update.class);

        verify(mongoTemplate).findAndModify(
                queryCaptor.capture(),
                updateCaptor.capture(),
                any(FindAndModifyOptions.class),
                eq(Property.class)
        );

        Document query = queryCaptor.getValue().getQueryObject();

        assertTrue(query.containsKey("writeRevision"));
        assertNull(query.get("writeRevision"));

        Document fields = updateCaptor.getValue()
                .getUpdateObject()
                .get("$set", Document.class);

        assertEquals(1L, fields.get("writeRevision"));
        assertEquals(false, fields.get("liveSession"));
        assertSame(updated, result);
    }

    @Test
    void existingRevisionAdvancesByOne() {

        Property snapshot = new Property();
        snapshot.setId("property-2");
        snapshot.setWriteRevision(7L);

        Property updated = new Property();
        updated.setId("property-2");
        updated.setWriteRevision(8L);

        when(mongoTemplate.findAndModify(
                any(Query.class),
                any(Update.class),
                any(FindAndModifyOptions.class),
                eq(Property.class)
        )).thenReturn(updated);

        writer.update(
                snapshot,
                new Update().set("liveSession", true)
        );

        ArgumentCaptor<Query> queryCaptor =
                ArgumentCaptor.forClass(Query.class);

        ArgumentCaptor<Update> updateCaptor =
                ArgumentCaptor.forClass(Update.class);

        verify(mongoTemplate).findAndModify(
                queryCaptor.capture(),
                updateCaptor.capture(),
                any(FindAndModifyOptions.class),
                eq(Property.class)
        );

        assertEquals(
                7L,
                queryCaptor.getValue()
                        .getQueryObject()
                        .get("writeRevision")
        );

        Document fields = updateCaptor.getValue()
                .getUpdateObject()
                .get("$set", Document.class);

        assertEquals(8L, fields.get("writeRevision"));
        assertEquals(true, fields.get("liveSession"));

        // The original snapshot is not silently mutated.
        assertEquals(7L, snapshot.getWriteRevision());
    }

    @Test
    void staleRevisionReturnsConflict() {

        Property snapshot = new Property();
        snapshot.setId("property-3");
        snapshot.setWriteRevision(4L);

        when(mongoTemplate.findAndModify(
                any(Query.class),
                any(Update.class),
                any(FindAndModifyOptions.class),
                eq(Property.class)
        )).thenReturn(null);

        ResponseStatusException error = assertThrows(
                ResponseStatusException.class,
                () -> writer.update(
                        snapshot,
                        new Update().set("liveSession", false)
                )
        );

        assertEquals(
                HttpStatus.CONFLICT,
                error.getStatusCode()
        );

        assertEquals(4L, snapshot.getWriteRevision());
    }

    @Test
    void unpersistedPropertyCannotBeUpdated() {

        Property property = new Property();

        assertThrows(
                IllegalArgumentException.class,
                () -> writer.update(
                        property,
                        new Update().set("liveSession", true)
                )
        );

        verifyNoInteractions(mongoTemplate);
    }
}
