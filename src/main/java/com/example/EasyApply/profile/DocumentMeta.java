package com.example.EasyApply.profile;

import java.time.Instant;

/** File details of a saved document, without its bytes. */
public record DocumentMeta(String filename, String contentType, int sizeBytes, Instant uploadedAt) {
}
