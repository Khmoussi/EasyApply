package com.example.EasyApply.scraping;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class SafeHttpFetcherTest {

    private HttpServer server;
    private final AtomicInteger hits = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            hits.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            if (path.equals("/redirect")) {
                exchange.getResponseHeaders().set("Location", "/page");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
                return;
            }
            byte[] body = (path.equals("/file") ? "%PDF-1.4" : "<html><body><a href=\"mailto:hi@acme.io\">hi</a></body></html>")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", path.equals("/file") ? "application/pdf" : "text/html; charset=utf-8");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void neverConnectsToInternalAddressesByDefault() throws Exception {
        SafeHttpFetcher fetcher = new SafeHttpFetcher(false);
        try {
            assertThat(fetcher.fetch(url("/page"), Instant.now().plusSeconds(5))).isNull();
            assertThat(fetcher.fetch("http://localhost:" + server.getAddress().getPort() + "/page", Instant.now().plusSeconds(5))).isNull();
            assertThat(hits.get()).isZero();
        } finally {
            fetcher.destroy();
        }
    }

    @Test
    void followsRedirectsAndSkipsNonHtml() throws Exception {
        SafeHttpFetcher fetcher = new SafeHttpFetcher(true);
        try {
            SafeHttpFetcher.Page page = fetcher.fetch(url("/redirect"), Instant.now().plusSeconds(5));
            assertThat(page).isNotNull();
            assertThat(page.finalUrl()).endsWith("/page");
            assertThat(EmailExtractor.extract(page.document())).containsKey("hi@acme.io");

            assertThat(fetcher.fetch(url("/file"), Instant.now().plusSeconds(5))).isNull();
            assertThat(fetcher.fetch("ftp://127.0.0.1/x", Instant.now().plusSeconds(5))).isNull();
            assertThat(fetcher.fetch(url("/page"), Instant.now().minusSeconds(1))).isNull();
        } finally {
            fetcher.destroy();
        }
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }
}
