package com.dumpythread.analyzer.api;

import jakarta.servlet.MultipartConfigElement;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

@RestControllerAdvice
public class UploadErrorHandler {
    private static final long BYTES_PER_MIB = 1024L * 1024;

    private final MultipartConfigElement multipartConfig;

    public UploadErrorHandler(MultipartConfigElement multipartConfig) {
        this.multipartConfig = multipartConfig;
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ProblemDetail tooLarge() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE,
                ("Upload too large. Limits: %s per file and %s for the entire request, including multipart overhead. "
                        + "Try a smaller thread dump or upload fewer files at a time.")
                        .formatted(formatLimit(multipartConfig.getMaxFileSize()),
                                formatLimit(multipartConfig.getMaxRequestSize())));
    }

    private static String formatLimit(long bytes) {
        if (bytes < 0) {
            return "unlimited";
        }
        if (bytes > 0 && bytes % BYTES_PER_MIB == 0) {
            return bytes / BYTES_PER_MIB + " MiB";
        }
        return bytes + " bytes";
    }

    @ExceptionHandler(MultipartException.class)
    public ProblemDetail malformedMultipart() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The multipart upload could not be read.");
    }
}
