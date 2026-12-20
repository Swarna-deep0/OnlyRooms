package com.onlyrooms.landlord.service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class LandlordGeocodingService {

    private static final int MAX_CACHE_SIZE = 256;
    private static final long CACHE_TTL =
            Duration.ofHours(24).toNanos();

    private static final long MIN_INTERVAL =
            Duration.ofMillis(1050).toNanos();

    private final String baseUrl;
    private final String userAgent;

    private final Semaphore upstreamPermit = new Semaphore(1);

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final LinkedHashMap<String, CachedResult> cache =
            new LinkedHashMap<>(32, 0.75f, true);

    private Long lastRequestStarted;
    private Long blockedUntil;

    private record CachedResult(
            String body,
            long expiresAt
    ) {}

    public LandlordGeocodingService(
            @Value("${onlyrooms.geocoding.base-url:}")
            String baseUrl,
            @Value("${onlyrooms.geocoding.user-agent:OnlyRooms-Development/1.0}")
            String userAgent) {

        String configured = baseUrl.trim();

        while (configured.endsWith("/")) {
            configured = configured.substring(
                    0, configured.length() - 1
            );
        }

        if (!configured.isEmpty()) {

            URI uri = URI.create(configured);

            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getQuery() != null
                    || uri.getFragment() != null) {

                throw new IllegalArgumentException(
                        "Invalid geocoding provider URL"
                );
            }
        }

        this.baseUrl = configured;
        this.userAgent = userAgent;
    }

    public String search(String query) {

        String value = query == null ? "" : query.trim();

        if (value.length() < 3 || value.length() > 160) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Enter a search between 3 and 160 characters"
            );
        }

        return lookup(
                "/search?format=geojson&addressdetails=1"
                        + "&limit=5&q="
                        + URLEncoder.encode(
                                value, StandardCharsets.UTF_8
                        )
        );
    }

    public String reverse(double lat, double lon) {

        if (!Double.isFinite(lat)
                || !Double.isFinite(lon)
                || lat < -90 || lat > 90
                || lon < -180 || lon > 180) {

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Invalid location coordinates"
            );
        }

        return lookup(
                "/reverse?format=geojson&addressdetails=1"
                        + "&lat=" + lat
                        + "&lon=" + lon
        );
    }

    private synchronized String cached(String key) {

        CachedResult result = cache.get(key);

        if (result == null) {
            return null;
        }

        if (System.nanoTime() - result.expiresAt() >= 0) {
            cache.remove(key);
            return null;
        }

        return result.body();
    }

    private synchronized void remember(
            String key, String body) {

        cache.put(
                key,
                new CachedResult(
                        body, System.nanoTime() + CACHE_TTL
                )
        );

        while (cache.size() > MAX_CACHE_SIZE) {

            var iterator = cache.keySet().iterator();
            iterator.next();
            iterator.remove();
        }
    }

    private String lookup(String path) {

        if (baseUrl.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Geocoding provider is not configured"
            );
        }

        String existing = cached(path);

        if (existing != null) {
            return existing;
        }

        if (!upstreamPermit.tryAcquire()) {
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "Location service is busy. Please try again."
            );
        }

        try {

            existing = cached(path);

            if (existing != null) {
                return existing;
            }

            if (blockedUntil != null
                    && blockedUntil - System.nanoTime() > 0) {

                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Location provider is temporarily unavailable"
                );
            }

            if (lastRequestStarted != null) {

                long remaining = MIN_INTERVAL -
                        (System.nanoTime() - lastRequestStarted);

                if (remaining > 0) {
                    Thread.sleep(Duration.ofNanos(remaining));
                }
            }

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("User-Agent", userAgent)
                    .header("Accept", "application/geo+json, application/json")
                    .GET()
                    .build();

            lastRequestStarted = System.nanoTime();

            var future = client.sendAsync(
                    request,
                    HttpResponse.BodyHandlers.ofString()
            );

            HttpResponse<String> response;

            try {
                response = future.get(5, TimeUnit.SECONDS);
            } catch (Exception exception) {
                future.cancel(true);
                throw exception;
            }

            if (response.statusCode() == 429
                    || response.statusCode() == 503) {

                long seconds = 60;

                try {
                    seconds = Math.max(
                            seconds,
                            Long.parseLong(
                                    response.headers()
                                            .firstValue("Retry-After")
                                            .orElse("60")
                            )
                    );
                } catch (NumberFormatException ignored) {
                    // Conservative cooldown.
                }

                blockedUntil = System.nanoTime()
                        + Duration.ofSeconds(
                                Math.min(seconds, 86400)
                        ).toNanos();

                throw new ResponseStatusException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "Location provider is temporarily unavailable"
                );
            }

            if (response.statusCode() == 404) {
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "No mapped address found for this location"
                );
            }

            if (response.statusCode() != 200
                    || response.body().length() > 131072) {

                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Invalid response from location provider"
                );
            }

            Document result = Document.parse(response.body());

            if (!"FeatureCollection".equals(result.getString("type"))
                    || !(result.get("features") instanceof List<?>)) {

                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Invalid geocoding data"
                );
            }

            remember(path, response.body());

            return response.body();

        } catch (ResponseStatusException exception) {

            throw exception;

        } catch (InterruptedException exception) {

            Thread.currentThread().interrupt();

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Location request interrupted"
            );

        } catch (Exception exception) {

            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "Location provider unavailable. Please try again."
            );

        } finally {

            upstreamPermit.release();
        }
    }
}
