package com.example.EasyApply.campaign;

import com.example.EasyApply.mail.GmailSendException;
import com.example.EasyApply.mail.GmailSendException.Kind;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class CampaignSenderTest {

    @Test
    void pausesUntilGooglesRetryTimeWithinSaneBounds() {
        Instant tooSoon = CampaignSender.resumeAfter(
                new GmailSendException(Kind.RATE_LIMITED, 429, "x", Instant.now().minusSeconds(30)), Duration.ofMinutes(15));
        assertThat(tooSoon).isAfter(Instant.now().plusSeconds(50));

        Instant tooLate = CampaignSender.resumeAfter(
                new GmailSendException(Kind.DAILY_LIMIT, 429, "x", Instant.now().plus(Duration.ofDays(10))), Duration.ofHours(6));
        assertThat(tooLate).isBefore(Instant.now().plus(Duration.ofHours(24)).plusSeconds(5));

        Instant exact = Instant.now().plus(Duration.ofHours(2));
        assertThat(CampaignSender.resumeAfter(new GmailSendException(Kind.DAILY_LIMIT, 429, "x", exact), Duration.ofHours(6)))
                .isEqualTo(exact);

        Instant fallback = CampaignSender.resumeAfter(new GmailSendException(Kind.RATE_LIMITED, 429, "x"), Duration.ofMinutes(15));
        assertThat(fallback).isBetween(Instant.now().plus(Duration.ofMinutes(14)), Instant.now().plus(Duration.ofMinutes(16)));
    }
}
