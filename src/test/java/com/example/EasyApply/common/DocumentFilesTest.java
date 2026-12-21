package com.example.EasyApply.common;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentFilesTest {

    private static final byte[] PDF = "%PDF-1.7\n%âãÏÓ\n1 0 obj".getBytes(StandardCharsets.ISO_8859_1);

    @Test
    void acceptsDocumentsByTheirContent() {
        DocumentFiles.Validated pdf = DocumentFiles.validate(file("My CV.PDF", PDF));
        assertThat(pdf.contentType()).isEqualTo("application/pdf");
        assertThat(pdf.filename()).isEqualTo("My CV.PDF");

        DocumentFiles.Validated docx = DocumentFiles.validate(file("../../etc/cv.docx", new byte[]{'P', 'K', 3, 4, 0, 0}));
        assertThat(docx.filename()).isEqualTo("cv.docx");
        assertThat(docx.contentType()).isEqualTo("application/vnd.openxmlformats-officedocument.wordprocessingml.document");

        assertThat(DocumentFiles.validate(file("resume", PDF)).filename()).isEqualTo("resume.pdf");
    }

    @Test
    void rejectsDisguisedAndUnsupportedFiles() {
        assertInvalid(file("cv.pdf", "<html>not a pdf</html>".getBytes(StandardCharsets.UTF_8)));
        assertInvalid(file("cv.exe", PDF));
        assertInvalid(file("cv.docx", PDF));
        assertInvalid(file("cv.pdf", new byte[0]));
    }

    @Test
    void rejectsFilesOverFiveMegabytes() {
        byte[] big = new byte[(int) DocumentFiles.MAX_BYTES + 1];
        System.arraycopy(PDF, 0, big, 0, PDF.length);

        assertThatThrownBy(() -> DocumentFiles.validate(file("cv.pdf", big)))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getStatus()).isEqualTo(HttpStatus.PAYLOAD_TOO_LARGE);
                    assertThat(e.getCode()).isEqualTo(ErrorCodes.FILE_TOO_LARGE);
                });
    }

    @Test
    void cleansFilenames() {
        assertThat(DocumentFiles.cleanFilename("C:\\Users\\me\\CV \"final\".pdf")).isEqualTo("CV final.pdf");
        assertThat(DocumentFiles.cleanFilename("..")).isEqualTo("document");
        assertThat(DocumentFiles.cleanFilename("a".repeat(300) + ".pdf")).hasSize(120).endsWith(".pdf");
    }

    private static MockMultipartFile file(String name, byte[] content) {
        return new MockMultipartFile("file", name, "application/octet-stream", content);
    }

    private static void assertInvalid(MockMultipartFile file) {
        assertThatThrownBy(() -> DocumentFiles.validate(file))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo(ErrorCodes.INVALID_FILE));
    }
}
