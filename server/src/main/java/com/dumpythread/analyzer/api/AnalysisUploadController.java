package com.dumpythread.analyzer.api;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector;
import com.dumpythread.analyzer.analysis.AnalysisReport;
import com.dumpythread.analyzer.analysis.AnalysisReport.DumpReceipt;
import com.dumpythread.analyzer.analysis.AnalysisReportStore;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.parser.ThreadDumpParser;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AnalysisUploadController {
    private final ThreadDumpFormatDetector detector;

    private final ThreadDumpParser parser;
    private final AnalysisReportStore reports;

    public AnalysisUploadController(ThreadDumpFormatDetector detector, ThreadDumpParser parser,
                                    AnalysisReportStore reports) {
        this.detector = detector;
        this.parser = parser;
        this.reports = reports;
    }

    @PostMapping(path = AnalysisUploadConstants.PATH, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<UploadReceipt> upload(MultipartHttpServletRequest request) {
        if (CorsUtils.isCorsRequest(request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cross-origin uploads are disabled.");
        }

        List<MultipartFile> dumps = getValidatedDumps(request);
        List<DumpAnalysis> snapshots = new ArrayList<>(dumps.size());
        for (int index = 0; index < dumps.size(); index++) {
            snapshots.add(inspectDump(dumps.get(index), index + 1));
        }
        AnalysisReport report = reports.save(snapshots);
        return ResponseEntity.ok()
                .location(URI.create(AnalysisUploadConstants.PATH + "/" + report.analysisId()))
                .cacheControl(CacheControl.noStore())
                .body(new UploadReceipt(report.analysisId(), report.receipts()));
    }

    private List<MultipartFile> getValidatedDumps(MultipartHttpServletRequest request) {
        List<MultipartFile> dumps = request.getFiles(AnalysisUploadConstants.DUMP_FIELD);
        if (dumps.isEmpty() || dumps.size() > AnalysisUploadConstants.MAX_DUMPS
                || request.getMultiFileMap().size() != 1 || !request.getParameterMap().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Send one to %d files using the multipart field '%s'."
                            .formatted(AnalysisUploadConstants.MAX_DUMPS, AnalysisUploadConstants.DUMP_FIELD));
        }
        return dumps;
    }

    private DumpAnalysis inspectDump(MultipartFile dump, int part) {
        try {
            return parser.parse(detector.detect(dump.getBytes()), part, dump.getSize());
        } catch (ResponseStatusException ex) {
            throw new ResponseStatusException(ex.getStatusCode(), "Dump " + part + ": " + ex.getReason());
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not read the upload.");
        }
    }

    public record UploadReceipt(UUID analysisId, List<DumpReceipt> dumps) {}
}
