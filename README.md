# DumpyThread Analyzer

DumpyThread turns JVM thread dumps into evidence you can inspect, export, or hand to Codex.

## Prerequisites

- JDK 25
- Maven
- Node.js 24 with npm

## Run locally

From the repository root:

```sh
sh run-local.sh
```

Open [http://127.0.0.1:8080](http://127.0.0.1:8080). The script builds Angular, packages it with Spring Boot, and starts one server for the UI and API. To restart the same build, run `java -jar server/target/dumpythread-analyzer.jar`. The packaged JAR only needs Java to run.

If port 8080 is busy, run `sh run-local.sh --server.port=8081` and open [http://127.0.0.1:8081](http://127.0.0.1:8081). You can pass the same option when starting the JAR directly.

Use the shell launcher on macOS, Linux, or Windows with WSL. On native Windows, run these commands from PowerShell in the repository root:

```powershell
npm.cmd --prefix client ci
npm.cmd --prefix client run build
mvn.cmd -f server/pom.xml clean package
java -jar server/target/dumpythread-analyzer.jar
```

## What you can do

- **Start with the ? icon** in the top-right header. The guided tour highlights the controls on the upload and report pages. Choose **Try Sample Analysis** to explore a deadlock and a recurring monitor wait without uploading files or connecting a repository.
- **Compare captures.** Upload up to four JVM thread dumps per analysis, including HotSpot `Thread.print` and `jcmd Thread.dump_to_file` text or JSON. Add follow-up dumps to the same report. Duplicate dump files within a report are skipped.
- **Trace contention and deadlocks.** See JVM-reported deadlocks, detected monitor cycles, and blocked threads. Recurring waits show where the thread was blocked and who owned the monitor in each capture when that evidence is available.
- **Verify findings against the dump.** Expand **View dump evidence** to see selected excerpts labeled by capture and by text line number or JSON field path. The generated prompts include these excerpts.
- **Inspect threads.** Search findings, filter threads by name or state, and expand thread records to see stack frames, locks, and waits. Capture details show how much evidence each dump contains.
- **View deployed source.** Connect up to four public GitHub repositories, each with its own exact commit and Java source root. Matched excerpts link to the pinned revision. Frames that match multiple connections are skipped.
- **Copy investigation prompts.** Preview, edit, and copy a prompt for one finding, or combine selected findings and recurring waits. Prompts include captured evidence and matching source when available. Repository connections are optional.
- **Export or extend a report.** Download full JSON, a thread CSV, or a ZIP of related CSV tables. Extend an available report by 30 minutes when you need more time.

## Security and privacy

- **Local by default.** The API binds to loopback with no login. Keep it local. Shared deployments need authentication, per-analysis access checks, upload throttling, and isolated workers.
- **Bounded inputs and retention.** Uploads are validated by content, capped at 4 MiB per file and 17 MiB per request, and rejected across origins. Parsing also limits thread counts, stack and lock entries, and text-line length. Parsed reports live in memory, expire after 30 minutes by default, and are capped at eight. The app does not retain raw dump bytes as part of a report.
- **Read-only source lookup.** Source requests fetch bounded files from GitHub at a pinned commit, with timeouts and redirects disabled. The app sends GitHub the source path, never the dump, and does not store fetched files after lookup.
- **Control what leaves your machine.** Prompt previews are editable and the app does not send them to an AI provider. Review prompts and exports for secrets before sharing. Report, source, and export responses use `Cache-Control: no-store`, and CSV exports guard against spreadsheet formula injection.

## Tests

```sh
# JUnit and MockMvc server tests
mvn -f server/pom.xml test

# Angular production build
npm --prefix client run build

# Browser smoke tests with the app running on port 8080
DTA_TEST_URL=http://127.0.0.1:8080 DTA_TEST_BROWSER="/absolute/path/to/chromium" npm --prefix client run test:layout

# Reproduce the lock-contention test and capture fresh before and after dumps
sh evidence/lock-contention/reproduce.sh
```

The browser smoke test covers report controls, prompts, pagination, keyboard focus, and responsive layout.

For frontend hot reload, run `mvn -f server/pom.xml spring-boot:run` and `npm --prefix client start` separately after installing client dependencies. The Angular dev server at [http://localhost:4200](http://localhost:4200) proxies API requests to Spring Boot.

See the [lock-contention evidence pack](evidence/lock-contention/README.md) for the JVM captures, generated prompt, fix, and before-and-after results.

## Project files

![DumpyThread Analyzer architecture diagram](docs/dumpythread-architecture.png)

- [`server/`](server/) contains the Spring Boot API and analyzer.
- [`client/`](client/) contains the Angular UI.
- [AGENTS.md](AGENTS.md) records project decisions and the API contract. [ANALYSIS_CASES.md](ANALYSIS_CASES.md) tracks diagnostic and format cases.

## Copyright

All rights reserved. See the [copyright notice](COPYRIGHT.md) for scope and third-party materials.

For permission requests, [contact me on LinkedIn](https://www.linkedin.com/in/jenisha-t-339b1b242).
