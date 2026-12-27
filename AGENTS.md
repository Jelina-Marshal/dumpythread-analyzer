# DumpyThread Analyzer

## Working agreements

- Keep replies short, precise, and in bullets unless asked for more detail.
- Keep `server/` for the Spring Boot application and `client/` for the Angular application.
- Update this file when project decisions, API plans, or milestone status change. Track individual diagnostic and format cases in [ANALYSIS_CASES.md](ANALYSIS_CASES.md).
- For design-only requests, record decisions when asked and leave application code untouched.
- Keep each commit focused on one purpose. Split unrelated changes into separate commits, even when they are ready at the same time.
- Prefix each commit subject with the tag that best describes the change: `Bug -` for fixes, `Enhancement -` for improvements to existing behavior, `Feature -` for new capabilities, `UI -` for interface changes, or `Test -` for test changes.
- Write a concise, meaningful subject in the imperative mood for every commit. Name the specific change, and add a body when the reason needs context.

- Keep endpoint methods short. Extract focused helper methods or classes for validation and parsing. Group related constants by module and keep file-size and server limits in configuration.

## Progress

- [x] Create the `server/` and `client/` directory skeleton. Pushed commit `5a3726c` to `origin/dev`.
- [x] Configure Spring Boot 4.0.6 with Java 25 and Maven, and Angular 21.2 with npm. Both builds passed.
- [x] Package the Angular UI and API in one Spring Boot JAR for local use. Start it with `sh run-local.sh`.
- [x] Implement the four read APIs for a report, its threads, a thread detail, and finding-specific guidance.
- [x] Build the Angular upload and report screens, including thread filters, editable finding prompts, and a combined prompt for selected findings. Users can select all matching findings across report pages and include recurring monitor waits in combined prompts. Prompt generation uses the existing analysis APIs and requires no repository connection.
- [x] Add a sample analysis to the upload screen using two synthetic captures that demonstrate a monitor deadlock and a recurring wait.
- [x] Add a sidebar for new and sample analyses, a JVM thread dump guide, and appearance settings. The theme defaults to the system setting and the browser remembers the user's selection.
- [x] Record a reproducible [lock-contention demo](evidence/lock-contention/README.md) with before and after JVM captures, the generated Codex prompt, and regression results.
- [x] Document reserved rights in [COPYRIGHT.md](COPYRIGHT.md). Third-party materials retain their own licenses.
- [x] Add read-only source suggestions for the bundled sample and up to four public GitHub connections per analysis, each with a deployed commit and Java source root. Private repository connections and GitHub write actions are pending.
- [x] Add a multicolored thread background to the upload screen that responds to mouse hover and stays static on touch devices and with reduced motion enabled.
- [x] Add synchronous multipart upload validation and JVM dump format detection. The POST parses and summarizes synchronously. Background processing and optional source uploads are pending.
- [ ] Add authentication, per-analysis ownership checks, and upload throttling and worker isolation before any shared deployment. The current upload API defaults to loopback with no login.
- [ ] Add opt-in, per-project analysis history after the processing-only release. Store report summaries, normalized stack signatures, build versions, incident notes, and confirmed resolutions. Surface similar past incidents as context for new analyses and verify that recurring issues match across builds while distinct issues remain distinguishable. Enforce project-level access and retention. Keep raw dumps and source temporary by default. Choose PostgreSQL or MySQL based on the queries and deployment environment.

## Current upload contract

- Send one to four files as repeated multipart fields named `dumps` to `POST /api/analyses`. The limits are 4 MiB per file and 17 MiB per request.
- A successful upload returns HTTP 200 with an `analysisId`, report URL in the `Location` header, and each file's part number, detected format, and size. If any file fails validation or parsing, the whole request fails.
- Within one upload, byte-for-byte duplicates are skipped after the first occurrence. Receipts retain the original part numbers, and both the upload receipt and report summary include `duplicatesSkipped`. A new upload can analyze the same file again.
- Add dumps to an available analysis with `POST /api/analyses/{analysisId}/dumps`. The report keeps its ID, expiry, and existing part numbers. It accepts up to four unique dumps total and uses SHA-256 fingerprints to skip matches with earlier uploads without retaining their raw bytes.
- Each dump receipt includes the capture time when present, thread and finding counts, the number of threads missing state, and the number with recorded locks or waits.
- Results live in memory for up to 30 minutes by default. Set `dumpythread.reports.retention` to change the expiry. The server retains up to eight reports and evicts the oldest when full. Expired or evicted IDs return HTTP 404. Each dump is limited to 2,500 threads and 25,000 combined stack and lock entries. Text dump lines are limited to 8,192 UTF-16 code units.
- `POST /api/analyses/{analysisId}/extend-expiry` with an empty JSON object adds 30 minutes to the current expiry of an available report and returns the updated `expiresAt`.
- The analyzer reports captured BLOCKED states, links unambiguous monitor acquisition waits to captured owners within each dump, and reports explicit JVM deadlocks or monitor cycles supported by the captured ownership data. Suggestions provide guidance based on the finding. Verified source-line fixes are pending source matching.
- The report prioritizes deadlocks and highlights recurring monitor waits across distinct captures with matching thread identity, monitor address, and top stack frame. Each recurring wait shows the waiting frame and captured lock owner per matching dump when available. Compare dumps from the same JVM when interpreting these matches.
- Findings and recurring waits include bounded dump excerpts with capture numbers and original text line numbers or JSON field paths. The report and generated prompts expose these excerpts without retaining full dump files.
- `GET /api/analyses/{analysisId}/export` downloads JSON with the report summary and the parsed captures, including full thread stacks and recorded locks and waits.
- `GET /api/analyses/{analysisId}/export/threads` downloads a CSV with one row per captured thread, including its state, top stack frame, and any linked blocked monitor and owner.
- `GET /api/analyses/{analysisId}/export/csv` downloads a ZIP with separate CSV files for captures, threads, findings, recurring waits, stack frames, locks, and monitor ownership evidence.
- `GET /api/analyses/{analysisId}/findings/{findingId}/source` checks captured Java frames against the bundled sample or a public GitHub repository at a supplied commit and source root. It returns matching excerpts and investigation suggestions. POST to the same route with an array of repository connections to match across repositories. Frames with multiple matching connections are skipped. Source lookups do not retain source files after the request.

## Proposed server APIs

| Endpoint | Purpose |
| --- | --- |
| `POST /api/analyses` | Accept one or more thread dumps and optional source from the deployed build. Queue analysis and return an `analysisId`. |
| `GET /api/analyses/{analysisId}` | Return status and, when complete, the summary, findings, evidence, and diagnostic gaps. |
| `GET /api/analyses/{analysisId}/threads` | List threads with pagination, a case-insensitive name search, and a comma-separated `state` filter. Pass `revealThreadId` to return the page containing an exact thread ID. |
| `GET /api/analyses/{analysisId}/threads/{threadId}` | Show the full stack trace and any captured lock ownership or waits. |
| `GET /api/analyses/{analysisId}/findings/{findingId}/suggestion` | Return an evidence-backed suggestion with class, method, and line when they map to the deployed source. Describe missing evidence where relevant. |
