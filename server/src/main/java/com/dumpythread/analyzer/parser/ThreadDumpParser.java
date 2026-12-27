package com.dumpythread.analyzer.parser;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.DetectedDump;
import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.EvidenceLine;
import com.dumpythread.analyzer.model.DumpAnalysis.Lock;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@Component
public class ThreadDumpParser {
    private static final int MAX_EVIDENCE_TEXT_LENGTH = 512;
    private static final int MAX_DEADLOCK_EXCERPT_LINES = 8;
    private static final int MAX_THREADS_PER_DUMP = 2500;
    private static final int MAX_ENTRIES_PER_DUMP = 25000;
    private static final Pattern HOTSPOT_THREAD = Pattern.compile("^\"(.*)\"[ \\t]+(?:#(\\d+)\\b|.*?\\btid=(0x[0-9a-fA-F]+)).*");
    private static final Pattern JCMD_THREAD = Pattern.compile("^#(\\d+)[ \\t]+\"(.*)\"(?:[ \\t]+(.*))?$");
    private static final Pattern STATE = Pattern.compile("\\b(RUNNABLE|BLOCKED|WAITING|TIMED_WAITING|NEW|TERMINATED)\\b");
    private static final Pattern DEADLOCK_SUMMARY = Pattern.compile("^Found [1-9]\\d* deadlocks?\\.$");
    private static final Pattern TEXT_LOCK = Pattern.compile("^- (locked|waiting to lock|waiting on|parking to wait for|waiting to re-lock in wait\\(\\))\\s+<(.*?)(?:>).*");

    public DumpAnalysis parse(DetectedDump dump, int part, long sizeBytes) {
        DumpBuilder builder = new DumpBuilder(part);
        if (dump.format() == Format.JCMD_THREAD_DUMP_JSON) {
            parseJson(dump.containers(), builder);
        } else {
            parseText(dump, builder);
        }
        return new DumpAnalysis(part, dump.format(), sizeBytes, List.copyOf(builder.threads),
                builder.deadlockSummary, dump.captureTime(), List.copyOf(builder.deadlockExcerpt));
    }

    private void parseText(DetectedDump dump, DumpBuilder builder) {
        boolean hotspot = dump.format() == Format.HOTSPOT_THREAD_PRINT;
        ThreadBuilder current = null;
        int lineNumber = 0;
        for (Iterator<String> lines = dump.text().lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            lineNumber++;
            if (hotspot && line.startsWith("Found ") && line.endsWith("Java-level deadlock:")) {
                builder.addThread(current);
                builder.deadlockExcerpt.add(textEvidence(lineNumber, line));
                readDeadlockSummary(lines, builder, lineNumber);
                return;
            }
            ThreadBuilder header = readHeader(line, hotspot);
            if (header != null) {
                builder.addThread(current);
                current = header;
                current.excerpt.add(textEvidence(lineNumber, line));
            } else if (current != null && !line.isBlank()) {
                readThreadLine(line, lineNumber, current, builder);
            }
        }
        builder.addThread(current);
    }

    private void readDeadlockSummary(Iterator<String> lines, DumpBuilder builder, int lineNumber) {
        while (lines.hasNext()) {
            String line = lines.next();
            lineNumber++;
            if (DEADLOCK_SUMMARY.matcher(line.strip()).matches()) {
                builder.deadlockSummary = line.strip();
                builder.deadlockExcerpt.add(textEvidence(lineNumber, line));
                return;
            }
            if (!line.isBlank() && builder.deadlockExcerpt.size() < MAX_DEADLOCK_EXCERPT_LINES) {
                builder.deadlockExcerpt.add(textEvidence(lineNumber, line));
            }
        }
    }

    private static EvidenceLine textEvidence(int line, String text) {
        return evidence("Line " + line, text);
    }

    private static EvidenceLine evidence(String location, String text) {
        if (text.length() <= MAX_EVIDENCE_TEXT_LENGTH) return new EvidenceLine(location, text);
        int end = MAX_EVIDENCE_TEXT_LENGTH;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return new EvidenceLine(location, text.substring(0, end) + "…");
    }

    private ThreadBuilder readHeader(String line, boolean hotspot) {
        Matcher header = (hotspot ? HOTSPOT_THREAD : JCMD_THREAD).matcher(line);
        if (!header.matches()) {
            return null;
        }
        if (hotspot) {
            String runtimeId = header.group(2) == null ? header.group(3) : header.group(2);
            return new ThreadBuilder(runtimeId, header.group(1));
        }
        ThreadBuilder thread = new ThreadBuilder(header.group(1), header.group(2));
        String tail = header.group(3);
        if (tail != null) {
            thread.state = stateFrom(tail);
            thread.virtual = tail.startsWith("virtual") ? Boolean.TRUE : null;
        }
        return thread;
    }

    private void readThreadLine(String raw, int lineNumber, ThreadBuilder thread, DumpBuilder builder) {
        String line = raw.strip();
        if (line.startsWith("java.lang.Thread.State:")) {
            thread.state = stateFrom(line);
            thread.stateEvidence = textEvidence(lineNumber, raw);
        } else if (line.startsWith("at ") && line.length() > 3) {
            if (thread.stack.isEmpty()) thread.frameEvidence = textEvidence(lineNumber, raw);
            builder.addFrame(thread, line.substring(3));
        } else {
            readTextLock(line, raw, lineNumber, thread, builder);
        }
    }

    private void readTextLock(String line, String raw, int lineNumber, ThreadBuilder thread, DumpBuilder builder) {
        if (line.equals("Locked ownable synchronizers:")) {
            thread.ownableLocks = true;
        }
        Matcher lock = TEXT_LOCK.matcher(line);
        if (lock.matches()) {
            builder.addLock(thread, lock.group(1), lock.group(2), textEvidence(lineNumber, raw));
        } else if (thread.ownableLocks && line.startsWith("- <") && line.indexOf('>') > 3) {
            builder.addLock(thread, "owned synchronizer", line.substring(3, line.indexOf('>')), null);
        }
    }

    private static String stateFrom(String text) {
        Matcher state = STATE.matcher(text);
        return state.find() ? state.group() : null;
    }

    private void parseJson(JsonNode containers, DumpBuilder builder) {
        int containerIndex = 0;
        for (JsonNode container : containers) {
            String path = "/threadDump/threadContainers/" + containerIndex++ + "/threads/";
            int threadIndex = 0;
            for (JsonNode record : container.path("threads")) {
                builder.addThread(readJsonThread(record, path + threadIndex++, builder));
            }
        }
    }

    private ThreadBuilder readJsonThread(JsonNode record, String path, DumpBuilder builder) {
        ThreadBuilder thread = new ThreadBuilder(record.path("tid").asString(), record.path("name").asString());
        thread.excerpt.add(evidence(path + "/tid", thread.runtimeThreadId));
        thread.excerpt.add(evidence(path + "/name", thread.name));
        thread.state = optionalString(record.path("state"));
        if (thread.state != null) thread.stateEvidence = evidence(path + "/state", thread.state);
        JsonNode virtual = record.path("virtual");
        thread.virtual = virtual.isBoolean() ? virtual.asBoolean() : null;
        for (JsonNode frame : record.path("stack")) {
            if (thread.stack.isEmpty()) thread.frameEvidence = evidence(path + "/stack/0", frame.asString());
            builder.addFrame(thread, frame.asString());
        }
        readJsonLocks(record, path, thread, builder);
        return thread;
    }

    private void readJsonLocks(JsonNode record, String path, ThreadBuilder thread, DumpBuilder builder) {
        int ownerIndex = 0;
        for (JsonNode owner : record.path("monitorsOwned")) {
            String lockPath = path + "/monitorsOwned/" + ownerIndex++ + "/locks/";
            int lockIndex = 0;
            for (JsonNode lock : owner.path("locks")) {
                addJsonLock(lock, "locked", lockPath + lockIndex++, thread, builder);
            }
        }
        addJsonLock(record.at("/parkBlocker/object"), "parking to wait for", path + "/parkBlocker/object", thread, builder);
        addJsonLock(record.path("blockedOn"), "waiting to lock", path + "/blockedOn", thread, builder);
        JsonNode waitingOn = record.path("waitingOn");
        if (waitingOn.isString()) {
            addJsonLock(waitingOn, "waiting on", path + "/waitingOn", thread, builder);
        } else {
            addJsonLock(record.at("/monitorWait/object"), "waiting on", path + "/monitorWait/object", thread, builder);
        }
    }

    private void addJsonLock(JsonNode lock, String kind, String path, ThreadBuilder thread, DumpBuilder builder) {
        if (lock.isString()) {
            builder.addLock(thread, kind, lock.asString(), evidence(path, lock.asString()));
        }
    }

    private static String optionalString(JsonNode value) {
        return value.isString() ? value.asString() : null;
    }

    private static final class DumpBuilder {
        private final int part;
        private final List<ThreadDetails> threads = new ArrayList<>();
        private int entries;
        private String deadlockSummary;
        private final List<EvidenceLine> deadlockExcerpt = new ArrayList<>();

        private DumpBuilder(int part) {
            this.part = part;
        }

        private void addThread(ThreadBuilder thread) {
            if (thread == null) {
                return;
            }
            if (threads.size() >= MAX_THREADS_PER_DUMP) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "The dump exceeds the thread limit.");
            }
            String id = part + "-" + (threads.size() + 1);
            if (thread.stateEvidence != null) thread.excerpt.add(thread.stateEvidence);
            if (thread.frameEvidence != null) thread.excerpt.add(thread.frameEvidence);
            threads.add(new ThreadDetails(id, part, thread.runtimeThreadId, thread.name, thread.state,
                    thread.virtual, List.copyOf(thread.stack), List.copyOf(thread.locks), List.copyOf(thread.excerpt)));
        }

        private void addFrame(ThreadBuilder thread, String frame) {
            countEntry();
            thread.stack.add(frame);
        }

        private void addLock(ThreadBuilder thread, String kind, String object, EvidenceLine evidence) {
            countEntry();
            thread.locks.add(new Lock(kind, object, evidence));
        }

        private void countEntry() {
            if (++entries > MAX_ENTRIES_PER_DUMP) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
                        "The dump exceeds the stack and lock entry limit.");
            }
        }
    }

    private static final class ThreadBuilder {
        private final String runtimeThreadId;
        private final String name;
        private final List<String> stack = new ArrayList<>();
        private final List<Lock> locks = new ArrayList<>();
        private final List<EvidenceLine> excerpt = new ArrayList<>();
        private EvidenceLine stateEvidence;
        private EvidenceLine frameEvidence;
        private String state;
        private Boolean virtual;
        private boolean ownableLocks;

        private ThreadBuilder(String runtimeThreadId, String name) {
            this.runtimeThreadId = runtimeThreadId;
            this.name = name;
        }
    }
}
