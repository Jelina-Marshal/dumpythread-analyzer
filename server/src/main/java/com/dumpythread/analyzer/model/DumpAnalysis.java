package com.dumpythread.analyzer.model;

import java.util.List;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
import com.fasterxml.jackson.annotation.JsonIgnore;

public record DumpAnalysis(int part, Format format, long sizeBytes, List<ThreadDetails> threads,
                           String deadlockSummary, String captureTime, @JsonIgnore List<EvidenceLine> deadlockExcerpt) {
    public record ThreadDetails(String threadId, int part, String runtimeThreadId, String name,
                                String state, Boolean virtual, List<String> stack, List<Lock> locks,
                                @JsonIgnore List<EvidenceLine> excerpt) {}

    public record Lock(String kind, String object, @JsonIgnore EvidenceLine evidence) {}

    public record EvidenceLine(String location, String text) {}
}
