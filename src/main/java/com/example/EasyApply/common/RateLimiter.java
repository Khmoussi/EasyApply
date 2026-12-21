package com.example.EasyApply.common;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Small in-memory fixed-window limiter, keyed per user and action. Protects paid upstream APIs
 * (Harvest, OpenRouter) and the scraper from bursts. Single-instance by design; swap for a shared
 * store (Redis/Postgres) if the API is ever scaled horizontally.
 */
@Component
public class RateLimiter {

    private final ConcurrentMap<String, Window> windows = new ConcurrentHashMap<>();

    public void check(String action, Object key, int maxRequests, Duration window) {
        long now = System.currentTimeMillis();
        long windowMillis = window.toMillis();
        String id = action + ":" + key;
        Window updated = windows.compute(id, (k, current) -> {
            if (current == null || now - current.startMillis >= windowMillis) {
                return new Window(now, 1);
            }
            return new Window(current.startMillis, current.count + 1);
        });
        if (updated.count > maxRequests) {
            long retryAfter = (updated.startMillis + windowMillis - now + 999) / 1000;
            throw new RateLimitedException(retryAfter);
        }
    }

    @Scheduled(fixedDelay = 300_000)
    void evictExpired() {
        long cutoff = System.currentTimeMillis() - Duration.ofHours(1).toMillis();
        windows.entrySet().removeIf(e -> e.getValue().startMillis < cutoff);
    }

    private record Window(long startMillis, int count) {
    }
}
