package com.example.EasyApply.scraping;

import org.jsoup.Jsoup;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EmailExtractorTest {

    @Test
    void findsMailtoCloudflareJsonLdAndObfuscatedAddresses() {
        String html = """
                <html><body>
                  <a href="mailto:Jobs@Acme-Robotics.fr?subject=Hello">Write to us</a>
                  <span class="__cf_email__" data-cfemail="%s">[email protected]</span>
                  <script type="application/ld+json">{"@type":"Organization","email":"info@acme-robotics.fr"}</script>
                  <p>Press: presse [at] acme-robotics [dot] fr</p>
                  <p>Icons: icon@2x.png</p>
                  <p>Never write to noreply@acme-robotics.fr or test@example.com</p>
                </body></html>
                """.formatted(cloudflare("contact@acme-robotics.fr", 0x42));

        Map<String, Integer> found = EmailExtractor.extract(Jsoup.parse(html));

        assertThat(found).containsKeys(
                "jobs@acme-robotics.fr", "contact@acme-robotics.fr", "info@acme-robotics.fr", "presse@acme-robotics.fr");
        assertThat(found).doesNotContainKeys("noreply@acme-robotics.fr", "test@example.com");
        assertThat(found.keySet()).noneMatch(email -> email.endsWith(".png"));
        assertThat(found.get("jobs@acme-robotics.fr")).isGreaterThan(found.get("presse@acme-robotics.fr"));
    }

    @Test
    void ranksHiringMailboxesOnTheCompanyDomainFirst() {
        Map<String, Integer> found = new LinkedHashMap<>();
        found.put("privacy@acme-robotics.fr", 15);
        found.put("contact@acme-robotics.fr", 0);
        found.put("careers@acme-robotics.fr", 0);
        found.put("someone@gmail.com", 15);

        List<EmailExtractor.Candidate> ranked = EmailExtractor.rank(found, "www.acme-robotics.fr");

        assertThat(ranked).extracting(EmailExtractor.Candidate::email).containsExactly(
                "careers@acme-robotics.fr", "contact@acme-robotics.fr", "privacy@acme-robotics.fr", "someone@gmail.com");
    }

    @Test
    void contactLinksStayOnTheSiteAndIgnoreTheHostName() {
        String html = """
                <a href="/about">About us</a>
                <a href="/contact#form">Contact</a>
                <a href="https://twitter.com/teamco">Twitter contact</a>
                <a href="/brochure.pdf">Contact brochure</a>
                <a href="/carri%C3%A8res">Carrières</a>
                <a href="/pricing">Pricing</a>
                """;
        String page = "https://www.teamco-contact.fr/";

        List<String> links = EmailExtractor.contactLinks(Jsoup.parse(html, page), page);

        assertThat(links).containsExactly(
                "https://www.teamco-contact.fr/contact",
                "https://www.teamco-contact.fr/carri%C3%A8res",
                "https://www.teamco-contact.fr/about");
    }

    @Test
    void cleanNormalizesAndRejectsJunk() {
        assertThat(EmailExtractor.clean("Jobs@Acme.io.")).isEqualTo("jobs@acme.io");
        assertThat(EmailExtractor.clean("first.last@acme.co.uk")).isEqualTo("first.last@acme.co.uk");
        assertThat(EmailExtractor.clean("logo@2x.png")).isNull();
        assertThat(EmailExtractor.clean("noreply@acme.io")).isNull();
        assertThat(EmailExtractor.clean("5f3e9a8b7c6d5e4f3a2b@acme.io")).isNull();
        assertThat(EmailExtractor.clean("someone@sentry.io")).isNull();
        assertThat(EmailExtractor.clean("a@b")).isNull();
    }

    @Test
    void registrableDomainHandlesCompoundSuffixes() {
        assertThat(EmailExtractor.registrableDomain("www.shop.acme.co.uk")).isEqualTo("acme.co.uk");
        assertThat(EmailExtractor.registrableDomain("careers.acme.com")).isEqualTo("acme.com");
        assertThat(EmailExtractor.registrableDomain("acme.fr")).isEqualTo("acme.fr");
    }

    @Test
    void decodesCloudflareProtection() {
        assertThat(EmailExtractor.decodeCloudflare(cloudflare("hr@acme.de", 0x5a))).isEqualTo("hr@acme.de");
        assertThat(EmailExtractor.decodeCloudflare("zz")).isNull();
    }

    private static String cloudflare(String email, int key) {
        StringBuilder hex = new StringBuilder(String.format("%02x", key));
        for (char c : email.toCharArray()) {
            hex.append(String.format("%02x", c ^ key));
        }
        return hex.toString();
    }
}
