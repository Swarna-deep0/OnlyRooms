package com.onlyrooms.customer.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

final class CustomerRequestValidation {
    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private CustomerRequestValidation() { }

    static String requestId(String value) {
        if (value == null || !UUID.matcher(value).matches()) {
            throw badRequest("A valid request identifier is required.");
        }
        return value.toLowerCase(Locale.ROOT);
    }

    static String text(String value, String field, int min, int max) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() < min || clean.length() > max || clean.indexOf('\0') >= 0) {
            throw badRequest(field + " must contain " + min + " to " + max + " characters.");
        }
        return clean;
    }

    static void page(int page, int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 50) {
            throw badRequest("Page must be between 0 and 10000; size must be between 1 and 50.");
        }
    }

    static long revision(Long value) {
        if (value == null || value < 0) throw badRequest("A valid revision is required.");
        return value;
    }

    static String documentId(String actorId, String requestId) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((actorId + "\n" + requestId).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
