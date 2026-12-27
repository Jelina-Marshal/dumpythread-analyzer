package com.dumpythread.analyzer.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import com.dumpythread.analyzer.analysis.AnalysisReport;
import com.dumpythread.analyzer.analysis.AnalysisReport.DumpReceipt;
import com.dumpythread.analyzer.analysis.AnalysisReport.Finding;
import com.dumpythread.analyzer.analysis.AnalysisReport.RecurringWait;
import com.dumpythread.analyzer.analysis.AnalysisReportStore;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;
import com.dumpythread.analyzer.recommendations.FindingSuggestionService;
import com.dumpythread.analyzer.recommendations.FindingSuggestionService.Suggestion;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(AnalysisUploadConstants.PATH + "/{analysisId}")
public class AnalysisReadController {
    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);
    private static final MediaType ZIP = MediaType.parseMediaType("application/zip");
    private final AnalysisReportStore reports;
    private final FindingSuggestionService suggestions;

    public AnalysisReadController(AnalysisReportStore reports, FindingSuggestionService suggestions) {
        this.reports = reports;
        this.suggestions = suggestions;
    }

    @GetMapping
    public ResponseEntity<ReportSummary> report(@PathVariable UUID analysisId) {
        return privateResponse(summarize(reports.get(analysisId)));
    }

    @GetMapping(path = "/export", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReportExport> export(@PathVariable UUID analysisId) {
        AnalysisReport report = reports.get(analysisId);
        String filename = "dumpythread-analysis-" + analysisId + ".json";
        return download(filename, MediaType.APPLICATION_JSON)
                .body(new ReportExport(summarize(report), report.dumps()));
    }

    @GetMapping(path = "/export/threads", produces = "text/csv")
    public ResponseEntity<String> exportThreads(@PathVariable UUID analysisId) {
        AnalysisReport report = reports.get(analysisId);
        return download("dumpythread-threads-" + analysisId + ".csv", CSV).body(ReportCsvExport.threads(report));
    }

    @GetMapping(path = "/export/csv", produces = "application/zip")
    public ResponseEntity<byte[]> exportCsvArchive(@PathVariable UUID analysisId) throws IOException {
        AnalysisReport report = reports.get(analysisId);
        return download("dumpythread-analysis-" + analysisId + ".zip", ZIP).body(ReportCsvExport.archive(report));
    }

    private static ResponseEntity.BodyBuilder download(String filename, MediaType contentType) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(contentType)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(filename).build().toString());
    }

    private static ReportSummary summarize(AnalysisReport report) {
        List<String> limitations = List.of(
                "Thread and lock details depend on what the capture includes.",
                "A BLOCKED state describes the capture instant. It does not establish duration or root cause.",
                "Deadlock findings require an explicit JVM summary or a cycle in captured monitor waits and ownership.");
        return new ReportSummary(report.analysisId(), "COMPLETE", report.expiresAt(), report.receipts(),
                (int) threadsIn(report).count(), report.findings(), limitations, report.duplicatesSkipped(),
                report.recurringWaits(), assignedThreadNames(report));
    }

    private static Map<String, String> assignedThreadNames(AnalysisReport report) {
        Map<String, Integer> counts = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        threadsIn(report).filter(thread -> thread.name().isBlank()).forEach(thread -> {
            String state = thread.state();
            String reason = state == null || state.isBlank() ? "" :
                    state.toLowerCase(Locale.ROOT).replace('_', ' ') + " ";
            names.put(thread.threadId(), reason + "thread-" + counts.merge(reason, 1, Integer::sum));
        });
        return names;
    }

    @PostMapping(path = "/extend-expiry", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ReportExpiry> extendExpiry(@PathVariable UUID analysisId) {
        return privateResponse(new ReportExpiry(reports.extendExpiry(analysisId)));
    }

    @GetMapping("/threads")
    public ResponseEntity<ThreadPage> threads(@PathVariable UUID analysisId,
                                              @RequestParam(defaultValue = "0") int page,
                                              @RequestParam(defaultValue = "50") int size,
                                              @RequestParam(defaultValue = "") String name,
                                              @RequestParam(defaultValue = "") String state,
                                              @RequestParam(required = false) String revealThreadId) {
        validatePage(page, size);
        String searchName = name.strip().toLowerCase(Locale.ROOT);
        List<String> searchStates = Arrays.stream(state.split(",")).map(String::strip)
                .filter(value -> !value.isEmpty()).toList();
        AnalysisReport report = reports.get(analysisId);
        Map<String, String> assignedNames = searchName.isEmpty() ? Map.of() : assignedThreadNames(report);
        List<ThreadDetails> matches = threadsIn(report)
                .filter(thread -> matches(thread, searchName, searchStates, assignedNames)).toList();
        if (revealThreadId != null) {
            page = pageContaining(matches, revealThreadId, size);
        }
        int first = (int) Math.min((long) page * size, matches.size());
        List<ThreadSummary> items = matches.subList(first, Math.min(first + size, matches.size()))
                .stream().map(ThreadSummary::from).toList();
        return privateResponse(new ThreadPage(page, size, matches.size(), items));
    }

    @GetMapping("/threads/{threadId}")
    public ResponseEntity<ThreadDetails> thread(@PathVariable UUID analysisId, @PathVariable String threadId) {
        ThreadDetails thread = threadsIn(reports.get(analysisId))
                .filter(item -> item.threadId().equals(threadId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Thread not found."));
        return privateResponse(thread);
    }

    @GetMapping("/findings/{findingId}/suggestion")
    public ResponseEntity<Suggestion> suggestion(@PathVariable UUID analysisId, @PathVariable String findingId) {
        Finding finding = reports.get(analysisId).findings().stream()
                .filter(item -> item.findingId().equals(findingId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Finding not found."));
        return privateResponse(suggestions.suggest(finding));
    }

    private static int pageContaining(List<ThreadDetails> matches, String threadId, int size) {
        for (int index = 0; index < matches.size(); index++) {
            if (matches.get(index).threadId().equals(threadId)) return index / size;
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Thread not found.");
    }

    private static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > AnalysisUploadConstants.MAX_PAGE_SIZE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Page must be nonnegative and size must be between 1 and " + AnalysisUploadConstants.MAX_PAGE_SIZE + ".");
        }
    }

    private static boolean matches(ThreadDetails thread, String name, List<String> states,
                                   Map<String, String> assignedNames) {
        String assignedName = assignedNames.get(thread.threadId());
        String displayName = assignedName == null ? thread.name() : "Unknown thread (assigned: " + assignedName + ")";
        return displayName.toLowerCase(Locale.ROOT).contains(name)
                && (states.isEmpty() || states.stream().anyMatch(state -> state.equalsIgnoreCase(thread.state())));
    }

    private static Stream<ThreadDetails> threadsIn(AnalysisReport report) {
        return report.dumps().stream().flatMap(dump -> dump.threads().stream());
    }

    private static <T> ResponseEntity<T> privateResponse(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    public record ReportSummary(UUID analysisId, String status, Instant expiresAt, List<DumpReceipt> dumps,
                                int threadCount, List<Finding> findings, List<String> limitations,
                                int duplicatesSkipped, List<RecurringWait> recurringWaits,
                                Map<String, String> assignedThreadNames) {}

    public record ThreadPage(int page, int size, int total, List<ThreadSummary> items) {}

    public record ReportExport(ReportSummary summary, List<DumpAnalysis> captures) {}

    public record ReportExpiry(Instant expiresAt) {}

    public record ThreadSummary(String threadId, int part, String name, String state, Boolean virtual) {
        private static ThreadSummary from(ThreadDetails thread) {
            return new ThreadSummary(thread.threadId(), thread.part(), thread.name(), thread.state(), thread.virtual());
        }
    }
}
