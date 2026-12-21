package com.example.EasyApply.mail;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LetterTemplateTest {

    private static final LetterTemplate.Values ACME = new LetterTemplate.Values("Acme", "Backend Engineer", "Alice Martin");

    @Test
    void rendersPlaceholdersAliasesAndLegacyTokens() {
        String out = LetterTemplate.render(
                "Hello {{ Company }}: {{jobTitle}} / {{role}}; companyName jobTitle; [Your Name] {{name}} {{unknown}}", ACME);

        assertThat(out).isEqualTo(
                "Hello Acme: Backend Engineer / Backend Engineer; Acme Backend Engineer; Alice Martin Alice Martin {{unknown}}");
    }

    @Test
    void replacementTextIsTakenLiterally() {
        LetterTemplate.Values values = new LetterTemplate.Values("A$1 \\ Co", "Dev", "");
        assertThat(LetterTemplate.render("{{company}}", values)).isEqualTo("A$1 \\ Co");
        assertThat(LetterTemplate.render("Regards, [Your Name]", values)).isEqualTo("Regards, [Your Name]");
    }

    @Test
    void fallsBackToTheEmailDomainAndAGenericTitle() {
        LetterTemplate.Values values = LetterTemplate.valuesFor(null, " ", null, "jobs@acme-robotics.co.uk");
        assertThat(values.company()).isEqualTo("Acme Robotics");
        assertThat(values.jobTitle()).isEqualTo(LetterTemplate.FALLBACK_JOB_TITLE);
        assertThat(LetterTemplate.valuesFor("", null, null, "someone@gmail.com").company())
                .isEqualTo(LetterTemplate.FALLBACK_COMPANY);
    }

    @Test
    void reportsUnknownPlaceholders() {
        assertThat(LetterTemplate.unknownPlaceholders("Hi {{company}}, {{firstName}} {{ jobtitle }} {{firstName}}"))
                .containsExactly("{{firstName}}");
    }

    @Test
    void plainTextBecomesEscapedHtmlWithParagraphsAndLinks() {
        String html = LetterTemplate.plainToHtml("Hello <b>team</b> & co\nLine 2\n\nSee https://acme.io/jobs.");

        assertThat(html)
                .contains("Hello &lt;b&gt;team&lt;/b&gt; &amp; co<br>Line 2</p><p")
                .contains("<a href=\"https://acme.io/jobs\">https://acme.io/jobs</a>.");
    }

    @Test
    void userHtmlIsSanitized() {
        String clean = LetterTemplate.sanitizeHtml(
                "<p onclick=\"steal()\">Hi<script>alert(1)</script> <a href=\"javascript:alert(1)\">x</a> <b>bold</b>"
                        + "<img src=\"https://tracker.example/pixel.gif\"></p>");

        assertThat(clean)
                .doesNotContain("script")
                .doesNotContain("onclick")
                .doesNotContain("javascript")
                .doesNotContain("<img")
                .contains("<b>bold</b>");
    }

    @Test
    void htmlBecomesReadablePlainText() {
        String text = LetterTemplate.htmlToPlain("""
                <p>Hello&nbsp;team,<br>second line</p>
                <p>See <a href="https://acme.io">our site</a> or <a href="mailto:jobs@acme.io">write</a>.</p>
                <ul><li>Java</li><li>Spring</li></ul>
                <div>Best regards</div>""");

        assertThat(text).isEqualTo(
                "Hello team,\nsecond line\n\nSee our site (https://acme.io) or write.\n\n- Java\n- Spring\n\nBest regards");
    }
}
