package com.example.EasyApply.scraping;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.client5.http.protocol.RedirectLocations;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.Charset;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Fetches public web pages for the email crawler: SSRF-safe DNS, at most 5 redirects, short timeouts, a 1.5 MB
 * size cap and a hard per-site deadline. One shared, pooled client for the whole application.
 */
@Component
public class SafeHttpFetcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SafeHttpFetcher.class);
    private static final int MAX_BYTES = 1_500_000;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36";

    public record Page(String requestedUrl, String finalUrl, Document document) {
    }

    private final CloseableHttpClient client;
    private final PoolingHttpClientConnectionManager connectionManager;

    public SafeHttpFetcher(@Value("${easyapply.scraper.allow-private-networks:false}") boolean allowPrivateNetworks) {
        if (allowPrivateNetworks) {
            log.warn("easyapply.scraper.allow-private-networks=true: the crawler can reach internal addresses (tests only!)");
        }
        this.connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(new SafeDnsResolver(allowPrivateNetworks))
                .setMaxConnTotal(128)
                .setMaxConnPerRoute(4)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofSeconds(5))
                        .setSocketTimeout(Timeout.ofSeconds(8))
                        .setTimeToLive(TimeValue.ofMinutes(2))
                        .build())
                .setDefaultSocketConfig(SocketConfig.custom().setSoTimeout(Timeout.ofSeconds(8)).build())
                .build();
        this.client = HttpClients.custom()
                .setConnectionManager(connectionManager)
                .setUserAgent(USER_AGENT)
                .disableCookieManagement()
                .disableAuthCaching()
                .evictExpiredConnections()
                .evictIdleConnections(TimeValue.ofSeconds(30))
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setRedirectsEnabled(true)
                        .setMaxRedirects(5)
                        .setCircularRedirectsAllowed(false)
                        .setConnectionRequestTimeout(Timeout.ofSeconds(5))
                        .setResponseTimeout(Timeout.ofSeconds(8))
                        .build())
                .build();
    }

    /** The page as a parsed document, or null when it isn't a reachable HTML page within the deadline. */
    public Page fetch(String url, Instant deadline) {
        long remainingMs = Duration.between(Instant.now(), deadline).toMillis();
        if (remainingMs < 300) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) {
            return null;
        }
        HttpGet get = new HttpGet(uri);
        get.setHeader("Accept", "text/html,application/xhtml+xml;q=0.9,text/plain;q=0.5,*/*;q=0.1");
        get.setHeader("Accept-Language", "en;q=0.9,fr;q=0.8,*;q=0.5");
        get.setConfig(RequestConfig.custom()
                .setRedirectsEnabled(true)
                .setMaxRedirects(5)
                .setCircularRedirectsAllowed(false)
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(Math.min(5000, remainingMs)))
                .setResponseTimeout(Timeout.ofMilliseconds(Math.min(8000, remainingMs)))
                .build());
        HttpClientContext context = HttpClientContext.create();
        try {
            return client.execute(get, context, response -> {
                HttpEntity entity = response.getEntity();
                if (response.getCode() != 200 || entity == null) {
                    EntityUtils.consume(entity);
                    return null;
                }
                ContentType contentType = ContentType.parseLenient(entity.getContentType());
                String mime = contentType == null || contentType.getMimeType() == null
                        ? "text/html"
                        : contentType.getMimeType().toLowerCase(Locale.ROOT);
                if (!mime.contains("html") && !mime.equals("text/plain")) {
                    get.abort();
                    return null;
                }
                byte[] body = readLimited(entity.getContent(), deadline);
                if (body == null) {
                    get.abort();
                    return null;
                }
                String finalUrl = uri.toString();
                RedirectLocations redirects = context.getRedirectLocations();
                if (redirects != null) {
                    List<URI> all = redirects.getAll();
                    if (!all.isEmpty()) {
                        finalUrl = all.get(all.size() - 1).toString();
                    }
                }
                Charset charset = contentType == null ? null : contentType.getCharset();
                Document document = Jsoup.parse(new ByteArrayInputStream(body), charset == null ? null : charset.name(), finalUrl);
                return new Page(url, finalUrl, document);
            });
        } catch (IOException | RuntimeException e) {
            log.debug("Fetch failed for {}: {}", url, e.toString());
            return null;
        }
    }

    /** Reads at most MAX_BYTES (truncating bigger pages) and gives up at the deadline. */
    private static byte[] readLimited(InputStream in, Instant deadline) throws IOException {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, Math.min(read, MAX_BYTES - out.size()));
                if (out.size() >= MAX_BYTES) {
                    break;
                }
                if (Instant.now().isAfter(deadline)) {
                    return out.size() > 0 ? out.toByteArray() : null;
                }
            }
            return out.toByteArray();
        }
    }

    @Override
    public void destroy() throws IOException {
        client.close();
        connectionManager.close();
    }
}
