package com.dumpythread.analyzer.api;

import java.util.List;
import java.util.UUID;

import com.dumpythread.analyzer.analysis.AnalysisReport;
import com.dumpythread.analyzer.analysis.AnalysisReport.Finding;
import com.dumpythread.analyzer.analysis.AnalysisReportStore;
import com.dumpythread.analyzer.source.FindingSourceService;
import com.dumpythread.analyzer.source.FindingSourceService.SourceReport;
import com.dumpythread.analyzer.source.FindingSourceService.RepositoryConnection;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class FindingSourceController {
    private final AnalysisReportStore reports;
    private final FindingSourceService source;

    public FindingSourceController(AnalysisReportStore reports, FindingSourceService source) {
        this.reports = reports;
        this.source = source;
    }

    @GetMapping(AnalysisUploadConstants.PATH + "/{analysisId}/findings/{findingId}/source")
    public ResponseEntity<SourceReport> source(@PathVariable UUID analysisId, @PathVariable String findingId,
            @RequestParam(defaultValue = "false") boolean sample,
            @RequestParam(defaultValue = "") String repository, @RequestParam(defaultValue = "") String commit,
            @RequestParam(required = false) String sourceRoot) {
        AnalysisReport report = reports.get(analysisId);
        return privateResponse(source.locate(report, finding(report, findingId), sample, repository, commit,
                sourceRoot == null ? "src/main/java" : sourceRoot));
    }

    @PostMapping(path = AnalysisUploadConstants.PATH + "/{analysisId}/findings/{findingId}/source",
            consumes = "application/json")
    public ResponseEntity<SourceReport> sources(@PathVariable UUID analysisId, @PathVariable String findingId,
            @RequestBody List<RepositoryConnection> repositories) {
        AnalysisReport report = reports.get(analysisId);
        return privateResponse(source.locate(report, finding(report, findingId), repositories));
    }

    private static Finding finding(AnalysisReport report, String findingId) {
        return report.findings().stream()
                .filter(item -> item.findingId().equals(findingId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Finding not found."));
    }

    private static ResponseEntity<SourceReport> privateResponse(SourceReport result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
