package com.dumpythread.analyzer.parser;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.DetectedDump;
import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.Lock;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@Component
public class ThreadDumpParser {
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
                builder.deadlockSummary, dump.captureTime());
    }

    private void parseText(DetectedDump dump, DumpBuilder builder) {
        boolean hotspot = dump.format() == Format.HOTSPOT_THREAD_PRINT;
        ThreadBuilder current = null;
        for (Iterator<String> lines = dump.text().lines().iterator(); lines.hasNext();) {
            String line = lines.next();
            if (hotspot && line.startsWith("Found ") && line.endsWith("Java-level deadlock:")) {
                builder.addThread(current);
                readDeadlockSummary(lines, builder);
                return;
            }
            ThreadBuilder header = readHeader(line, hotspot);
            if (header != null) {
                builder.addThread(current);
                current = header;
            } else if (current != null && !line.isBlank()) {
                readThreadLine(line.strip(), current, builder);
            }
        }
        builder.addThread(current);
    }

    private void readDeadlockSummary(Iterator<String> lines, DumpBuilder builder) {
        while (lines.hasNext()) {
            String line = lines.next().strip();
            if (DEADLOCK_SUMMARY.matcher(line).matches()) {
                builder.deadlockSummary = line;
                return;
            }
        }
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

    private void readThreadLine(String line, ThreadBuilder thread, DumpBuilder builder) {
        if (line.startsWith("java.lang.Thread.State:")) {
            thread.state = stateFrom(line);
        } else if (line.startsWith("at ") && line.length() > 3) {
            builder.addFrame(thread, line.substring(3));
        } else {
            readTextLock(line, thread, builder);
        }
    }

    private void readTextLock(String line, ThreadBuilder thread, DumpBuilder builder) {
        if (line.equals("Locked ownable synchronizers:")) {
            thread.ownableLocks = true;
        }
        Matcher lock = TEXT_LOCK.matcher(line);
        if (lock.matches()) {
            builder.addLock(thread, lock.group(1), lock.group(2));
        } else if (thread.ownableLocks && line.startsWith("- <") && line.indexOf('>') > 3) {
            builder.addLock(thread, "owned synchronizer", line.substring(3, line.indexOf('>')));
        }
    }

    private static String stateFrom(String text) {
        Matcher state = STATE.matcher(text);
        return state.find() ? state.group() : null;
    }

    private void parseJson(JsonNode containers, DumpBuilder builder) {
        for (JsonNode container : containers) {
            for (JsonNode record : container.path("threads")) {
                builder.addThread(readJsonThread(record, builder));
            }
        }
    }

    private ThreadBuilder readJsonThread(JsonNode record, DumpBuilder builder) {
        ThreadBuilder thread = new ThreadBuilder(record.path("tid").asString(), record.path("name").asString());
        thread.state = optionalString(record.path("state"));
        JsonNode virtual = record.path("virtual");
        thread.virtual = virtual.isBoolean() ? virtual.asBoolean() : null;
        for (JsonNode frame : record.path("stack")) {
            builder.addFrame(thread, frame.asString());
        }
        readJsonLocks(record, thread, builder);
        return thread;
    }

    private void readJsonLocks(JsonNode record, ThreadBuilder thread, DumpBuilder builder) {
        for (JsonNode owner : record.path("monitorsOwned")) {
            for (JsonNode lock : owner.path("locks")) {
                addJsonLock(lock, "locked", thread, builder);
            }
        }
        addJsonLock(record.path("parkBlocker").path("object"), "parking to wait for", thread, builder);
        addJsonLock(record.path("blockedOn"), "waiting to lock", thread, builder);
        JsonNode waitingOn = record.path("waitingOn");
        addJsonLock(waitingOn.isString() ? waitingOn : record.path("monitorWait").path("object"),
                "waiting on", thread, builder);
    }

    private void addJsonLock(JsonNode lock, String kind, ThreadBuilder thread, DumpBuilder builder) {
        if (lock.isString()) {
            builder.addLock(thread, kind, lock.asString());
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
            threads.add(new ThreadDetails(id, part, thread.runtimeThreadId, thread.name, thread.state,
                    thread.virtual, List.copyOf(thread.stack), List.copyOf(thread.locks)));
        }

        private void addFrame(ThreadBuilder thread, String frame) {
            countEntry();
            thread.stack.add(frame);
        }

        private void addLock(ThreadBuilder thread, String kind, String object) {
            countEntry();
            thread.locks.add(new Lock(kind, object));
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
        private String state;
        private Boolean virtual;
        private boolean ownableLocks;

        private ThreadBuilder(String runtimeThreadId, String name) {
            this.runtimeThreadId = runtimeThreadId;
            this.name = name;
        }
    }
}
