package com.example.EasyApply.scraping;

import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds email addresses in a web page and ranks them for job applications. */
public final class EmailExtractor {

    private static final Pattern EMAIL = Pattern.compile(
            "(?i)(?<![a-z0-9._%+-])([a-z0-9](?:[a-z0-9._%+-]{0,62}[a-z0-9_%+-])?@"
                    + "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,24})(?![a-z0-9-]|\\.[a-z0-9])");
    private static final Pattern OBFUSCATED_AT = Pattern.compile("(?i)\\s*[\\[({]\\s*(?:at|@)\\s*[\\])}]\\s*");
    private static final Pattern OBFUSCATED_DOT = Pattern.compile("(?i)\\s*[\\[({]\\s*(?:dot|\\.)\\s*[\\])}]\\s*");

    private static final Set<String> FILE_SUFFIXES = Set.of(
            ".png", ".jpg", ".jpeg", ".gif", ".svg", ".webp", ".bmp", ".ico", ".css", ".js", ".avif", ".tif", ".mp4");
    private static final Set<String> PLACEHOLDER_DOMAINS = Set.of(
            "example.com", "example.org", "example.net", "domain.com", "email.com", "yourdomain.com", "yourcompany.com",
            "company.com", "mysite.com", "site.com", "test.com", "sentry.io", "wixpress.com", "sentry-next.wixpress.com",
            "domaine.com", "votredomaine.com", "exemple.com", "exemple.fr", "mail.com", "website.com", "address.com");
    private static final Set<String> REJECTED_LOCAL_PARTS = Set.of(
            "noreply", "no-reply", "no_reply", "donotreply", "do-not-reply", "mailer-daemon", "postmaster", "abuse",
            "bounce", "bounces", "unsubscribe", "nepasrepondre", "ne-pas-repondre", "user", "username", "name",
            "email", "your-email", "youremail", "votre-email", "prenom.nom", "firstname.lastname", "john.doe", "jane.doe");
    private static final List<String> HIRING_WORDS = List.of(
            "job", "jobs", "career", "careers", "carriere", "carrieres", "recrutement", "recruitment", "recruiting",
            "recruit", "hr", "rh", "talent", "talents", "hiring", "emploi", "candidature", "candidatures", "apply",
            "join", "joinus", "work", "stage", "stages", "internship", "people", "humanresources", "ressourceshumaines");
    private static final List<String> GENERAL_WORDS = List.of(
            "contact", "info", "information", "hello", "hi", "bonjour", "office", "team", "admin", "mail", "general",
            "secretariat", "accueil", "direction", "ceo", "management", "enquiries", "inquiries");
    private static final List<String> UNLIKELY_WORDS = List.of(
            "privacy", "dpo", "gdpr", "rgpd", "legal", "juridique", "compliance", "billing", "invoice", "invoices",
            "factur", "comptabilite", "accounting", "press", "presse", "media", "support", "help", "sales", "vente",
            "commercial", "marketing", "newsletter", "webmaster", "security", "devis", "orders", "commande");

    private EmailExtractor() {
    }

    public record Candidate(String email, int score) {
    }

    /** Emails on the page with the way they were found (mailto links count more than plain text). */
    public static Map<String, Integer> extract(Document doc) {
        Map<String, Integer> found = new LinkedHashMap<>();
        for (Element link : doc.select("a[href]")) {
            String href = link.attr("href").trim();
            if (href.regionMatches(true, 0, "mailto:", 0, 7)) {
                String value = decode(href.substring(7));
                int query = value.indexOf('?');
                if (query >= 0) {
                    value = value.substring(0, query);
                }
                for (String part : value.split("[,;]")) {
                    addAll(found, part, 15);
                }
            } else if (href.contains("/cdn-cgi/l/email-protection#")) {
                add(found, decodeCloudflare(href.substring(href.indexOf('#') + 1)), 10);
            }
        }
        for (Element protectedEmail : doc.select("[data-cfemail]")) {
            add(found, decodeCloudflare(protectedEmail.attr("data-cfemail")), 10);
        }
        for (Element script : doc.select("script[type=application/ld+json]")) {
            addAll(found, script.data(), 8);
        }
        String text = doc.text();
        addAll(found, text, 0);
        String deobfuscated = OBFUSCATED_DOT.matcher(OBFUSCATED_AT.matcher(text).replaceAll("@")).replaceAll(".");
        if (!deobfuscated.equals(text)) {
            addAll(found, deobfuscated, 0);
        }
        return found;
    }

    /** Best first. Addresses on the company's own domain and hiring mailboxes rank highest. */
    public static List<Candidate> rank(Map<String, Integer> found, String siteHost) {
        String siteDomain = registrableDomain(siteHost);
        List<Candidate> ranked = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : found.entrySet()) {
            String email = entry.getKey();
            String local = email.substring(0, email.indexOf('@'));
            String domain = email.substring(email.indexOf('@') + 1);
            int score = entry.getValue();
            String emailDomain = registrableDomain(domain);
            if (siteDomain != null && siteDomain.equals(emailDomain)) {
                score += 100;
            } else if (siteDomain != null && sameBrand(siteDomain, emailDomain)) {
                score += 60;
            }
            String normalizedLocal = local.replaceAll("[._+-]", "");
            if (containsAny(local, normalizedLocal, HIRING_WORDS)) {
                score += 50;
            } else if (containsAny(local, normalizedLocal, GENERAL_WORDS)) {
                score += 20;
            } else if (containsAny(local, normalizedLocal, UNLIKELY_WORDS)) {
                score -= 40;
            }
            ranked.add(new Candidate(email, score));
        }
        ranked.sort(Comparator.comparingInt(Candidate::score).reversed().thenComparing(Candidate::email));
        return ranked;
    }

    /** Links on the page that likely lead to contact details, best first. */
    public static List<String> contactLinks(Document doc, String pageUrl) {
        String host = hostOf(pageUrl);
        String siteDomain = registrableDomain(host);
        Map<String, Integer> scored = new HashMap<>();
        for (Element link : doc.select("a[href]")) {
            String abs = link.absUrl("href");
            if (abs.isEmpty() || !(abs.startsWith("http://") || abs.startsWith("https://"))) {
                continue;
            }
            int hash = abs.indexOf('#');
            if (hash >= 0) {
                abs = abs.substring(0, hash);
            }
            String linkHost = hostOf(abs);
            if (linkHost == null || siteDomain == null || !siteDomain.equals(registrableDomain(linkHost))) {
                continue;
            }
            String lowerUrl = abs.toLowerCase(Locale.ROOT);
            if (lowerUrl.matches(".*\\.(pdf|jpe?g|png|gif|svg|webp|zip|docx?|xlsx?|pptx?|mp4|mp3)(\\?.*)?$")) {
                continue;
            }
            // Only the path counts: on "contact-solutions.com" or "teamviewer.com" every link would match the host.
            String haystack = stripAccents(link.text() + " " + pathOf(abs)).toLowerCase(Locale.ROOT);
            int score = linkScore(haystack);
            if (score > 0) {
                scored.merge(abs, score, Math::max);
            }
        }
        return scored.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()
                        .thenComparing(e -> e.getKey().length()))
                .map(Map.Entry::getKey)
                .limit(8)
                .toList();
    }

    static int linkScore(String haystack) {
        if (haystack.matches("(?s).*(contact|kontakt|contacto|contatti|contato|nous-contacter|contactez|get-in-touch|reach-us).*")) {
            return 100;
        }
        if (haystack.matches("(?s).*(impressum|mentions-legales|mentions_legales|legal-notice|imprint|aviso-legal|note-legali).*")) {
            return 80;
        }
        if (haystack.matches("(?s).*(career|carriere|jobs|emploi|recrutement|recruit|join-us|joinus|rejoignez|karriere|work-with-us|hiring).*")) {
            return 70;
        }
        if (haystack.matches("(?s).*(about|a-propos|qui-sommes-nous|team|equipe|notre-equipe|company|entreprise|societe).*")) {
            return 40;
        }
        return 0;
    }

    private static String pathOf(String url) {
        try {
            URI uri = URI.create(url);
            String path = uri.getPath() == null ? "" : uri.getPath();
            return uri.getQuery() == null ? path : path + "?" + uri.getQuery();
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /** "Carrières" → "Carrieres", so French and other accented menus match the keywords. */
    private static String stripAccents(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }

    public static String hostOf(String url) {
        try {
            String host = URI.create(url).getHost();
            return host == null ? null : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** "www.shop.acme.co.uk" → "acme.co.uk" (good enough for comparing a site with an email domain). */
    static String registrableDomain(String host) {
        if (host == null || host.isBlank()) {
            return null;
        }
        String[] labels = host.toLowerCase(Locale.ROOT).replaceAll("\\.$", "").split("\\.");
        if (labels.length <= 2) {
            return String.join(".", labels);
        }
        String last = labels[labels.length - 1];
        String secondLast = labels[labels.length - 2];
        boolean compoundSuffix = last.length() == 2
                && Set.of("co", "com", "org", "net", "gov", "ac", "edu", "or", "ne", "gouv").contains(secondLast);
        int keep = compoundSuffix ? 3 : 2;
        return String.join(".", java.util.Arrays.copyOfRange(labels, labels.length - keep, labels.length));
    }

    /** acme.com vs acme.fr / acme-group.com: same brand on another TLD. */
    private static boolean sameBrand(String siteDomain, String emailDomain) {
        if (emailDomain == null) {
            return false;
        }
        String siteName = siteDomain.split("\\.")[0];
        String emailName = emailDomain.split("\\.")[0];
        return siteName.length() >= 4 && (emailName.equals(siteName) || emailName.startsWith(siteName + "-")
                || siteName.startsWith(emailName + "-"));
    }

    private static boolean containsAny(String local, String normalizedLocal, List<String> words) {
        for (String word : words) {
            if (local.equals(word) || normalizedLocal.equals(word) || local.startsWith(word + ".") || local.startsWith(word + "-")
                    || local.startsWith(word + "_") || local.endsWith("." + word) || local.endsWith("-" + word)
                    || (word.length() >= 5 && normalizedLocal.contains(word))) {
                return true;
            }
        }
        return false;
    }

    private static void addAll(Map<String, Integer> found, String text, int bonus) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Matcher matcher = EMAIL.matcher(text);
        while (matcher.find()) {
            add(found, matcher.group(1), bonus);
        }
    }

    private static void add(Map<String, Integer> found, String raw, int bonus) {
        String email = clean(raw);
        if (email != null) {
            found.merge(email, bonus, Math::max);
        }
    }

    /** Normalized address, or null for junk (images, placeholders, no-reply boxes, tracking ids). */
    static String clean(String raw) {
        if (raw == null) {
            return null;
        }
        String email = raw.trim().toLowerCase(Locale.ROOT);
        while (!email.isEmpty() && ".,;:)]}>'\"".indexOf(email.charAt(email.length() - 1)) >= 0) {
            email = email.substring(0, email.length() - 1);
        }
        if (email.length() > 254 || email.length() < 6) {
            return null;
        }
        int at = email.indexOf('@');
        if (at < 1 || at != email.lastIndexOf('@')) {
            return null;
        }
        Matcher matcher = EMAIL.matcher(email);
        if (!matcher.matches()) {
            return null;
        }
        String local = email.substring(0, at);
        String domain = email.substring(at + 1);
        for (String suffix : FILE_SUFFIXES) {
            if (email.endsWith(suffix)) {
                return null;
            }
        }
        if (PLACEHOLDER_DOMAINS.contains(domain) || domain.endsWith(".sentry.io") || domain.endsWith(".wixpress.com")
                || domain.endsWith(".local") || domain.endsWith(".invalid") || domain.endsWith(".test")) {
            return null;
        }
        if (REJECTED_LOCAL_PARTS.contains(local) || local.length() > 64) {
            return null;
        }
        if (local.matches("[0-9a-f]{16,}")) {
            return null; // tracking / error-reporting ids
        }
        return email;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }

    /** Cloudflare "email protection": first byte is the XOR key for the rest. */
    static String decodeCloudflare(String hex) {
        try {
            if (hex == null || hex.length() < 4 || hex.length() % 2 != 0) {
                return null;
            }
            int key = Integer.parseInt(hex.substring(0, 2), 16);
            StringBuilder out = new StringBuilder();
            for (int i = 2; i < hex.length(); i += 2) {
                out.append((char) (Integer.parseInt(hex.substring(i, i + 2), 16) ^ key));
            }
            return out.toString();
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
