package com.dumpythread.analyzer.api;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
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
        List<DumpAnalysis> snapshots = inspectUniqueDumps(dumps);
        AnalysisReport report = reports.save(snapshots, dumps.size() - snapshots.size());
        return ResponseEntity.ok()
                .location(URI.create(AnalysisUploadConstants.PATH + "/" + report.analysisId()))
                .cacheControl(CacheControl.noStore())
                .body(new UploadReceipt(report.analysisId(), report.receipts(), report.duplicatesSkipped()));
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

    private List<DumpAnalysis> inspectUniqueDumps(List<MultipartFile> dumps) {
        List<byte[]> seen = new ArrayList<>(dumps.size());
        List<DumpAnalysis> snapshots = new ArrayList<>(dumps.size());
        for (int index = 0; index < dumps.size(); index++) {
            byte[] bytes = readDump(dumps.get(index));
            if (seen.stream().anyMatch(previous -> Arrays.equals(previous, bytes))) {
                continue;
            }
            snapshots.add(inspectDump(bytes, index + 1));
            seen.add(bytes);
        }
        return snapshots;
    }

    private DumpAnalysis inspectDump(byte[] bytes, int part) {
        try {
            return parser.parse(detector.detect(bytes), part, bytes.length);
        } catch (ResponseStatusException ex) {
            throw new ResponseStatusException(ex.getStatusCode(), "Dump " + part + ": " + ex.getReason());
        }
    }

    private byte[] readDump(MultipartFile dump) {
        try {
            return dump.getBytes();
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not read the upload.");
        }
    }

    public record UploadReceipt(UUID analysisId, List<DumpReceipt> dumps, int duplicatesSkipped) {}
}
