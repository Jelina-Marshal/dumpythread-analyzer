package com.dumpythread.analyzer.source;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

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
    private static final int MAX_REPOSITORIES = 4;
    private static final int MAX_MATCHES = 4;
    private static final int MAX_FILES = 5;
    private static final int MAX_FRAMES_PER_THREAD = 8;

    private final RepositorySource source;

    public FindingSourceService(RepositorySource source) {
        this.source = source;
    }

    public SourceReport locate(AnalysisReport report, Finding finding, boolean sample, String repository,
                               String commit, String sourceRoot) {
        return locateIn(report, finding, List.of(Selection.create(sample, repository.strip(), commit.strip(), sourceRoot.strip())));
    }

    public SourceReport locate(AnalysisReport report, Finding finding, List<RepositoryConnection> repositories) {
        if (repositories.isEmpty() || repositories.size() > MAX_REPOSITORIES) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select one to four repository connections.");
        }
        List<Selection> selections = repositories.stream().map(FindingSourceService::selection).distinct().toList();
        return locateIn(report, finding, selections);
    }

    private static Selection selection(RepositoryConnection repository) {
        if (repository == null || repository.repository() == null || repository.commit() == null
                || repository.sourceRoot() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Each connection requires a repository, commit, and source root.");
        }
        return Selection.create(false, repository.repository().strip(), repository.commit().strip(), repository.sourceRoot().strip());
    }

    private SourceReport locateIn(AnalysisReport report, Finding finding, List<Selection> selections) {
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

        Map<Selection, Map<String, Optional<JavaSource>>> files = new HashMap<>();
        List<SourceMatch> matches = new ArrayList<>();
        for (var participant : participants.entrySet()) {
            ThreadDetails thread = threads.get(participant.getKey());
            if (thread != null) {
                matches.addAll(findMatches(thread, participant.getValue(), finding.kind(), selections, files,
                        MAX_MATCHES - matches.size()));
            }
            if (matches.size() == MAX_MATCHES) break;
        }
        String label = selections.stream().map(Selection::label).distinct().collect(Collectors.joining(", "));
        return new SourceReport(label, selections.getFirst().sample(), List.copyOf(matches));
    }

    private List<SourceMatch> findMatches(ThreadDetails thread, String role, String kind, List<Selection> selections,
                                          Map<Selection, Map<String, Optional<JavaSource>>> files, int remaining) {
        Map<Selection, SourceMatch> matches = new LinkedHashMap<>();
        for (String text : thread.stack().stream().limit(MAX_FRAMES_PER_THREAD).toList()) {
            StackSourceFrame frame = StackSourceFrame.parse(text).orElse(null);
            if (frame == null || frame.packageName().startsWith("java.") || frame.packageName().startsWith("jdk.")) {
                continue;
            }
            matchFrame(thread, role, kind, selections, files, frame)
                    .ifPresent(match -> matches.putIfAbsent(match.selection(), match.source()));
            if (matches.size() >= Math.min(remaining, selections.size())) break;
        }
        return List.copyOf(matches.values());
    }

    private Optional<LocatedMatch> matchFrame(ThreadDetails thread, String role, String kind, List<Selection> selections,
                                            Map<Selection, Map<String, Optional<JavaSource>>> files, StackSourceFrame frame) {
        LocatedMatch match = null;
        for (Selection selection : selections) {
            Map<String, Optional<JavaSource>> repositoryFiles = files.computeIfAbsent(selection, ignored -> new HashMap<>());
            String path = selection.path(frame);
            if (!repositoryFiles.containsKey(path) && repositoryFiles.size() >= MAX_FILES) return Optional.empty();
            JavaSource file = repositoryFiles.computeIfAbsent(path, ignored -> read(selection, path, frame.filename())).orElse(null);
            if (file == null || !file.matches(frame)) continue;
            if (match != null) return Optional.empty();
            match = new LocatedMatch(selection, new SourceMatch(thread.threadId(), thread.name(), role, path, frame.line(), selection.lineUrl(path, frame.line()),
                    file.excerpt(frame.line()), suggestion(kind, role, file.lines().get(frame.line() - 1)), selection.label()));
        }
        return Optional.ofNullable(match);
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

    private record LocatedMatch(Selection selection, SourceMatch source) {}

    public record RepositoryConnection(String repository, String commit, String sourceRoot) {}

    public record SourceReport(String source, boolean sample, List<SourceMatch> matches) {}

    public record SourceMatch(String threadId, String threadName, String role, String path, int line, String url,
                              List<SourceLine> excerpt, String suggestion, String source) {}
}
