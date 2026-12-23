package com.dumpythread.analyzer.api;

import java.io.IOException;
import java.net.URI;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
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
import org.springframework.web.bind.annotation.PathVariable;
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
        List<MultipartFile> dumps = getValidatedDumps(request);
        Captures captures = inspectUniqueDumps(dumps, List.of(), 0);
        return receipt(reports.save(captures.dumps(), dumps.size() - captures.dumps().size(), captures.fingerprints()));
    }

    @PostMapping(path = AnalysisUploadConstants.PATH + "/{analysisId}/dumps", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<UploadReceipt> addDumps(@PathVariable UUID analysisId, MultipartHttpServletRequest request) {
        List<MultipartFile> dumps = getValidatedDumps(request);
        AnalysisReport original = reports.get(analysisId);
        Captures added = inspectUniqueDumps(dumps, original.dumpFingerprints(),
                original.dumps().size() + original.duplicatesSkipped());
        AnalysisReport updated = appendCaptures(original, added, dumps.size());
        return receipt(reports.replaceCaptures(original, updated));
    }

    private AnalysisReport appendCaptures(AnalysisReport original, Captures added, int uploadedCount) {
        List<DumpAnalysis> combined = new ArrayList<>(original.dumps());
        combined.addAll(added.dumps());
        if (combined.size() > AnalysisUploadConstants.MAX_DUMPS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "An analysis can contain at most " + AnalysisUploadConstants.MAX_DUMPS + " unique dumps.");
        }
        List<String> fingerprints = new ArrayList<>(original.dumpFingerprints());
        fingerprints.addAll(added.fingerprints());
        return AnalysisReport.create(original.analysisId(), original.expiresAt(), combined,
                original.duplicatesSkipped() + uploadedCount - added.dumps().size(), fingerprints);
    }

    private ResponseEntity<UploadReceipt> receipt(AnalysisReport report) {
        return ResponseEntity.ok()
                .location(URI.create(AnalysisUploadConstants.PATH + "/" + report.analysisId()))
                .cacheControl(CacheControl.noStore())
                .body(new UploadReceipt(report.analysisId(), report.receipts(), report.duplicatesSkipped()));
    }

    private List<MultipartFile> getValidatedDumps(MultipartHttpServletRequest request) {
        if (CorsUtils.isCorsRequest(request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cross-origin uploads are disabled.");
        }
        List<MultipartFile> dumps = request.getFiles(AnalysisUploadConstants.DUMP_FIELD);
        if (dumps.isEmpty() || dumps.size() > AnalysisUploadConstants.MAX_DUMPS
                || request.getMultiFileMap().size() != 1 || !request.getParameterMap().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Send one to %d files using the multipart field '%s'."
                            .formatted(AnalysisUploadConstants.MAX_DUMPS, AnalysisUploadConstants.DUMP_FIELD));
        }
        return dumps;
    }

    private Captures inspectUniqueDumps(List<MultipartFile> dumps, List<String> previousFingerprints, int offset) {
        MessageDigest digest = sha256();
        List<byte[]> seen = new ArrayList<>(dumps.size());
        List<DumpAnalysis> snapshots = new ArrayList<>(dumps.size());
        List<String> fingerprints = new ArrayList<>(dumps.size());
        for (int index = 0; index < dumps.size(); index++) {
            byte[] bytes = readDump(dumps.get(index));
            String fingerprint = HexFormat.of().formatHex(digest.digest(bytes));
            if (previousFingerprints.contains(fingerprint)
                    || seen.stream().anyMatch(previous -> Arrays.equals(previous, bytes))) {
                continue;
            }
            snapshots.add(inspectDump(bytes, offset + index + 1));
            seen.add(bytes);
            fingerprints.add(fingerprint);
        }
        return new Captures(snapshots, fingerprints);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable.", ex);
        }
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

    private record Captures(List<DumpAnalysis> dumps, List<String> fingerprints) {}
}
