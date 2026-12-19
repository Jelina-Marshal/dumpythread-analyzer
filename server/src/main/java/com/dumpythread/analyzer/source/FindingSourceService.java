package com.dumpythread.analyzer.source;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.dumpythread.analyzer.analysis.AnalysisReport;
import com.dumpythread.analyzer.analysis.AnalysisReport.Finding;
import com.dumpythread.analyzer.analysis.AnalysisReport.MonitorWait;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;
import com.dumpythread.analyzer.source.JavaSource.SourceLine;
import com.dumpythread.analyzer.source.RepositorySource.Selection;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class FindingSourceService {
    private static final int MAX_MATCHES = 4;
    private static final int MAX_FILES = 5;
    private static final int MAX_FRAMES_PER_THREAD = 8;

    private final RepositorySource source;

    public FindingSourceService(RepositorySource source) {
        this.source = source;
    }

    public SourceReport locate(AnalysisReport report, Finding finding, boolean sample, String repository,
                               String commit, String sourceRoot) {
        Selection selection = Selection.create(sample, repository.strip(), commit.strip(), sourceRoot.strip());
        Map<String, String> participants = new LinkedHashMap<>();
        if (finding.threadId() != null) participants.put(finding.threadId(), "Waiting Thread");
        for (MonitorWait wait : finding.monitorWaits()) {
            participants.putIfAbsent(wait.waiterThreadId(), "Waiting Thread");
        }
        for (MonitorWait wait : finding.monitorWaits()) {
            if (wait.ownerThreadId() != null) participants.putIfAbsent(wait.ownerThreadId(), "Monitor Owner");
        }

        Map<String, ThreadDetails> threads = new HashMap<>();
        report.dumps().stream().filter(dump -> dump.part() == finding.part())
                .flatMap(dump -> dump.threads().stream()).forEach(thread -> threads.put(thread.threadId(), thread));

        Map<String, Optional<JavaSource>> files = new HashMap<>();
        List<SourceMatch> matches = new ArrayList<>();
        for (var participant : participants.entrySet()) {
            ThreadDetails thread = threads.get(participant.getKey());
            if (thread != null) {
                findMatch(thread, participant.getValue(), finding.kind(), selection, files).ifPresent(matches::add);
            }
            if (matches.size() == MAX_MATCHES) break;
        }
        return new SourceReport(selection.label(), selection.sample(), List.copyOf(matches));
    }

    private Optional<SourceMatch> findMatch(ThreadDetails thread, String role, String kind, Selection selection,
                                           Map<String, Optional<JavaSource>> files) {
        for (String text : thread.stack().stream().limit(MAX_FRAMES_PER_THREAD).toList()) {
            StackSourceFrame frame = StackSourceFrame.parse(text).orElse(null);
            if (frame == null || frame.packageName().startsWith("java.") || frame.packageName().startsWith("jdk.")) {
                continue;
            }
            String path = selection.path(frame);
            if (!files.containsKey(path) && files.size() == MAX_FILES) continue;
            JavaSource file = files.computeIfAbsent(path, ignored -> read(selection, path, frame.filename())).orElse(null);
            if (file != null && file.matches(frame)) {
                return Optional.of(new SourceMatch(thread.name(), role, path, frame.line(),
                        selection.lineUrl(path, frame.line()), file.excerpt(frame.line()),
                        suggestion(kind, role, file.lines().get(frame.line() - 1))));
            }
        }
        return Optional.empty();
    }

    private Optional<JavaSource> read(Selection selection, String path, String filename) {
        try {
            Optional<String> text = source.read(selection, path);
            return text.isEmpty() ? Optional.empty() : Optional.ofNullable(JavaSource.parse(filename, text.get()));
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Source could not be fetched. Check the repository and commit, then try again.");
        }
    }

    private static String suggestion(String kind, String role, String sourceLine) {
        if ("MONITOR_DEADLOCK".equals(kind)) {
            return "Trace the monitor acquired here and the monitor already held by this thread. "
                    + "Use a consistent acquisition order across the participating methods and test both paths concurrently.";
        }
        if ("Monitor Owner".equals(role)) {
            if (sourceLine.contains("Thread.sleep(")) {
                return "Check whether this sleep has to run while the monitor is held. If it can move outside the synchronized block, "
                        + "verify that shared state is still protected and test with concurrent callers.";
            }
            return "Review how long this path holds the monitor. Check whether blocking work can move outside the critical section "
                    + "while preserving the shared state's invariants.";
        }
        return "Review the monitor acquisition on this path and compare it with the owner's stack. "
                + "Check what the monitor protects before changing the synchronized section.";
    }

    public record SourceReport(String source, boolean sample, List<SourceMatch> matches) {}

    public record SourceMatch(String threadName, String role, String path, int line, String url,
                              List<SourceLine> excerpt, String suggestion) {}
}
