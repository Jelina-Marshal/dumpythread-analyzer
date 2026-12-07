# DumpyThread Analyzer

## Working agreements

- Keep replies short, precise, and in bullets unless asked for more detail.
- Keep `server/` for the Spring Boot application and `client/` for the Angular application.
- Update this file when project decisions, API plans, or milestone status change. Track individual diagnostic and format cases in [ANALYSIS_CASES.md](ANALYSIS_CASES.md).
- For design-only requests, record decisions when asked and leave application code untouched.
- Keep each commit focused on one purpose. Split unrelated changes into separate commits, even when they are ready at the same time.
- Write a concise, meaningful subject in the imperative mood for every commit. Name the specific change, and add a body when the reason needs context.

## Progress

- [x] Create the `server/` and `client/` directory skeleton. Pushed commit `5a3726c` to `origin/dev`.
- [x] Configure Spring Boot 4.0.6 with Java 25 and Maven, and Angular 21.2 with npm. Both builds passed. Configuration is currently local and uncommitted.
- [ ] Implement and verify the proposed server APIs.
- [ ] Add opt-in, per-project analysis history after the processing-only release. Store report summaries, normalized stack signatures, build versions, incident notes, and confirmed resolutions. Surface similar past incidents as context for new analyses and verify that recurring issues match across builds while distinct issues remain distinguishable. Enforce project-level access and retention. Keep raw dumps and source temporary by default. Choose PostgreSQL or MySQL based on the queries and deployment environment.

## Proposed server APIs

| Endpoint | Purpose |
| --- | --- |
| `POST /api/analyses` | Accept one or more thread dumps and optional source from the deployed build. Queue analysis and return an `analysisId`. |
| `GET /api/analyses/{analysisId}` | Return status and, when complete, the summary, findings, evidence, and diagnostic gaps. |
| `GET /api/analyses/{analysisId}/threads` | List threads with pagination and filters for name or state. |
| `GET /api/analyses/{analysisId}/threads/{threadId}` | Show the full stack trace and any captured lock ownership or waits. |
| `GET /api/analyses/{analysisId}/findings/{findingId}/suggestion` | Return an evidence-backed suggestion with class, method, and line when they map to the deployed source. Describe missing evidence where relevant. |
