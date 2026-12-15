package com.dumpythread.analyzer.api;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.dumpythread.analyzer.analysis.AnalysisReport;
import com.dumpythread.analyzer.analysis.AnalysisReport.DumpReceipt;
import com.dumpythread.analyzer.analysis.AnalysisReport.Finding;
import com.dumpythread.analyzer.analysis.AnalysisReport.MonitorWait;
import com.dumpythread.analyzer.analysis.AnalysisReport.RecurringWait;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.Lock;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;

final class ReportCsvExport {
    private ReportCsvExport() {}

    static byte[] archive(AnalysisReport report) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            writeEntry(zip, "captures.csv", captures(report));
            writeEntry(zip, "threads.csv", threads(report));
            writeEntry(zip, "findings.csv", findings(report));
            writeEntry(zip, "recurring-waits.csv", recurringWaits(report));
            writeEntry(zip, "stack-frames.csv", stackFrames(report));
            writeEntry(zip, "locks.csv", locks(report));
            writeEntry(zip, "monitor-waits.csv", monitorWaits(report));
        }
        return bytes.toByteArray();
    }

    private static void writeEntry(ZipOutputStream zip, String name, String csv) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(csv.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String captures(AnalysisReport report) {
        StringBuilder csv = new StringBuilder("Dump,Capture Time,Format,Size Bytes,Thread Count,"
                + "Threads Missing State,Threads With Lock Records,Finding Count\r\n");
        for (DumpReceipt dump : report.receipts()) {
            appendFields(csv, dump.part(), dump.captureTime(), dump.format(), dump.sizeBytes(), dump.threadCount(),
                    dump.threadsMissingState(), dump.threadsWithLockRecords(), dump.findingCount());
        }
        return csv.toString();
    }

    static String threads(AnalysisReport report) {
        Map<String, MonitorWait> waits = new HashMap<>();
        for (Finding finding : report.findings()) {
            if ("BLOCKED_THREAD".equals(finding.kind()) && !finding.monitorWaits().isEmpty()) {
                waits.put(finding.threadId(), finding.monitorWaits().getFirst());
            }
        }

        StringBuilder csv = new StringBuilder("Dump,Capture Time,Report Thread ID,JVM Thread ID,Thread Name,State,Virtual,"
                + "Top Stack Frame,Blocked Monitor,Monitor Owner,Monitor Owner Report Thread ID\r\n");
        for (DumpAnalysis dump : report.dumps()) {
            for (ThreadDetails thread : dump.threads()) {
                csv.append(dump.part()).append(',');
                MonitorWait wait = waits.get(thread.threadId());
                appendFields(csv, dump.captureTime(), thread.threadId(), thread.runtimeThreadId(), thread.name(),
                        thread.state(), thread.virtual() == null ? null : thread.virtual().toString(),
                        thread.stack().isEmpty() ? null : thread.stack().getFirst(),
                        wait == null ? null : wait.monitor(),
                        wait == null ? null : wait.ownerName(),
                        wait == null ? null : wait.ownerThreadId());
            }
        }
        return csv.toString();
    }

    private static String findings(AnalysisReport report) {
        StringBuilder csv = new StringBuilder("Finding ID,Kind,Dump,Report Thread ID,Evidence\r\n");
        for (Finding finding : report.findings()) {
            appendFields(csv, finding.findingId(), finding.kind(), finding.part(), finding.threadId(), finding.evidence());
        }
        return csv.toString();
    }

    private static String recurringWaits(AnalysisReport report) {
        StringBuilder csv = new StringBuilder("Thread Name,Monitor,Top Stack Frame,Matching Captures,Analyzed Captures,Dump Numbers\r\n");
        for (RecurringWait wait : report.recurringWaits()) {
            String parts = wait.parts().stream().map(String::valueOf).collect(Collectors.joining(", "));
            appendFields(csv, wait.threadName(), wait.monitor(), wait.topFrame(), wait.parts().size(),
                    report.dumps().size(), parts);
        }
        return csv.toString();
    }

    private static String stackFrames(AnalysisReport report) {
        StringBuilder csv = new StringBuilder("Dump,Report Thread ID,Frame Number,Stack Frame\r\n");
        for (DumpAnalysis dump : report.dumps()) {
            for (ThreadDetails thread : dump.threads()) {
                for (int index = 0; index < thread.stack().size(); index++) {
                    appendFields(csv, dump.part(), thread.threadId(), index + 1, thread.stack().get(index));
                }
            }
        }
        return csv.toString();
    }

    private static String locks(AnalysisReport report) {
        StringBuilder csv = new StringBuilder("Dump,Report Thread ID,Lock or Wait Kind,Object\r\n");
        for (DumpAnalysis dump : report.dumps()) {
            for (ThreadDetails thread : dump.threads()) {
                for (Lock lock : thread.locks()) {
                    appendFields(csv, dump.part(), thread.threadId(), lock.kind(), lock.object());
                }
            }
        }
        return csv.toString();
    }

    private static String monitorWaits(AnalysisReport report) {
        StringBuilder csv = new StringBuilder("Finding ID,Dump,Waiter Report Thread ID,Waiter Name,Monitor,"
                + "Owner Report Thread ID,Owner Name,Owner Top Frame\r\n");
        for (Finding finding : report.findings()) {
            for (MonitorWait wait : finding.monitorWaits()) {
                appendFields(csv, finding.findingId(), finding.part(), wait.waiterThreadId(), wait.waiterName(),
                        wait.monitor(), wait.ownerThreadId(), wait.ownerName(), wait.ownerTopFrame());
            }
        }
        return csv.toString();
    }

    private static void appendFields(StringBuilder csv, Object... values) {
        for (int index = 0; index < values.length; index++) {
            if (index > 0) {
                csv.append(',');
            }
            if (values[index] instanceof Number number) {
                csv.append(number);
            } else if (values[index] != null) {
                String value = values[index].toString();
                csv.append('"');
                if (looksLikeFormula(value)) {
                    csv.append('\'');
                }
                csv.append(value.replace("\"", "\"\"")).append('"');
            }
        }
        csv.append("\r\n");
    }

    private static boolean looksLikeFormula(String value) {
        if (value.isEmpty()) {
            return false;
        }
        // Keep spreadsheet applications from interpreting dump text as a formula.
        String trimmed = value.stripLeading();
        return "\t\r\n".indexOf(value.charAt(0)) >= 0
                || (!trimmed.isEmpty() && "=+-@＝＋－＠".indexOf(trimmed.charAt(0)) >= 0);
    }
}
