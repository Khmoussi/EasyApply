package com.example.EasyApply.mail;

import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class EmailComposerTest {

    private final EmailComposer composer = new EmailComposer();

    @Test
    void buildsTextAndHtmlAlternativesPlusTheAttachment() throws Exception {
        byte[] pdf = "%PDF-1.4 fake cv".getBytes(StandardCharsets.US_ASCII);
        byte[] raw = composer.compose(new EmailComposer.Email(
                "alice@gmail.com", "Alice Martin", "jobs@acme.io",
                "Application – Backend\r\nBcc: victim@evil.example",
                "Hello Acme,\n\nI am applying.\nBest",
                new EmailComposer.Attachment("CV Alice.pdf", "application/pdf", pdf)));

        MimeMessage parsed = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(raw));
        assertThat(parsed.getSubject()).isEqualTo("Application – Backend Bcc: victim@evil.example");
        assertThat(parsed.getHeader("Bcc")).isNull();
        assertThat(parsed.getAllRecipients()).extracting(Object::toString).containsExactly("jobs@acme.io");
        assertThat(((InternetAddress) parsed.getFrom()[0]).getPersonal()).isEqualTo("Alice Martin");

        MimeMultipart mixed = (MimeMultipart) parsed.getContent();
        assertThat(mixed.getContentType()).startsWith("multipart/mixed");
        MimeMultipart alternative = (MimeMultipart) mixed.getBodyPart(0).getContent();
        assertThat(alternative.getContentType()).startsWith("multipart/alternative");
        assertThat(alternative.getBodyPart(0).getContentType()).startsWith("text/plain");
        assertThat(alternative.getBodyPart(0).getContent().toString()).contains("I am applying.");
        assertThat(alternative.getBodyPart(1).getContentType()).startsWith("text/html");
        assertThat(alternative.getBodyPart(1).getContent().toString()).contains("I am applying.<br>Best");

        MimeBodyPart file = (MimeBodyPart) mixed.getBodyPart(1);
        assertThat(file.getFileName()).isEqualTo("CV Alice.pdf");
        assertThat(file.getDisposition()).isEqualTo("attachment");
        assertThat(file.getContentType()).startsWith("application/pdf");
        assertThat(file.getInputStream().readAllBytes()).isEqualTo(pdf);
    }

    @Test
    void htmlLettersGetAPlainTextAlternative() throws Exception {
        byte[] raw = composer.compose(new EmailComposer.Email(
                "alice@gmail.com", null, "jobs@acme.io", "Hi", "<p>Hello <b>Acme</b></p><p>Bye</p>", null));

        MimeMessage parsed = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(raw));
        MimeMultipart alternative = (MimeMultipart) parsed.getContent();
        assertThat(alternative.getBodyPart(0).getContent().toString().replace("\r\n", "\n")).isEqualTo("Hello Acme\n\nBye");
        assertThat(alternative.getBodyPart(1).getContent().toString()).contains("<b>Acme</b>");
    }

    @Test
    void recipientsMustBeExactlyOneValidAddress() {
        assertThat(EmailComposer.bareAddress("jobs@acme.io")).isEqualTo("jobs@acme.io");
        assertThat(EmailComposer.bareAddress(" Jobs Team <jobs@acme.io> ")).isEqualTo("jobs@acme.io");
        assertThat(EmailComposer.isValidRecipient("a@b")).isFalse();
        assertThat(EmailComposer.isValidRecipient("a@b.com, c@d.com")).isFalse();
        assertThat(EmailComposer.isValidRecipient("a@b.com;c@d.com")).isFalse();
        assertThat(EmailComposer.isValidRecipient("not an email")).isFalse();
        assertThat(EmailComposer.isValidRecipient("a@b.com\r\nBcc: x@y.com")).isFalse();
        assertThat(EmailComposer.isValidRecipient(null)).isFalse();
    }
}
