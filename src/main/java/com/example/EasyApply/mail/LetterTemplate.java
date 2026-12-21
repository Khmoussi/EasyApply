package com.example.EasyApply.mail;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.safety.Safelist;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Placeholders in subjects and letters, plus plain-text / HTML conversion.
 *
 * <p>Supported placeholders (case-insensitive, spaces allowed inside the braces):
 * {@code {{company}}}, {@code {{jobTitle}}}, {@code {{name}}}. The older tokens {@code companyName},
 * {@code jobTitle} and {@code [Your Name]} keep working.
 */
public final class LetterTemplate {

    public static final String FALLBACK_COMPANY = "your company";
    public static final String FALLBACK_JOB_TITLE = "open position";

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([a-zA-Z_]+)\\s*}}");
    private static final Pattern LEGACY_COMPANY = Pattern.compile("\\bcompanyName\\b");
    private static final Pattern LEGACY_JOB = Pattern.compile("\\bjobTitle\\b");
    private static final Pattern HTML_TAG = Pattern.compile("(?is)<\\s*(p|br|div|span|b|strong|i|em|u|a|ul|ol|li|h[1-6]|table|font)\\b[^>]*>");
    private static final Set<String> GENERIC_MAIL_DOMAINS = Set.of(
            "gmail", "googlemail", "outlook", "hotmail", "live", "yahoo", "icloud", "me", "aol", "gmx", "proton",
            "protonmail", "mail", "yandex", "zoho", "orange", "free", "laposte", "wanadoo", "sfr");
    private static final Set<String> SECOND_LEVEL = Set.of("co", "com", "org", "net", "gov", "ac", "edu");
    private static final Safelist LETTER_HTML = Safelist.basic()
            .addTags("h1", "h2", "h3", "h4", "span", "div", "br", "hr", "table", "thead", "tbody", "tr", "td", "th")
            .addAttributes(":all", "style");

    private LetterTemplate() {
    }

    public record Values(String company, String jobTitle, String senderName) {
    }

    /** Values for one recipient, with readable fallbacks when the company or role is unknown. */
    public static Values valuesFor(String companyName, String jobTitle, String senderName, String recipientEmail) {
        String company = isBlank(companyName) ? companyFromEmail(recipientEmail) : companyName.trim();
        return new Values(
                company,
                isBlank(jobTitle) ? FALLBACK_JOB_TITLE : jobTitle.trim(),
                isBlank(senderName) ? "" : senderName.trim()
        );
    }

    public static String render(String template, Values values) {
        if (template == null) {
            return "";
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String replacement = switch (matcher.group(1).toLowerCase(Locale.ROOT)) {
                case "company", "companyname" -> values.company();
                case "jobtitle", "job", "role", "position" -> values.jobTitle();
                case "name", "sendername", "yourname" -> values.senderName();
                default -> matcher.group(0);
            };
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(out);
        String result = out.toString();
        result = LEGACY_COMPANY.matcher(result).replaceAll(Matcher.quoteReplacement(values.company()));
        result = LEGACY_JOB.matcher(result).replaceAll(Matcher.quoteReplacement(values.jobTitle()));
        if (!values.senderName().isEmpty()) {
            result = result.replace("[Your Name]", values.senderName());
        }
        return result;
    }

    /** Placeholders the template uses that we don't know (shown as a warning before sending). */
    public static List<String> unknownPlaceholders(String template) {
        Set<String> unknown = new LinkedHashSet<>();
        if (template == null) {
            return List.of();
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            String key = matcher.group(1).toLowerCase(Locale.ROOT);
            if (!Set.of("company", "companyname", "jobtitle", "job", "role", "position", "name", "sendername", "yourname")
                    .contains(key)) {
                unknown.add(matcher.group(0));
            }
        }
        return new ArrayList<>(unknown);
    }

    /** "jobs@acme-robotics.co.uk" → "Acme Robotics"; generic mailbox providers → "your company". */
    public static String companyFromEmail(String email) {
        if (email == null || !email.contains("@")) {
            return FALLBACK_COMPANY;
        }
        String domain = email.substring(email.indexOf('@') + 1).toLowerCase(Locale.ROOT).trim();
        String[] labels = domain.split("\\.");
        if (labels.length < 2) {
            return FALLBACK_COMPANY;
        }
        int nameIndex = labels.length - 2;
        if (labels.length >= 3 && SECOND_LEVEL.contains(labels[labels.length - 2]) && labels[labels.length - 1].length() == 2) {
            nameIndex = labels.length - 3;
        }
        String label = labels[nameIndex];
        if (label.isBlank() || GENERIC_MAIL_DOMAINS.contains(label)) {
            return FALLBACK_COMPANY;
        }
        StringBuilder name = new StringBuilder();
        for (String word : label.split("[-_]+")) {
            if (word.isEmpty()) {
                continue;
            }
            if (!name.isEmpty()) {
                name.append(' ');
            }
            name.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return name.isEmpty() ? FALLBACK_COMPANY : name.toString();
    }

    public static boolean looksLikeHtml(String text) {
        return text != null && HTML_TAG.matcher(text).find();
    }

    /** Plain text → minimal HTML that keeps paragraphs and line breaks (escaped, links made clickable). */
    public static String plainToHtml(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder html = new StringBuilder("<div style=\"font-family:Arial,Helvetica,sans-serif;font-size:14px;line-height:1.5;color:#1f2937\">");
        for (String paragraph : normalized.split("\n{2,}")) {
            html.append("<p style=\"margin:0 0 12px\">");
            String[] lines = paragraph.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    html.append("<br>");
                }
                html.append(linkify(escape(lines[i])));
            }
            html.append("</p>");
        }
        return html.append("</div>").toString();
    }

    /** Cleans user-provided HTML (no scripts, no event handlers, safe links only). */
    public static String sanitizeHtml(String html) {
        return Jsoup.clean(html == null ? "" : html, LETTER_HTML);
    }

    /**
     * HTML → readable plain text (the text/plain alternative of the email): paragraphs separated by a blank line,
     * {@code <br>} as a line break, list items as "- ", link targets in brackets.
     */
    public static String htmlToPlain(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Element body = Jsoup.parse(html).body();
        StringBuilder out = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            @Override
            public void head(Node node, int depth) {
                if (node instanceof TextNode text) {
                    String value = text.getWholeText().replace(' ', ' ').replaceAll("\\s+", " ");
                    if (out.isEmpty() || out.charAt(out.length() - 1) == '\n') {
                        value = value.stripLeading();
                    }
                    out.append(value);
                } else if (node instanceof Element element) {
                    String tag = element.normalName();
                    if (tag.equals("br")) {
                        out.append('\n');
                    } else if (PARAGRAPH_TAGS.contains(tag)) {
                        endLines(out, 2);
                    } else if (LINE_TAGS.contains(tag)) {
                        endLines(out, 1);
                        if (tag.equals("li")) {
                            out.append("- ");
                        }
                    }
                }
            }

            @Override
            public void tail(Node node, int depth) {
                if (!(node instanceof Element element)) {
                    return;
                }
                String tag = element.normalName();
                if (tag.equals("a")) {
                    String href = element.attr("href").trim();
                    if (!href.isEmpty() && !href.regionMatches(true, 0, "mailto:", 0, 7)
                            && !element.text().trim().equals(href)) {
                        out.append(" (").append(href).append(')');
                    }
                } else if (PARAGRAPH_TAGS.contains(tag)) {
                    endLines(out, 2);
                } else if (LINE_TAGS.contains(tag)) {
                    endLines(out, 1);
                }
            }
        }, body);
        return out.toString().replaceAll("[ \\t]+\\n", "\n").replaceAll("\\n{3,}", "\n\n").strip();
    }

    private static final Set<String> PARAGRAPH_TAGS = Set.of(
            "p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "table", "pre");
    private static final Set<String> LINE_TAGS = Set.of("div", "li", "tr", "hr", "section", "article", "header", "footer");

    /** Makes the text end with at least {@code count} line breaks (never at the very start). */
    private static void endLines(StringBuilder out, int count) {
        if (out.isEmpty()) {
            return;
        }
        int existing = 0;
        for (int i = out.length() - 1; i >= 0 && out.charAt(i) == '\n'; i--) {
            existing++;
        }
        for (int i = existing; i < count; i++) {
            out.append('\n');
        }
    }

    public static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (char c : value.toCharArray()) {
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static final Pattern URL = Pattern.compile("(https?://[^\\s<>\"']+[^\\s<>\"'.,;:!?)\\]])");

    private static String linkify(String escapedLine) {
        Matcher matcher = URL.matcher(escapedLine);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String url = matcher.group(1);
            matcher.appendReplacement(out, Matcher.quoteReplacement("<a href=\"" + url + "\">" + url + "</a>"));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** Values exposed to the frontend placeholder chips. */
    public static Map<String, String> placeholderHelp() {
        return Map.of(
                "{{company}}", "Company name",
                "{{jobTitle}}", "Job title (job offers)",
                "{{name}}", "Your name"
        );
    }
}
