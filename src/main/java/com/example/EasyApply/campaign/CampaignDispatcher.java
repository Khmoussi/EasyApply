package com.example.EasyApply.campaign;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Picks up queued campaigns and runs each one on its own virtual thread (at most one per user, and
 * {@code easyapply.mail.max-concurrent-campaigns} per server). Campaigns whose sender died (crash, deploy)
 * are re-queued once their heartbeat is stale; paused campaigns with a {@code resumeAt} come back on their own.
 */
@Component
public class CampaignDispatcher {

    private static final Logger log = LoggerFactory.getLogger(CampaignDispatcher.class);
    private static final Duration STALE_AFTER = Duration.ofMinutes(2);

    private final CampaignRepository campaigns;
    private final CampaignSender sender;
    private final int maxConcurrent;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<Long> running = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean stopping = new AtomicBoolean(false);

    public CampaignDispatcher(
            CampaignRepository campaigns,
            CampaignSender sender,
            @Value("${easyapply.mail.max-concurrent-campaigns:4}") int maxConcurrent
    ) {
        this.campaigns = campaigns;
        this.sender = sender;
        this.maxConcurrent = Math.max(1, maxConcurrent);
    }

    @Scheduled(initialDelayString = "${easyapply.mail.dispatch-initial-delay-ms:10000}",
            fixedDelayString = "${easyapply.mail.dispatch-interval-ms:5000}")
    public void tick() {
        dispatch();
    }

    /** Starts queued work right away (called after a campaign is created or resumed). */
    public void wakeUp() {
        if (!stopping.get()) {
            executor.execute(this::dispatch);
        }
    }

    synchronized void dispatch() {
        if (stopping.get()) {
            return;
        }
        try {
            Instant now = Instant.now();
            int resumed = campaigns.autoResume(now);
            int recovered = campaigns.requeueStale(now.minus(STALE_AFTER), now);
            if (resumed > 0 || recovered > 0) {
                log.info("Campaigns resumed={} recovered={}", resumed, recovered);
            }
            int free = maxConcurrent - running.size();
            if (free <= 0) {
                return;
            }
            for (Long id : campaigns.findClaimable(free * 3)) {
                if (running.size() >= maxConcurrent) {
                    break;
                }
                if (running.contains(id) || campaigns.claim(id, Instant.now()) == 0) {
                    continue;
                }
                running.add(id);
                executor.execute(() -> runCampaign(id));
            }
        } catch (RuntimeException e) {
            log.warn("Campaign dispatch failed: {}", e.getMessage());
        }
    }

    private void runCampaign(long id) {
        try {
            log.info("Campaign {} sending", id);
            sender.run(id, () -> stopping.get() || Thread.currentThread().isInterrupted());
        } catch (RuntimeException e) {
            log.error("Campaign {} sender crashed; it will be retried", id, e);
        } finally {
            running.remove(id);
        }
    }

    public boolean isRunning(long campaignId) {
        return running.contains(campaignId);
    }

    @PreDestroy
    void shutdown() {
        stopping.set(true);
        List<Long> inFlight = new ArrayList<>(running);
        executor.shutdown();
        try {
            // Senders stop after the email they are sending; give that send time to finish.
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        if (inFlight.isEmpty()) {
            return;
        }
        try {
            // Back to the queue right away (only rows still SENDING are touched) so the next instance resumes them.
            int requeued = campaigns.requeue(inFlight, Instant.now());
            log.info("Re-queued {} campaign(s) on shutdown", requeued);
        } catch (RuntimeException e) {
            log.warn("Could not re-queue campaigns on shutdown (they will resume after {}): {}", STALE_AFTER, e.getMessage());
        }
    }
}
