package com.dumpythread.analyzer.analysis;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.dumpythread.analyzer.model.DumpAnalysis;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class AnalysisReportStore {
    private static final Duration RETENTION = Duration.ofMinutes(10);
    private static final int MAX_REPORTS = 8;

    private final Map<UUID, AnalysisReport> reports = new LinkedHashMap<>();

    public AnalysisReport save(List<DumpAnalysis> dumps, int duplicatesSkipped) {
        Instant now = Instant.now();
        AnalysisReport report = AnalysisReport.create(UUID.randomUUID(), now.plus(RETENTION), dumps, duplicatesSkipped);
        put(report, now);
        return report;
    }

    public synchronized AnalysisReport get(UUID id) {
        removeExpired();
        AnalysisReport report = reports.get(id);
        if (report == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Analysis not found or expired.");
        }
        return report;
    }

    @Scheduled(fixedDelay = 30_000)
    public synchronized void removeExpired() {
        purge(Instant.now());
    }

    private synchronized void put(AnalysisReport report, Instant now) {
        purge(now);
        if (reports.size() >= MAX_REPORTS) {
            reports.remove(reports.keySet().iterator().next());
        }
        reports.put(report.analysisId(), report);
    }

    private void purge(Instant now) {
        reports.values().removeIf(report -> !report.expiresAt().isAfter(now));
    }
}
