package com.dumpythread.analyzer.analysis;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.dumpythread.analyzer.analysis.AnalysisReport.MonitorWait;
import com.dumpythread.analyzer.model.DumpAnalysis.Lock;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;

final class MonitorWaitGraph {
    private static final Pattern MONITOR_ID = Pattern.compile("0x[0-9a-fA-F]+|[^\\s<>@]+@[0-9a-fA-F]+");
    private final Map<String, MonitorWait> waits = new LinkedHashMap<>();

    MonitorWaitGraph(List<ThreadDetails> threads) {
        Map<String, ThreadDetails> owners = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (ThreadDetails thread : threads) {
            Set<String> unheld = new HashSet<>();
            for (Lock lock : thread.locks()) {
                if (isAcquisition(lock) || "waiting on".equals(lock.kind())) {
                    unheld.add(lock.object());
                }
            }
            for (Lock lock : thread.locks()) {
                if ("locked".equals(lock.kind()) && !unheld.contains(lock.object())) {
                    ThreadDetails previous = owners.putIfAbsent(lock.object(), thread);
                    if (previous != null && previous != thread) {
                        ambiguous.add(lock.object());
                    }
                }
            }
        }
        for (ThreadDetails thread : threads) {
            if (!"BLOCKED".equals(thread.state())) {
                continue;
            }
            List<String> monitors = thread.locks().stream().filter(MonitorWaitGraph::isAcquisition)
                    .map(Lock::object).distinct().limit(2).toList();
            if (monitors.size() != 1) {
                continue;
            }
            String monitor = monitors.getFirst();
            if (!MONITOR_ID.matcher(monitor).matches()) {
                continue;
            }
            ThreadDetails owner = ambiguous.contains(monitor) ? null : owners.get(monitor);
            waits.put(thread.threadId(), new MonitorWait(thread.threadId(), thread.name(), monitor,
                    owner == null ? null : owner.threadId(), owner == null ? null : owner.name(),
                    owner == null || owner.stack().isEmpty() ? null : owner.stack().getFirst()));
        }
    }

    MonitorWait waitFor(String threadId) {
        return waits.get(threadId);
    }

    List<List<MonitorWait>> cycles() {
        List<List<MonitorWait>> cycles = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (String start : waits.keySet()) {
            List<MonitorWait> path = new ArrayList<>();
            Map<String, Integer> positions = new HashMap<>();
            String current = start;
            MonitorWait wait;
            while ((wait = waits.get(current)) != null && visited.add(current)) {
                positions.put(current, path.size());
                path.add(wait);
                current = wait.ownerThreadId();
            }
            Integer cycleStart = positions.get(current);
            if (cycleStart != null) {
                cycles.add(List.copyOf(path.subList(cycleStart, path.size())));
            }
        }
        return cycles;
    }

    private static boolean isAcquisition(Lock lock) {
        return "waiting to lock".equals(lock.kind()) || "waiting to re-lock in wait()".equals(lock.kind());
    }
}
