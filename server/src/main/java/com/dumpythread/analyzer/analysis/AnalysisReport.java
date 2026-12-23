package com.dumpythread.analyzer.analysis;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;

public record AnalysisReport(UUID analysisId, Instant expiresAt, List<DumpAnalysis> dumps,
                             List<Finding> findings, int duplicatesSkipped, List<String> dumpFingerprints) {
    public static AnalysisReport create(UUID id, Instant expiresAt, List<DumpAnalysis> dumps, int duplicatesSkipped,
                                        List<String> dumpFingerprints) {
        List<Finding> findings = new ArrayList<>();
        for (DumpAnalysis dump : dumps) {
            MonitorWaitGraph graph = new MonitorWaitGraph(dump.threads());
            if (dump.deadlockSummary() != null) {
                findings.add(new Finding("deadlock-" + dump.part(), "JVM_REPORTED_DEADLOCK", dump.part(),
                        null, dump.deadlockSummary(), List.of(), null));
            } else {
                for (List<MonitorWait> cycle : graph.cycles()) {
                    findings.add(new Finding("monitor-deadlock-" + cycle.getFirst().waiterThreadId(),
                            "MONITOR_DEADLOCK", dump.part(), null,
                            "Captured monitor ownership and acquisition waits form a cycle.", cycle, null));
                }
            }
            for (ThreadDetails thread : dump.threads()) {
                if ("BLOCKED".equals(thread.state())) {
                    MonitorWait wait = graph.waitFor(thread.threadId());
                    findings.add(new Finding("blocked-" + thread.threadId(), "BLOCKED_THREAD", dump.part(),
                            thread.threadId(), "Thread state was BLOCKED at capture.",
                            wait == null ? List.of() : List.of(wait), thread.name()));
                }
            }
        }
        findings.sort(Comparator.comparing(finding -> "BLOCKED_THREAD".equals(finding.kind())));
        return new AnalysisReport(id, expiresAt, List.copyOf(dumps), List.copyOf(findings), duplicatesSkipped,
                List.copyOf(dumpFingerprints));
    }

    public List<RecurringWait> recurringWaits() {
        return RecurringMonitorWaits.find(dumps, findings);
    }

    public List<DumpReceipt> receipts() {
        return dumps.stream().map(this::receipt).toList();
    }

    private DumpReceipt receipt(DumpAnalysis dump) {
        int missingStates = 0;
        int recordedLocks = 0;
        for (ThreadDetails thread : dump.threads()) {
            if (thread.state() == null || thread.state().isBlank()) {
                missingStates++;
            }
            if (!thread.locks().isEmpty()) {
                recordedLocks++;
            }
        }
        long findingCount = findings.stream().filter(finding -> finding.part() == dump.part()).count();
        return new DumpReceipt(dump.part(), dump.format(), dump.sizeBytes(), dump.captureTime(),
                dump.threads().size(), missingStates, recordedLocks, findingCount);
    }

    public record Finding(String findingId, String kind, int part, String threadId, String evidence,
                          List<MonitorWait> monitorWaits, String threadName) {}

    public record MonitorWait(String waiterThreadId, String waiterName, String monitor, String ownerThreadId,
                              String ownerName, String ownerTopFrame) {}

    public record RecurringWait(String threadName, String monitor, String topFrame, List<Integer> parts,
                               List<CaptureOwner> captureOwners) {}

    public record CaptureOwner(int part, String ownerThreadId, String ownerName) {}

    public record DumpReceipt(int part, Format format, long sizeBytes, String captureTime, int threadCount,
                              int threadsMissingState, int threadsWithLockRecords, long findingCount) {}
}
