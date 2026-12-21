package com.example.EasyApply.mail;

import jakarta.activation.DataHandler;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import jakarta.mail.util.ByteArrayDataSource;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.util.Date;
import java.util.Properties;

/** Builds the RFC 822 message handed to Gmail: text + HTML alternatives and an optional attachment. */
@Component
public class EmailComposer {

    private static final Session SESSION = Session.getInstance(new Properties());

    public record Attachment(String filename, String contentType, byte[] content) {
    }

    public record Email(
            String fromEmail,
            String fromName,
            String to,
            String subject,
            String body,
            Attachment attachment
    ) {
    }

    public byte[] compose(Email email) throws MessagingException {
        MimeMessage message = new MimeMessage(SESSION);
        message.setFrom(fromAddress(email.fromEmail(), email.fromName()));
        message.setRecipients(MimeMessage.RecipientType.TO, new InternetAddress[]{parseRecipient(email.to())});
        message.setSubject(singleLine(email.subject()), "UTF-8");
        message.setSentDate(new Date());

        String html;
        String text;
        if (LetterTemplate.looksLikeHtml(email.body())) {
            html = LetterTemplate.sanitizeHtml(email.body());
            text = LetterTemplate.htmlToPlain(html);
        } else {
            text = email.body() == null ? "" : email.body();
            html = LetterTemplate.plainToHtml(text);
        }

        MimeMultipart alternative = new MimeMultipart("alternative");
        MimeBodyPart textPart = new MimeBodyPart();
        textPart.setText(text, "UTF-8", "plain");
        MimeBodyPart htmlPart = new MimeBodyPart();
        htmlPart.setText(html, "UTF-8", "html");
        alternative.addBodyPart(textPart);
        alternative.addBodyPart(htmlPart);

        Attachment attachment = email.attachment();
        if (attachment == null || attachment.content() == null || attachment.content().length == 0) {
            message.setContent(alternative);
        } else {
            MimeMultipart mixed = new MimeMultipart("mixed");
            MimeBodyPart bodyPart = new MimeBodyPart();
            bodyPart.setContent(alternative);
            mixed.addBodyPart(bodyPart);

            MimeBodyPart filePart = new MimeBodyPart();
            filePart.setDataHandler(new DataHandler(new ByteArrayDataSource(attachment.content(), attachment.contentType())));
            filePart.setFileName(attachment.filename());
            filePart.setDisposition(MimeBodyPart.ATTACHMENT);
            mixed.addBodyPart(filePart);
            message.setContent(mixed);
        }
        message.saveChanges();

        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            message.writeTo(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new MessagingException("Could not serialize the email", e);
        }
    }

    /** Strict single-address check used for validation and before sending. */
    public static InternetAddress parseRecipient(String address) throws AddressException {
        if (address == null || address.isBlank() || address.contains(",") || address.contains(";")) {
            throw new AddressException("Invalid address", address);
        }
        InternetAddress parsed = new InternetAddress(address.trim(), true);
        parsed.validate();
        String value = parsed.getAddress();
        int at = value.lastIndexOf('@');
        if (at < 1 || value.indexOf('.', at) < 0 || value.endsWith(".")) {
            throw new AddressException("Address needs a domain with a dot", address);
        }
        return parsed;
    }

    public static boolean isValidRecipient(String address) {
        return bareAddress(address) != null;
    }

    /** "Jobs &lt;jobs@acme.com&gt;" → "jobs@acme.com"; null when the input is not exactly one valid address. */
    public static String bareAddress(String address) {
        try {
            return parseRecipient(address).getAddress();
        } catch (AddressException e) {
            return null;
        }
    }

    private static InternetAddress fromAddress(String email, String name) throws MessagingException {
        try {
            String display = name == null ? null : singleLine(name);
            return display == null || display.isBlank()
                    ? new InternetAddress(email, true)
                    : new InternetAddress(email, display, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            throw new MessagingException("Bad sender name", e);
        }
    }

    private static String singleLine(String value) {
        return value == null ? "" : value.replaceAll("[\\r\\n\\t]+", " ").trim();
    }
}
