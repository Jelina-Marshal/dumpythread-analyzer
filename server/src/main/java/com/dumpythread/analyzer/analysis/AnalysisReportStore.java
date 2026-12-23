package com.dumpythread.analyzer.analysis;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.dumpythread.analyzer.model.DumpAnalysis;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
public class AnalysisReportStore {
    private static final int MAX_REPORTS = 8;
    private static final Duration EXTENSION = Duration.ofMinutes(30);

    private final Duration retention;
    private final Map<UUID, AnalysisReport> reports = new LinkedHashMap<>();

    public AnalysisReportStore(@Value("${dumpythread.reports.retention}") Duration retention) {
        if (retention.isZero() || retention.isNegative()) {
            throw new IllegalArgumentException("dumpythread.reports.retention must be positive.");
        }
        this.retention = retention;
    }

    public AnalysisReport save(List<DumpAnalysis> dumps, int duplicatesSkipped, List<String> dumpFingerprints) {
        Instant now = Instant.now();
        AnalysisReport report = AnalysisReport.create(UUID.randomUUID(), now.plus(retention), dumps, duplicatesSkipped,
                dumpFingerprints);
        put(report, now);
        return report;
    }

    public synchronized AnalysisReport replaceCaptures(AnalysisReport original, AnalysisReport updated) {
        AnalysisReport current = get(original.analysisId());
        if (current.dumps() != original.dumps() || current.duplicatesSkipped() != original.duplicatesSkipped()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Dumps were added by another request. Try again.");
        }
        AnalysisReport report = withExpiry(updated, current.expiresAt());
        reports.put(report.analysisId(), report);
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

    public synchronized Instant extendExpiry(UUID id) {
        AnalysisReport report = get(id);
        Instant expiresAt = report.expiresAt().plus(EXTENSION);
        reports.put(id, withExpiry(report, expiresAt));
        return expiresAt;
    }

    private static AnalysisReport withExpiry(AnalysisReport report, Instant expiresAt) {
        return new AnalysisReport(report.analysisId(), expiresAt, report.dumps(), report.findings(),
                report.duplicatesSkipped(), report.dumpFingerprints());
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
