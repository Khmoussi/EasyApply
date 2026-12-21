package com.example.EasyApply.common;

import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Locale;

/** Validation of uploaded CVs / attachments: PDF, DOC or DOCX up to 5 MB, checked by content, not just by name. */
public final class DocumentFiles {

    public static final long MAX_BYTES = 5L * 1024 * 1024;

    public record Validated(String filename, String contentType, byte[] content) {
    }

    private DocumentFiles() {
    }

    public static Validated validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest(ErrorCodes.INVALID_FILE, "The file is empty.");
        }
        if (file.getSize() > MAX_BYTES) {
            throw new ApiException(org.springframework.http.HttpStatus.PAYLOAD_TOO_LARGE, ErrorCodes.FILE_TOO_LARGE,
                    "That file is too large. The maximum size is 5 MB.");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException e) {
            throw ApiException.badRequest(ErrorCodes.INVALID_FILE, "The file could not be read.");
        }
        String filename = cleanFilename(file.getOriginalFilename());
        String extension = extension(filename);
        String contentType = switch (extension) {
            case "pdf" -> isPdf(content) ? "application/pdf" : null;
            case "docx" -> isZip(content) ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document" : null;
            case "doc" -> isOle(content) ? "application/msword" : null;
            default -> null;
        };
        if (contentType == null && extension.isEmpty() && isPdf(content)) {
            contentType = "application/pdf";
            filename = filename + ".pdf";
        }
        if (contentType == null) {
            throw ApiException.badRequest(ErrorCodes.INVALID_FILE, "Please upload a PDF or Word document (.pdf, .docx, .doc).");
        }
        return new Validated(filename, contentType, content);
    }

    static String cleanFilename(String original) {
        String name = original == null ? "" : original;
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        name = name.replaceAll("[\\p{Cntrl}\"<>:|?*]", "").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            name = "document";
        }
        if (name.length() > 120) {
            String ext = extension(name);
            name = name.substring(0, 120 - (ext.isEmpty() ? 0 : ext.length() + 1)) + (ext.isEmpty() ? "" : "." + ext);
        }
        return name;
    }

    private static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean isPdf(byte[] c) {
        // "%PDF-" within the first 1 KB (some generators prepend a few bytes)
        int limit = Math.min(c.length - 5, 1024);
        for (int i = 0; i <= limit; i++) {
            if (c[i] == '%' && c[i + 1] == 'P' && c[i + 2] == 'D' && c[i + 3] == 'F' && c[i + 4] == '-') {
                return true;
            }
        }
        return false;
    }

    private static boolean isZip(byte[] c) {
        return c.length > 4 && c[0] == 'P' && c[1] == 'K' && c[2] == 3 && c[3] == 4;
    }

    private static boolean isOle(byte[] c) {
        return c.length > 8 && (c[0] & 0xff) == 0xD0 && (c[1] & 0xff) == 0xCF && (c[2] & 0xff) == 0x11 && (c[3] & 0xff) == 0xE0;
    }
}
