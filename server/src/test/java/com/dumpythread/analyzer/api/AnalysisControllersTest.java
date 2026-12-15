package com.dumpythread.analyzer.api;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.dumpythread.analyzer.analysis.AnalysisReportStore;
import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector;
import com.dumpythread.analyzer.parser.ThreadDumpParser;
import com.dumpythread.analyzer.recommendations.FindingSuggestionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AnalysisControllersTest {
    private static final String PATH = "/api/analyses";
    private static final String DUMP_HEADER = "Full thread dump OpenJDK 64-Bit Server VM (test capture):\n\n";
    private static final String THREADS = DUMP_HEADER + """
            "worker-blocked" #21 prio=5
               java.lang.Thread.State: BLOCKED (on object monitor)
                    at example.Worker.run(Worker.java:12)

            "worker-runnable" #22 prio=5
               java.lang.Thread.State: RUNNABLE

            "worker-waiting" #23 prio=5
               java.lang.Thread.State: WAITING (parking)

            "scheduler" #24 prio=5
               java.lang.Thread.State: RUNNABLE
            """;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        AnalysisReportStore reports = new AnalysisReportStore(Duration.ofMinutes(30));
        mvc = MockMvcBuilders.standaloneSetup(
                new AnalysisUploadController(new ThreadDumpFormatDetector(JsonMapper.builder().build()),
                        new ThreadDumpParser(), reports),
                new AnalysisReadController(reports, new FindingSuggestionService()))
                .build();
    }

    @Test
    void skipsIdenticalBytesWithinOneUploadAndKeepsOriginalPartNumbers() throws Exception {
        String location = mvc.perform(multipart(PATH)
                        .file(dump("capture.txt", THREADS))
                        .file(dump("copy.txt", THREADS))
                        .file(dump("capture.txt", THREADS + "\n")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicatesSkipped").value(1))
                .andExpect(jsonPath("$.dumps.length()").value(2))
                .andExpect(jsonPath("$.dumps[0].part").value(1))
                .andExpect(jsonPath("$.dumps[1].part").value(3))
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicatesSkipped").value(1))
                .andExpect(jsonPath("$.threadCount").value(8))
                .andExpect(jsonPath("$.findings.length()").value(2))
                .andExpect(jsonPath("$.findings[1].findingId").value("blocked-3-1"));
    }

    @Test
    void extendsTheStoredExpiryByThirtyMinutes() throws Exception {
        String location = upload(THREADS);
        JsonMapper json = JsonMapper.builder().build();
        String original = mvc.perform(get(location)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        Instant expiresAt = Instant.parse(json.readTree(original).path("expiresAt").asString());

        String updated = mvc.perform(post(location + "/extend-expiry")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String updatedExpiry = json.readTree(updated).path("expiresAt").asString();
        assertEquals(expiresAt.plus(Duration.ofMinutes(30)), Instant.parse(updatedExpiry));

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresAt").value(updatedExpiry))
                .andExpect(jsonPath("$.threadCount").value(4));
    }

    @Test
    void cannotExtendAnUnavailableReport() throws Exception {
        mvc.perform(post(PATH + "/" + UUID.randomUUID() + "/extend-expiry")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void appendsDumpsToTheSameReportAndSkipsFilesAlreadyAnalyzed() throws Exception {
        String capture = DUMP_HEADER + """
                "worker" #21 prio=5
                   java.lang.Thread.State: BLOCKED (on object monitor)
                        at example.Worker.run(Worker.java:12)
                        - waiting to lock <0x42>
                """;
        String location = upload(capture);
        String original = mvc.perform(get(location)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String expiry = JsonMapper.builder().build().readTree(original).path("expiresAt").asString();

        mvc.perform(multipart(location + "/dumps")
                        .file(dump("copy.txt", capture))
                        .file(dump("follow-up.txt", capture + "\n")))
                .andExpect(status().isOk())
                .andExpect(header().string("Location", location))
                .andExpect(jsonPath("$.duplicatesSkipped").value(1))
                .andExpect(jsonPath("$.dumps[0].part").value(1))
                .andExpect(jsonPath("$.dumps[1].part").value(3));

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresAt").value(expiry))
                .andExpect(jsonPath("$.threadCount").value(2))
                .andExpect(jsonPath("$.recurringWaits[0].parts.length()").value(2));
    }

    @Test
    void leavesTheReportUnchangedIfTheNewBatchIsInvalidOrWouldExceedCapacity() throws Exception {
        String location = upload(THREADS);

        mvc.perform(multipart(location + "/dumps")
                        .file(dump("valid.txt", THREADS + "\n"))
                        .file(dump("invalid.txt", "")))
                .andExpect(status().isBadRequest());

        mvc.perform(multipart(location + "/dumps")
                        .file(dump("one.txt", THREADS + "\n"))
                        .file(dump("two.txt", THREADS + "\n\n"))
                        .file(dump("three.txt", THREADS + "\n\n\n"))
                        .file(dump("four.txt", THREADS + "\n\n\n\n")))
                .andExpect(status().isBadRequest());

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dumps.length()").value(1))
                .andExpect(jsonPath("$.duplicatesSkipped").value(0))
                .andExpect(jsonPath("$.threadCount").value(4));
    }

    @Test
    void allowsTheSameDumpInSeparateAnalyses() throws Exception {
        assertNotEquals(upload(THREADS), upload(THREADS));
    }

    @Test
    void filtersByNameAndAnySelectedStateBeforePaginating() throws Exception {
        String path = upload(THREADS) + "/threads";

        mvc.perform(get(path).param("size", "1").param("name", " WORKER ")
                        .param("state", "blocked, RUNNABLE").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].name").value("worker-runnable"));
    }

    @Test
    void returnsAnEmptyPageWhenNoThreadsMatchOrThePageIsPastTheEnd() throws Exception {
        String path = upload(THREADS) + "/threads";

        mvc.perform(get(path).param("name", "missing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.items").isEmpty());

        mvc.perform(get(path).param("size", "2").param("page", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void rejectsInvalidPagination() throws Exception {
        String path = upload(THREADS) + "/threads";

        mvc.perform(get(path).param("page", "-1")).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("size", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(path).param("size", "101")).andExpect(status().isBadRequest());
    }

    @Test
    void identifiesAMonitorCycleAndExposesTheOwnersCapturedFrame() throws Exception {
        String location = upload(DUMP_HEADER + """
                "worker-a" #21 prio=5
                   java.lang.Thread.State: BLOCKED (on object monitor)
                        at example.Worker.first(Worker.java:12)
                        - waiting to lock <0x2>
                        - locked <0x1>

                "worker-b" #22 prio=5
                   java.lang.Thread.State: BLOCKED (on object monitor)
                        at example.Worker.second(Worker.java:24)
                        - waiting to lock <0x1>
                        - locked <0x2>
                """);

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.findings.length()").value(3))
                .andExpect(jsonPath("$.findings[0].kind").value("MONITOR_DEADLOCK"))
                .andExpect(jsonPath("$.findings[0].monitorWaits.length()").value(2))
                .andExpect(jsonPath("$.findings[1].monitorWaits[0].ownerThreadId").value("1-2"))
                .andExpect(jsonPath("$.findings[1].monitorWaits[0].ownerTopFrame")
                        .value("example.Worker.second(Worker.java:24)"));

        mvc.perform(get(location + "/findings/monitor-deadlock-1-1/suggestion"))
                .andExpect(status().isOk());
    }

    @Test
    void prioritizesLaterDeadlocksAndCountsOnlyDistinctMatchingCaptures() throws Exception {
        String capture = DUMP_HEADER + """
                "worker" #21 prio=5
                   java.lang.Thread.State: BLOCKED (on object monitor)
                        at example.Worker.run(Worker.java:12)
                        - waiting to lock <0x42>
                """;
        String withDeadlock = capture + """

                Found one Java-level deadlock:
                Found 1 deadlock.
                """;
        String location = mvc.perform(multipart(PATH)
                        .file(dump("first.txt", capture))
                        .file(dump("duplicate.txt", capture))
                        .file(dump("different-frame.txt", capture.replace("Worker.java:12", "Worker.java:13")))
                        .file(dump("latest.txt", withDeadlock)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.duplicatesSkipped").value(1))
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dumps.length()").value(3))
                .andExpect(jsonPath("$.findings[0].kind").value("JVM_REPORTED_DEADLOCK"))
                .andExpect(jsonPath("$.findings[0].part").value(4))
                .andExpect(jsonPath("$.recurringWaits.length()").value(1))
                .andExpect(jsonPath("$.recurringWaits[0].threadName").value("worker"))
                .andExpect(jsonPath("$.recurringWaits[0].monitor").value("0x42"))
                .andExpect(jsonPath("$.recurringWaits[0].parts.length()").value(2))
                .andExpect(jsonPath("$.recurringWaits[0].parts[0]").value(1))
                .andExpect(jsonPath("$.recurringWaits[0].parts[1]").value(4));
    }

    @Test
    void leavesTheOwnerUnknownWhenRecordsConflictOrShowAnObjectWait() throws Exception {
        String location = upload(DUMP_HEADER + """
                "worker" #21 prio=5
                   java.lang.Thread.State: BLOCKED (on object monitor)
                        - waiting to lock <0x1>

                "possible-owner-a" #22 prio=5
                   java.lang.Thread.State: RUNNABLE
                        - locked <0x1>

                "possible-owner-b" #23 prio=5
                   java.lang.Thread.State: RUNNABLE
                        - locked <0x1>

                "blocked-on-released-monitor" #24 prio=5
                   java.lang.Thread.State: BLOCKED (on object monitor)
                        - waiting to lock <0x2>

                "object-waiter" #25 prio=5
                   java.lang.Thread.State: WAITING (on object monitor)
                        - waiting on <0x2>
                        - locked <0x2>
                """);

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.findings.length()").value(2))
                .andExpect(jsonPath("$.findings[0].monitorWaits[0].monitor").value("0x1"))
                .andExpect(jsonPath("$.findings[0].monitorWaits[0].ownerThreadId").doesNotExist())
                .andExpect(jsonPath("$.findings[1].monitorWaits[0].monitor").value("0x2"))
                .andExpect(jsonPath("$.findings[1].monitorWaits[0].ownerThreadId").doesNotExist());
    }

    @Test
    void reportsCaptureTimeAndEvidenceCoveragePerDump() throws Exception {
        String location = mvc.perform(multipart(PATH)
                        .file(dump("hotspot.txt", "2026-12-15 09:30:00\n" + THREADS))
                        .file(dump("jcmd.txt", """
                                42
                                2026-12-15T04:00:01Z
                                25

                                #21 "worker" BLOCKED
                                    at example.Worker.run(Worker.java:12)
                                    - waiting to lock <0x42>
                                """))
                        .file(dump("jcmd.json", """
                                {"threadDump":{"time":"2026-12-15T04:00:02Z","threadContainers":[
                                  {"threads":[{"tid":21,"name":"worker","stack":[]}]}
                                ]}}
                                """)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dumps[0].captureTime").value("2026-12-15 09:30:00"))
                .andExpect(jsonPath("$.dumps[0].threadCount").value(4))
                .andExpect(jsonPath("$.dumps[0].findingCount").value(1))
                .andExpect(jsonPath("$.dumps[1].captureTime").value("2026-12-15T04:00:01Z"))
                .andExpect(jsonPath("$.dumps[1].threadsWithLockRecords").value(1))
                .andExpect(jsonPath("$.dumps[2].captureTime").value("2026-12-15T04:00:02Z"))
                .andExpect(jsonPath("$.dumps[2].threadsMissingState").value(1))
                .andExpect(jsonPath("$.dumps[2].threadsWithLockRecords").value(0));
    }

    @Test
    void returnsACompleteReportForAValidDumpWithNoFindings() throws Exception {
        String location = upload(DUMP_HEADER + """
                "worker" #21 prio=5
                   java.lang.Thread.State: RUNNABLE
                """);

        mvc.perform(get(location))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETE"))
                .andExpect(jsonPath("$.threadCount").value(1))
                .andExpect(jsonPath("$.dumps[0].captureTime").doesNotExist())
                .andExpect(jsonPath("$.dumps[0].findingCount").value(0))
                .andExpect(jsonPath("$.findings").isEmpty());
    }

    private String upload(String contents) throws Exception {
        return mvc.perform(multipart(PATH).file(dump("capture.txt", contents)))
                .andExpect(status().isOk())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.duplicatesSkipped").value(0))
                .andReturn().getResponse().getHeader("Location");
    }

    private static MockMultipartFile dump(String filename, String contents) {
        return new MockMultipartFile("dumps", filename, "text/plain", contents.getBytes(StandardCharsets.UTF_8));
    }
}
