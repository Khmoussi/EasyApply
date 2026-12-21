package com.example.EasyApply.scraping;

import com.example.EasyApply.Data.CompanyDetailsRequest;
import com.example.EasyApply.Services.ContactLibraryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Finds a contact email for each company website: the homepage first, then the most promising contact /
 * legal / careers pages (at most {@code max-pages-per-site}). Websites are crawled once per request even when
 * several job offers point at them, results are cached for a day, and websites already in the shared directory
 * are answered from the database.
 */
@Service
public class ScrapService {

    private static final Logger log = LoggerFactory.getLogger(ScrapService.class);
    private static final List<String> FALLBACK_PATHS = List.of(
            "/contact", "/contact-us", "/contactus", "/contact.html", "/kontakt", "/impressum",
            "/mentions-legales", "/fr/contact", "/en/contact", "/careers", "/jobs");
    private static final Duration CACHE_FOUND = Duration.ofHours(24);
    private static final Duration CACHE_NOT_FOUND = Duration.ofHours(6);
    private static final int CACHE_MAX_ENTRIES = 5000;

    public enum Status { FOUND, NOT_FOUND, UNREACHABLE, INVALID_URL, TIMEOUT }

    public record SiteResult(String website, Status status, String email, List<String> emails) {
        static SiteResult of(String website, Status status) {
            return new SiteResult(website, status, null, List.of());
        }
    }

    public record CompanyResult(CompanyDetailsRequest company, SiteResult site) {
    }

    private record CacheEntry(SiteResult result, Instant expiresAt) {
    }

    private final SafeHttpFetcher fetcher;
    private final ContactLibraryService contactLibrary;
    private final Semaphore globalSlots;
    private final int maxPagesPerSite;
    private final Duration siteTimeout;
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    public ScrapService(
            SafeHttpFetcher fetcher,
            ContactLibraryService contactLibrary,
            @Value("${easyapply.scraper.max-concurrency:12}") int maxConcurrency,
            @Value("${easyapply.scraper.max-pages-per-site:5}") int maxPagesPerSite,
            @Value("${easyapply.scraper.site-timeout-seconds:25}") int siteTimeoutSeconds
    ) {
        this.fetcher = fetcher;
        this.contactLibrary = contactLibrary;
        this.globalSlots = new Semaphore(Math.max(1, maxConcurrency), true);
        this.maxPagesPerSite = Math.max(1, maxPagesPerSite);
        this.siteTimeout = Duration.ofSeconds(Math.max(5, siteTimeoutSeconds));
    }

    /** One result per company, in the input order, within {@code budget}. */
    public List<CompanyResult> scrape(List<CompanyDetailsRequest> companies, Duration budget) {
        Instant requestDeadline = Instant.now().plus(budget);
        Map<String, String> siteByKey = new LinkedHashMap<>();
        for (CompanyDetailsRequest company : companies) {
            String url = normalizeUrl(company.getWebsite());
            if (url != null) {
                siteByKey.putIfAbsent(cacheKey(url), url);
            }
        }

        Map<String, SiteResult> bySite = new ConcurrentHashMap<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Map<String, Future<SiteResult>> futures = new LinkedHashMap<>();
            for (Map.Entry<String, String> site : siteByKey.entrySet()) {
                futures.put(site.getKey(), executor.submit(() -> scrapeSite(site.getValue(), requestDeadline)));
            }
            for (Map.Entry<String, Future<SiteResult>> entry : futures.entrySet()) {
                long waitMs = Math.max(0, Duration.between(Instant.now(), requestDeadline).toMillis()) + 500;
                SiteResult result;
                try {
                    result = entry.getValue().get(waitMs, TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    entry.getValue().cancel(true);
                    result = SiteResult.of(siteByKey.get(entry.getKey()), Status.TIMEOUT);
                } catch (ExecutionException e) {
                    log.debug("Scrape failed for {}: {}", entry.getKey(), e.getCause() == null ? e : e.getCause().toString());
                    result = SiteResult.of(siteByKey.get(entry.getKey()), Status.UNREACHABLE);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    result = SiteResult.of(siteByKey.get(entry.getKey()), Status.TIMEOUT);
                }
                bySite.put(entry.getKey(), result);
            }
            executor.shutdownNow();
        }

        List<CompanyResult> results = new ArrayList<>(companies.size());
        for (CompanyDetailsRequest company : companies) {
            String url = normalizeUrl(company.getWebsite());
            SiteResult site = url == null
                    ? SiteResult.of(company.getWebsite(), Status.INVALID_URL)
                    : bySite.getOrDefault(cacheKey(url), SiteResult.of(url, Status.TIMEOUT));
            results.add(new CompanyResult(company, site));
        }
        return results;
    }

    private SiteResult scrapeSite(String url, Instant requestDeadline) throws InterruptedException {
        String key = cacheKey(url);
        CacheEntry cached = cache.get(key);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            return cached.result();
        }

        List<String> known = contactLibrary.knownEmailsForWebsite(url);
        if (!known.isEmpty()) {
            Map<String, Integer> found = new LinkedHashMap<>();
            known.forEach(email -> found.put(email.toLowerCase(Locale.ROOT), 0));
            SiteResult result = toResult(url, EmailExtractor.rank(found, EmailExtractor.hostOf(url)));
            remember(key, result);
            return result;
        }

        long waitMs = Duration.between(Instant.now(), requestDeadline).toMillis();
        if (waitMs <= 0 || !globalSlots.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) {
            return SiteResult.of(url, Status.TIMEOUT);
        }
        try {
            Instant deadline = min(requestDeadline, Instant.now().plus(siteTimeout));
            SiteResult result = crawl(url, deadline);
            if (result.status() != Status.TIMEOUT) {
                remember(key, result);
            }
            return result;
        } finally {
            globalSlots.release();
        }
    }

    private SiteResult crawl(String url, Instant deadline) {
        SafeHttpFetcher.Page home = fetcher.fetch(url, deadline);
        if (home == null && url.startsWith("https://")) {
            home = fetcher.fetch("http://" + url.substring("https://".length()), deadline);
        }
        if (home == null) {
            return SiteResult.of(url, Instant.now().isAfter(deadline) ? Status.TIMEOUT : Status.UNREACHABLE);
        }
        String host = EmailExtractor.hostOf(home.finalUrl());
        Map<String, Integer> found = new LinkedHashMap<>(EmailExtractor.extract(home.document()));
        if (hasGoodEmail(found, host)) {
            return toResult(url, EmailExtractor.rank(found, host));
        }

        Set<String> queue = new LinkedHashSet<>(EmailExtractor.contactLinks(home.document(), home.finalUrl()));
        String origin = originOf(home.finalUrl());
        if (origin != null) {
            for (String path : FALLBACK_PATHS) {
                queue.add(origin + path);
            }
        }
        Set<String> visited = new LinkedHashSet<>();
        visited.add(stripSlash(home.finalUrl()));
        int pages = 1;
        for (String next : queue) {
            if (pages >= maxPagesPerSite || Instant.now().isAfter(deadline)) {
                break;
            }
            if (!visited.add(stripSlash(next))) {
                continue;
            }
            SafeHttpFetcher.Page page = fetcher.fetch(next, deadline);
            pages++;
            if (page == null) {
                continue;
            }
            EmailExtractor.extract(page.document()).forEach((email, score) -> found.merge(email, score, Math::max));
            if (hasGoodEmail(found, host)) {
                break;
            }
        }
        return toResult(url, EmailExtractor.rank(found, host));
    }

    /** Stop crawling once there is an address on the site's own domain. */
    private static boolean hasGoodEmail(Map<String, Integer> found, String host) {
        if (found.isEmpty()) {
            return false;
        }
        List<EmailExtractor.Candidate> ranked = EmailExtractor.rank(found, host);
        return !ranked.isEmpty() && ranked.get(0).score() >= 100;
    }

    private static SiteResult toResult(String url, List<EmailExtractor.Candidate> ranked) {
        if (ranked.isEmpty()) {
            return SiteResult.of(url, Status.NOT_FOUND);
        }
        List<String> emails = ranked.stream().map(EmailExtractor.Candidate::email).limit(5).toList();
        return new SiteResult(url, Status.FOUND, emails.get(0), emails);
    }

    private void remember(String key, SiteResult result) {
        if (cache.size() >= CACHE_MAX_ENTRIES) {
            Instant now = Instant.now();
            cache.entrySet().removeIf(e -> e.getValue().expiresAt().isBefore(now));
            if (cache.size() >= CACHE_MAX_ENTRIES) {
                cache.clear();
            }
        }
        Duration ttl = result.status() == Status.FOUND ? CACHE_FOUND : CACHE_NOT_FOUND;
        cache.put(key, new CacheEntry(result, Instant.now().plus(ttl)));
    }

    /** "acme.com" → "https://acme.com"; null for anything that isn't a plausible public http(s) URL. */
    static String normalizeUrl(String website) {
        if (website == null) {
            return null;
        }
        String raw = website.trim();
        if (raw.isEmpty() || raw.length() > 500 || raw.contains(" ")) {
            return null;
        }
        if (!raw.matches("(?i)^https?://.*")) {
            if (raw.contains("://")) {
                return null;
            }
            raw = "https://" + raw;
        }
        int hash = raw.indexOf('#');
        if (hash >= 0) {
            raw = raw.substring(0, hash);
        }
        String host = EmailExtractor.hostOf(raw);
        if (host == null || !host.contains(".") || host.endsWith(".")) {
            return null;
        }
        return raw;
    }

    private static String cacheKey(String url) {
        return ContactLibraryService.normalizeWebsiteKey(url);
    }

    private static String originOf(String url) {
        try {
            java.net.URI uri = java.net.URI.create(url);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }
}
