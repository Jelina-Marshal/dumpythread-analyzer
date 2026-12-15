package com.dumpythread.analyzer.model;

import java.util.List;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;

public record DumpAnalysis(int part, Format format, long sizeBytes, List<ThreadDetails> threads,
                           String deadlockSummary, String captureTime) {
    public record ThreadDetails(String threadId, int part, String runtimeThreadId, String name,
                                String state, Boolean virtual, List<String> stack, List<Lock> locks) {}

    public record Lock(String kind, String object) {}
}
