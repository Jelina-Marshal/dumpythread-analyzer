package com.dumpythread.analyzer.recommendations;

import com.dumpythread.analyzer.analysis.AnalysisReport.Finding;
import org.springframework.stereotype.Service;

@Service
public class FindingSuggestionService {
    public Suggestion suggest(Finding finding) {
        String guidance = switch (finding.kind()) {
            case "JVM_REPORTED_DEADLOCK" -> "Review the locks in the JVM deadlock report and establish a consistent acquisition order.";
            case "MONITOR_DEADLOCK" -> "Trace the monitor cycle through the participating threads and establish a consistent acquisition order.";
            case "BLOCKED_THREAD" -> "Inspect the waiting monitor and its owner if captured. Compare repeat dumps before treating the wait as persistent.";
            default -> throw new IllegalArgumentException("Unsupported finding kind.");
        };
        return new Suggestion(finding.findingId(), guidance, finding.evidence(),
                "A line-level change requires source from the deployed build and evidence tying the code to the issue.");
    }

    public record Suggestion(String findingId, String guidance, String evidence, String limitation) {}
}
