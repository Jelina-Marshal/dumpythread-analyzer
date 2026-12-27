package com.dumpythread.analyzer.analysis;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import com.dumpythread.analyzer.analysis.AnalysisReport.CaptureOwner;
import com.dumpythread.analyzer.analysis.AnalysisReport.Finding;
import com.dumpythread.analyzer.analysis.AnalysisReport.MonitorWait;
import com.dumpythread.analyzer.analysis.AnalysisReport.RecurringWait;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;

final class RecurringMonitorWaits {
    private RecurringMonitorWaits() {}

    static List<RecurringWait> find(List<DumpAnalysis> dumps, List<Finding> findings) {
        if (dumps.size() < 2) {
            return List.of();
        }
        Map<String, ThreadDetails> threads = new HashMap<>();
        for (DumpAnalysis dump : dumps) {
            for (ThreadDetails thread : dump.threads()) {
                threads.put(thread.threadId(), thread);
            }
        }
        Map<WaitSignature, TreeMap<Integer, CaptureOwner>> captures = new LinkedHashMap<>();
        for (Finding finding : findings) {
            if (!"BLOCKED_THREAD".equals(finding.kind()) || finding.monitorWaits().isEmpty()) {
                continue;
            }
            ThreadDetails thread = threads.get(finding.threadId());
            if (thread.runtimeThreadId() == null || thread.runtimeThreadId().isBlank() || thread.stack().isEmpty()) {
                continue;
            }
            MonitorWait wait = finding.monitorWaits().getFirst();
            WaitSignature signature = new WaitSignature(thread.runtimeThreadId(), thread.name(),
                    wait.monitor(), thread.stack().getFirst());
            CaptureOwner owner = new CaptureOwner(finding.part(), wait.ownerThreadId(), wait.ownerName(),
                    finding.dumpEvidence(), wait.waiterThreadId());
            captures.computeIfAbsent(signature, ignored -> new TreeMap<>()).merge(finding.part(), owner,
                    RecurringMonitorWaits::mergeCapture);
        }
        List<RecurringWait> matches = new ArrayList<>();
        captures.forEach((signature, owners) -> {
            if (owners.size() >= 2) {
                matches.add(new RecurringWait(signature.threadName(), signature.monitor(), signature.topFrame(),
                        List.copyOf(owners.keySet()), List.copyOf(owners.values())));
            }
        });
        matches.sort(Comparator.comparingInt((RecurringWait match) -> match.parts().size()).reversed());
        return List.copyOf(matches);
    }

    private static CaptureOwner mergeCapture(CaptureOwner first, CaptureOwner second) {
        String waiter = Objects.equals(first.waiterThreadId(), second.waiterThreadId()) ? first.waiterThreadId() : null;
        if (!Objects.equals(first.ownerThreadId(), second.ownerThreadId())) {
            return new CaptureOwner(first.part(), null, null, List.of(), waiter);
        }
        return new CaptureOwner(first.part(), first.ownerThreadId(), first.ownerName(), first.dumpEvidence(), waiter);
    }

    private record WaitSignature(String runtimeThreadId, String threadName, String monitor, String topFrame) {}
}
