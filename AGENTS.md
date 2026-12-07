# DumpyThread Analyzer

## Working agreements

- Keep replies short, precise, and in bullets unless asked for more detail.
- Keep `server/` for the Spring Boot application and `client/` for the Angular application.
- Update this file when project decisions, API plans, or milestone status change. Track individual diagnostic and format cases in [ANALYSIS_CASES.md](ANALYSIS_CASES.md).
- For design-only requests, record decisions when asked and leave application code untouched.
- Keep each commit focused on one purpose. Split unrelated changes into separate commits, even when they are ready at the same time.
- Write a concise, meaningful subject in the imperative mood for every commit. Name the specific change, and add a body when the reason needs context.

- Keep endpoint methods short. Extract focused helper methods or classes for validation and parsing. Group related constants by module and keep file-size and server limits in configuration.

## Progress

- [x] Create the `server/` and `client/` directory skeleton. Pushed commit `5a3726c` to `origin/dev`.
- [x] Configure Spring Boot 4.0.6 with Java 25 and Maven, and Angular 21.2 with npm. Both builds passed. Configuration is currently local and uncommitted.
- [ ] Implement and verify the proposed server APIs.
- [x] Add synchronous multipart upload validation and JVM dump format detection. The POST returns a validation receipt. Queued analysis and optional source uploads are pending.
- [ ] Add authentication, per-analysis ownership checks, and upload throttling and worker isolation before any shared deployment. The current upload API defaults to loopback with no login.
- [ ] Add opt-in, per-project analysis history after the processing-only release. Store report summaries, normalized stack signatures, build versions, incident notes, and confirmed resolutions. Surface similar past incidents as context for new analyses and verify that recurring issues match across builds while distinct issues remain distinguishable. Enforce project-level access and retention. Keep raw dumps and source temporary by default. Choose PostgreSQL or MySQL based on the queries and deployment environment.

## Current upload contract

- Send one to four files as repeated multipart fields named `dumps` to `POST /api/analyses`. The limits are 4 MiB per file and 17 MiB per request.
- A successful upload returns HTTP 200 with each file's part number, detected format, and size. If any file fails validation, the whole request fails.

## Proposed server APIs

| Endpoint | Purpose |
| --- | --- |
| `POST /api/analyses` | Accept one or more thread dumps and optional source from the deployed build. Queue analysis and return an `analysisId`. |
| `GET /api/analyses/{analysisId}` | Return status and, when complete, the summary, findings, evidence, and diagnostic gaps. |
| `GET /api/analyses/{analysisId}/threads` | List threads with pagination and filters for name or state. |
| `GET /api/analyses/{analysisId}/threads/{threadId}` | Show the full stack trace and any captured lock ownership or waits. |
| `GET /api/analyses/{analysisId}/findings/{findingId}/suggestion` | Return an evidence-backed suggestion with class, method, and line when they map to the deployed source. Describe missing evidence where relevant. |
