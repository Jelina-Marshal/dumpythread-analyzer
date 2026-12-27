package com.dumpythread.analyzer.analysis;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.EvidenceLine;
import com.dumpythread.analyzer.model.DumpAnalysis.Lock;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;

public record AnalysisReport(UUID analysisId, Instant expiresAt, List<DumpAnalysis> dumps,
                             List<Finding> findings, int duplicatesSkipped, List<String> dumpFingerprints) {
    private static final int MAX_CYCLE_EVIDENCE_LINKS = 8;

    public static AnalysisReport create(UUID id, Instant expiresAt, List<DumpAnalysis> dumps, int duplicatesSkipped,
                                        List<String> dumpFingerprints) {
        List<Finding> findings = new ArrayList<>();
        for (DumpAnalysis dump : dumps) {
            MonitorWaitGraph graph = new MonitorWaitGraph(dump.threads());
            Map<String, ThreadDetails> threads = new HashMap<>();
            dump.threads().forEach(thread -> threads.put(thread.threadId(), thread));
            if (dump.deadlockSummary() != null) {
                findings.add(new Finding("deadlock-" + dump.part(), "JVM_REPORTED_DEADLOCK", dump.part(),
                        null, dump.deadlockSummary(), List.of(), null,
                        List.of(new EvidenceExcerpt(dump.part(), "JVM deadlock excerpt", dump.deadlockExcerpt()))));
            } else {
                for (List<MonitorWait> cycle : graph.cycles()) {
                    findings.add(new Finding("monitor-deadlock-" + cycle.getFirst().waiterThreadId(),
                            "MONITOR_DEADLOCK", dump.part(), null,
                            "Captured monitor ownership and acquisition waits form a cycle.", cycle, null,
                            cycle.stream().limit(MAX_CYCLE_EVIDENCE_LINKS)
                                    .flatMap(wait -> waitExcerpts(threads, wait).stream()).toList()));
                }
            }
            for (ThreadDetails thread : dump.threads()) {
                if ("BLOCKED".equals(thread.state())) {
                    MonitorWait wait = graph.waitFor(thread.threadId());
                    findings.add(new Finding("blocked-" + thread.threadId(), "BLOCKED_THREAD", dump.part(),
                            thread.threadId(), "Thread state was BLOCKED at capture.",
                            wait == null ? List.of() : List.of(wait), thread.name(),
                            wait == null ? List.of(excerpt(thread, "Blocked thread", null)) : waitExcerpts(threads, wait)));
                }
            }
        }
        findings.sort(Comparator.comparing(finding -> "BLOCKED_THREAD".equals(finding.kind())));
        return new AnalysisReport(id, expiresAt, List.copyOf(dumps), List.copyOf(findings), duplicatesSkipped,
                List.copyOf(dumpFingerprints));
    }

    private static List<EvidenceExcerpt> waitExcerpts(Map<String, ThreadDetails> threads, MonitorWait wait) {
        ThreadDetails waiter = threads.get(wait.waiterThreadId());
        EvidenceExcerpt waiting = excerpt(waiter, "Waiting thread", waiter.locks().stream()
                .filter(lock -> wait.monitor().equals(lock.object()) && MonitorWaitGraph.isAcquisition(lock))
                .findFirst().orElse(null));
        ThreadDetails owner = threads.get(wait.ownerThreadId());
        if (owner == null) return List.of(waiting);
        Lock lock = owner.locks().stream()
                .filter(item -> "locked".equals(item.kind()) && wait.monitor().equals(item.object()))
                .findFirst().orElse(null);
        return List.of(waiting, excerpt(owner, "Monitor owner", lock));
    }

    private static EvidenceExcerpt excerpt(ThreadDetails thread, String role, Lock lock) {
        List<EvidenceLine> lines = new ArrayList<>(thread.excerpt());
        if (lock != null && lock.evidence() != null) lines.add(lock.evidence());
        return new EvidenceExcerpt(thread.part(), role, List.copyOf(lines));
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
                          List<MonitorWait> monitorWaits, String threadName, List<EvidenceExcerpt> dumpEvidence) {}

    public record EvidenceExcerpt(int part, String role, List<EvidenceLine> lines) {}

    public record MonitorWait(String waiterThreadId, String waiterName, String monitor, String ownerThreadId,
                              String ownerName, String ownerTopFrame) {}

    public record RecurringWait(String threadName, String monitor, String topFrame, List<Integer> parts,
                               List<CaptureOwner> captureOwners) {}

    public record CaptureOwner(int part, String ownerThreadId, String ownerName, List<EvidenceExcerpt> dumpEvidence,
                               String waiterThreadId) {}

    public record DumpReceipt(int part, Format format, long sizeBytes, String captureTime, int threadCount,
                              int threadsMissingState, int threadsWithLockRecords, long findingCount) {}
}
