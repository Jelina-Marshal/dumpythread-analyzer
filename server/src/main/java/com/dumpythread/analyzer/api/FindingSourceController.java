package com.dumpythread.analyzer.api;

import java.util.UUID;

import com.dumpythread.analyzer.analysis.AnalysisReport;
import com.dumpythread.analyzer.analysis.AnalysisReport.Finding;
import com.dumpythread.analyzer.analysis.AnalysisReportStore;
import com.dumpythread.analyzer.source.FindingSourceService;
import com.dumpythread.analyzer.source.FindingSourceService.SourceReport;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
        Finding finding = report.findings().stream()
                .filter(item -> item.findingId().equals(findingId)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Finding not found."));
        SourceReport result = source.locate(report, finding, sample, repository, commit,
                sourceRoot == null ? "src/main/java" : sourceRoot);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }
}
