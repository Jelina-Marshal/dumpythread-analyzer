package com.dumpythread.analyzer.api;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector;
import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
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

    public AnalysisUploadController(ThreadDumpFormatDetector detector) {
        this.detector = detector;
    }

    @PostMapping(path = AnalysisUploadConstants.PATH, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<UploadReceipt> upload(MultipartHttpServletRequest request) {
        if (CorsUtils.isCorsRequest(request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Cross-origin uploads are disabled.");
        }

        List<MultipartFile> dumps = getValidatedDumps(request);
        List<DumpReceipt> receipts = new ArrayList<>(dumps.size());
        for (int index = 0; index < dumps.size(); index++) {
            receipts.add(inspectDump(dumps.get(index), index + 1));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new UploadReceipt(receipts));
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

    private DumpReceipt inspectDump(MultipartFile dump, int part) {
        try {
            return new DumpReceipt(part, detector.detect(dump.getBytes()), dump.getSize());
        } catch (ResponseStatusException ex) {
            throw new ResponseStatusException(ex.getStatusCode(), "Dump " + part + ": " + ex.getReason());
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not read the upload.");
        }
    }

    public record UploadReceipt(List<DumpReceipt> dumps) {}

    public record DumpReceipt(int part, Format format, long sizeBytes) {}
}
