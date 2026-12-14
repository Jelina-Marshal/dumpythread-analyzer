package com.dumpythread.analyzer.analysis;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;

public record AnalysisReport(UUID analysisId, Instant expiresAt, List<DumpAnalysis> dumps,
                             List<Finding> findings, int duplicatesSkipped) {
    public static AnalysisReport create(UUID id, Instant expiresAt, List<DumpAnalysis> dumps, int duplicatesSkipped) {
        List<Finding> findings = new ArrayList<>();
        for (DumpAnalysis dump : dumps) {
            if (dump.deadlockSummary() != null) {
                findings.add(new Finding("deadlock-" + dump.part(), "JVM_REPORTED_DEADLOCK", dump.part(),
                        null, dump.deadlockSummary()));
            }
            for (ThreadDetails thread : dump.threads()) {
                if ("BLOCKED".equals(thread.state())) {
                    findings.add(new Finding("blocked-" + thread.threadId(), "BLOCKED_THREAD", dump.part(),
                            thread.threadId(), "Thread state was BLOCKED at capture."));
                }
            }
        }
        return new AnalysisReport(id, expiresAt, List.copyOf(dumps), List.copyOf(findings), duplicatesSkipped);
    }

    public List<DumpReceipt> receipts() {
        return dumps.stream().map(dump -> new DumpReceipt(dump.part(), dump.format(), dump.sizeBytes())).toList();
    }

    public record Finding(String findingId, String kind, int part, String threadId, String evidence) {}

    public record DumpReceipt(int part, Format format, long sizeBytes) {}
}
