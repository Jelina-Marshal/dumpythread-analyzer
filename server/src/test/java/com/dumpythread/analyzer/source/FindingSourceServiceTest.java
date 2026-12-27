package com.dumpythread.analyzer.source;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.dumpythread.analyzer.analysis.AnalysisReport;
import com.dumpythread.analyzer.ingest.ThreadDumpFormatDetector.Format;
import com.dumpythread.analyzer.model.DumpAnalysis;
import com.dumpythread.analyzer.model.DumpAnalysis.ThreadDetails;
import com.dumpythread.analyzer.source.FindingSourceService.RepositoryConnection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FindingSourceServiceTest {
    @Test
    void mapsOneStackAcrossRepositoriesAndSkipsAmbiguousFrames() {
        String serviceCommit = "a".repeat(40);
        String libraryCommit = "b".repeat(40);
        var service = new RepositoryConnection("example/service", serviceCommit, "app/java");
        var library = new RepositoryConnection("example/library", libraryCommit, "lib/java");
        RepositorySource sources = new RepositorySource() {
            @Override
            Optional<String> read(Selection selection, String path) {
                String name = path.substring(path.lastIndexOf('/') + 1).replace(".java", "");
                boolean found = "Shared".equals(name)
                        || (selection.repository().equals(service.repository()) && "app/java/example/Worker.java".equals(path))
                        || (selection.repository().equals(library.repository()) && "lib/java/example/Helper.java".equals(path));
                return found ? Optional.of("""
                        package example;
                        class %s {
                            void run() {
                                System.out.println("working");
                            }
                        }
                        """.formatted(name)) : Optional.empty();
            }
        };
        var thread = new ThreadDetails("1-1", 1, "21", "worker", "BLOCKED", false,
                List.of("example.Shared.run(Shared.java:4)", "example.Worker.run(Worker.java:4)",
                        "example.Helper.run(Helper.java:4)"), List.of(), List.of());
        var dump = new DumpAnalysis(1, Format.HOTSPOT_THREAD_PRINT, 0, List.of(thread), null, null, List.of());
        AnalysisReport report = AnalysisReport.create(UUID.randomUUID(), Instant.now().plusSeconds(60),
                List.of(dump), 0, List.of());

        var matches = new FindingSourceService(sources)
                .locate(report, report.findings().getFirst(), List.of(service, library)).matches();

        assertEquals(List.of(
                "https://github.com/example/service/blob/" + serviceCommit + "/app/java/example/Worker.java#L4",
                "https://github.com/example/library/blob/" + libraryCommit + "/lib/java/example/Helper.java#L4"
        ), matches.stream().map(FindingSourceService.SourceMatch::url).toList());
    }
}
