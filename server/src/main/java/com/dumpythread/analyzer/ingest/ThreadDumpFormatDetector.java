package com.dumpythread.analyzer.ingest;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Iterator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.json.JsonMapper;

@Component
public class ThreadDumpFormatDetector {
    private static final int MAX_TEXT_LINE_LENGTH = 8192;
    private static final Pattern HOTSPOT_HEADER = Pattern.compile("^Full thread dump ", Pattern.MULTILINE);
    private static final Pattern HOTSPOT_CAPTURE_TIME = Pattern.compile(
            "^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2})\\RFull thread dump ", Pattern.MULTILINE);
    private static final Pattern HOTSPOT_THREAD = Pattern.compile(
            "^\"[^\\r\\n]*\"[ \\t]+(?:#\\d+\\b|[^\\r\\n]*\\btid=0x)", Pattern.MULTILINE);
    private static final Pattern JCMD_PLAIN_PREAMBLE = Pattern.compile(
            "\\A\\d+\\R(\\d{4}-\\d{2}-\\d{2}T[^\\r\\n]+)\\R[^\\r\\n]+\\R");
    private static final Pattern JCMD_PLAIN_THREAD = Pattern.compile(
            "^#\\d+[ \\t]+\"[^\\r\\n]*\"", Pattern.MULTILINE);

    private final ObjectReader jsonReader;

    public ThreadDumpFormatDetector(JsonMapper jsonMapper) {
        this.jsonReader = jsonMapper.reader().with(
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    public DetectedDump detect(byte[] input) {
        rejectUnsupportedBinaryFormats(input);

        String text = decodeUtf8(input);
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1);
        }
        if (text.isBlank()) {
            throw invalid("The dump is empty.");
        }

        String leadingTrimmed = text.stripLeading();
        if (leadingTrimmed.startsWith("{") || leadingTrimmed.startsWith("[")) {
            return detectJson(leadingTrimmed);
        }
        validateTextLineLengths(text);
        if (HOTSPOT_HEADER.matcher(text).find()) {
            if (HOTSPOT_THREAD.matcher(text).find()) {
                return new DetectedDump(Format.HOTSPOT_THREAD_PRINT, text, null, hotspotCaptureTime(text));
            }
            throw invalid("The HotSpot header is present, but no thread records were found.");
        }
        Matcher preamble = JCMD_PLAIN_PREAMBLE.matcher(text);
        if (preamble.find()) {
            if (JCMD_PLAIN_THREAD.matcher(text).find()) {
                return new DetectedDump(Format.JCMD_THREAD_DUMP_TEXT, text, null, instantCaptureTime(preamble.group(1)));
            }
            throw invalid("The jcmd text header is present, but no thread records were found.");
        }
        throw unsupported("Expected HotSpot Thread.print or jcmd Thread.dump_to_file output.");
    }

    private static void validateTextLineLengths(String text) {
        for (Iterator<String> lines = text.lines().iterator(); lines.hasNext();) {
            if (lines.next().length() > MAX_TEXT_LINE_LENGTH) {
                throw invalid("The dump exceeds the maximum text line length of " + MAX_TEXT_LINE_LENGTH + ".");
            }
        }
    }

    private DetectedDump detectJson(String text) {
        JsonNode root = readJson(text);
        if (!root.isObject() || !root.has("threadDump")) {
            throw unsupported("The JSON does not contain a jcmd thread dump.");
        }

        JsonNode dump = root.path("threadDump");
        JsonNode containers = dump.path("threadContainers");
        if (!containers.isArray()) {
            throw invalid("The jcmd JSON dump is missing its thread containers.");
        }
        boolean foundThread = false;
        for (JsonNode container : containers) {
            JsonNode threads = container.path("threads");
            if (!threads.isArray()) {
                throw invalid("A thread container is missing its thread array.");
            }
            for (JsonNode thread : threads) {
                validateThread(thread);
                foundThread = true;
            }
        }
        if (!foundThread) {
            throw invalid("The JSON dump contains no thread records.");
        }
        JsonNode time = dump.path("time");
        return new DetectedDump(Format.JCMD_THREAD_DUMP_JSON, null, containers,
                time.isString() ? instantCaptureTime(time.asString()) : null);
    }

    private static String hotspotCaptureTime(String text) {
        Matcher match = HOTSPOT_CAPTURE_TIME.matcher(text);
        if (!match.find()) {
            return null;
        }
        try {
            String time = match.group(1);
            LocalDateTime.parse(time.replace(' ', 'T'));
            return time;
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private static String instantCaptureTime(String text) {
        try {
            return Instant.parse(text).toString();
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    private JsonNode readJson(String text) {
        try {
            return jsonReader.readTree(text);
        } catch (JacksonException ex) {
            throw invalid("The JSON dump is malformed or exceeds parser limits.");
        }
    }

    private static void validateThread(JsonNode thread) {
        JsonNode tid = thread.path("tid");
        JsonNode stack = thread.path("stack");
        if (!(tid.isIntegralNumber() || tid.isString() && !tid.asString().isBlank())
                || !thread.path("name").isString() || !stack.isArray()) {
            throw invalid("The JSON dump contains an incomplete thread record.");
        }
        for (JsonNode frame : stack) {
            if (!frame.isString()) {
                throw invalid("The JSON dump contains an invalid stack frame.");
            }
        }
    }

    private static String decodeUtf8(byte[] input) {
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(input)).toString();
            if (text.indexOf(0) >= 0) {
                throw unsupported("The upload contains binary data. Upload a UTF-8 JVM thread dump.");
            }
            return text;
        } catch (CharacterCodingException ex) {
            throw unsupported("The upload is not valid UTF-8. Upload a UTF-8 JVM thread dump.");
        }
    }

    private static void rejectUnsupportedBinaryFormats(byte[] input) {
        if (startsWith(input, "PK\u0003\u0004") || startsWith(input, "PK\u0005\u0006")
                || startsWith(input, "PK\u0007\u0008") || startsWith(input, "\u001f\u008b")) {
            throw unsupported("Compressed uploads are unsupported. Extract the thread dump first.");
        }
        if (startsWith(input, "JAVA PROFILE")) {
            throw unsupported("This is an HPROF heap dump. Upload a JVM thread dump.");
        }
        if (startsWith(input, "\u007fELF") || startsWith(input, "MDMP")) {
            throw unsupported("This is a native binary dump. Upload a JVM thread dump.");
        }
    }

    private static boolean startsWith(byte[] input, String signature) {
        byte[] prefix = signature.getBytes(StandardCharsets.ISO_8859_1);
        return input.length >= prefix.length && Arrays.equals(input, 0, prefix.length, prefix, 0, prefix.length);
    }

    private static ResponseStatusException invalid(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }

    private static ResponseStatusException unsupported(String detail) {
        return new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, detail);
    }

    public record DetectedDump(Format format, String text, JsonNode containers, String captureTime) {}

    public enum Format {
        HOTSPOT_THREAD_PRINT,
        JCMD_THREAD_DUMP_TEXT,
        JCMD_THREAD_DUMP_JSON
    }
}
