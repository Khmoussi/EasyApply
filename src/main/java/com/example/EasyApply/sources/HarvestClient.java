package com.example.EasyApply.sources;

import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.OutboundHttp;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.Function;

/**
 * Harvest API (LinkedIn data) access shared by company and job search: timeouts, error mapping to user-facing
 * messages, bounded parallel detail lookups and a 24 h cache of detail responses (each lookup costs credits).
 */
@Component
public class HarvestClient {

    private static final Logger log = LoggerFactory.getLogger(HarvestClient.class);
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private static final int CACHE_MAX_ENTRIES = 10_000;

    private record Cached(Object value, Instant expiresAt) {
    }

    private final String apiKey;
    private final RestTemplate rest;
    private final ObjectMapper objectMapper;
    private final Semaphore slots;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public HarvestClient(
            @Value("${easyapply.harvest.api-key:}") String apiKey,
            @Value("${easyapply.harvest.max-concurrency:6}") int maxConcurrency
    ) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.rest = OutboundHttp.restTemplate(Duration.ofSeconds(10), Duration.ofSeconds(60));
        this.objectMapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.slots = new Semaphore(Math.max(1, maxConcurrency));
    }

    public void requireConfigured() {
        if (apiKey.isEmpty()) {
            throw ApiException.unavailable(ErrorCodes.PROVIDER_NOT_CONFIGURED,
                    "LinkedIn search isn't available right now. Please try again later.");
        }
    }

    /** GET and parse; failures become user-facing {@link ApiException}s. Returns null for 404 / empty bodies. */
    public <T> T get(URI uri, Class<T> type) {
        requireConfigured();
        HttpHeaders headers = new HttpHeaders();
        headers.set("X-API-Key", apiKey);
        try {
            String body = rest.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), String.class).getBody();
            if (log.isDebugEnabled()) {
                log.debug("Harvest {} -> {}", uri.getPath(), body == null ? "<empty>" : body.substring(0, Math.min(body.length(), 2000)));
            }
            if (body == null || body.isBlank()) {
                return null;
            }
            return objectMapper.readValue(body, type);
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            if (status == 404) {
                return null;
            }
            if (status == 401 || status == 403) {
                log.error("Harvest rejected the API key (HTTP {})", status);
                throw ApiException.unavailable(ErrorCodes.PROVIDER_NOT_CONFIGURED,
                        "LinkedIn search isn't available right now. Please try again later.");
            }
            if (status == 402) {
                log.error("Harvest account has no credits left (HTTP 402)");
                throw ApiException.unavailable(ErrorCodes.PROVIDER_ERROR,
                        "LinkedIn search is temporarily unavailable. Please try again later.");
            }
            if (status == 429) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCodes.PROVIDER_ERROR,
                        "LinkedIn search is busy right now. Please try again in a minute.");
            }
            log.warn("Harvest {} failed with HTTP {}", uri.getPath(), status);
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn search failed. Please try again.");
        } catch (ResourceAccessException e) {
            log.warn("Harvest {} unreachable: {}", uri.getPath(), e.getMessage());
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn search timed out. Please try again.");
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.warn("Harvest {} returned an unreadable response: {}", uri.getPath(), e.getMessage());
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn search failed. Please try again.");
        }
    }

    /** Detail lookup: cached for a day; a failure returns null so one company never fails a whole search. */
    @SuppressWarnings("unchecked")
    public <T> T getCached(String cacheKey, URI uri, Class<T> type) {
        Cached cached = cache.get(cacheKey);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return (T) cached.value();
        }
        try {
            T value = get(uri, type);
            if (value != null) {
                if (cache.size() >= CACHE_MAX_ENTRIES) {
                    Instant now = Instant.now();
                    cache.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
                    if (cache.size() >= CACHE_MAX_ENTRIES) {
                        cache.clear();
                    }
                }
                cache.put(cacheKey, new Cached(value, Instant.now().plus(CACHE_TTL)));
            }
            return value;
        } catch (ApiException e) {
            log.debug("Harvest detail lookup {} failed: {}", cacheKey, e.getMessage());
            return null;
        }
    }

    /** Applies {@code fn} to every item with bounded parallelism; keeps the input order and drops null results. */
    public <I, O> List<O> mapParallel(List<I> items, Function<I, O> fn) {
        List<O> out = new ArrayList<>(items.size());
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<O>> futures = new ArrayList<>(items.size());
            for (I item : items) {
                futures.add(executor.submit(() -> {
                    slots.acquire();
                    try {
                        return fn.apply(item);
                    } finally {
                        slots.release();
                    }
                }));
            }
            for (Future<O> future : futures) {
                try {
                    O value = future.get();
                    if (value != null) {
                        out.add(value);
                    }
                } catch (ExecutionException e) {
                    log.debug("Harvest enrichment failed: {}", e.getCause() == null ? e : e.getCause().toString());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return out;
    }
}
