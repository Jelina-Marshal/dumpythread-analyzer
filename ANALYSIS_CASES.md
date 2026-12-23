# DumpyThread Analyzer cases to track

All cases are open. Close a case when its expected behavior is verified against a representative sample.

## Diagnostic limits

| ID | Case | Expected behavior |
| --- | --- | --- |
| DTA-01 | A single snapshot shows an I/O wait, parked threads, or a suspected CPU hotspot | Report the visible stack and thread state. Request repeat captures for persistence, CPU samples for hotspots, or dependency metrics for external waits. |
| DTA-02 | Deadlock is suspected but lock ownership or participating threads are missing | Report the visible wait chain. Confirm a deadlock only when the dump explicitly reports it or provides enough ownership data to prove a cycle. |
| DTA-03 | Stack frames lack line numbers, or source differs from the deployed build | Report the class and method when available. Give a verified line-level suggestion only when the frame maps to matching source. |
| DTA-04 | The blocked line is a symptom, such as a caller waiting on a lock held during I/O | Identify the waiting frame and the lock holder when visible. State the assumptions behind any proposed code change. |

## Dump and file coverage

| ID | Case | Expected behavior |
| --- | --- | --- |
| DTA-05 | HotSpot platform and virtual-thread dumps vary by JDK and capture command | Verify `Thread.print` and `Thread.dump_to_file` text and JSON samples. Record which captures expose thread state, ownership, and virtual threads. |
| DTA-06 | A dump uses an unexpected extension or comes inside ZIP or GZIP | Identify the payload by content. Track archive handling separately from support for the enclosed format. |
| DTA-07 | Input is a heap dump, native core dump, .NET dump, or an unknown format | Identify known formats where possible and report the support status. Track each diagnostic format independently. |
| DTA-08 | A dump is truncated, redacted, or missing thread sections | Report findings supported by readable data and identify missing evidence that limits the diagnosis. |
| DTA-09 | An upload exceeds size or part limits, has malformed multipart data, or mixes supported and unsupported files | Reject the request with a safe error. Keep filenames and input contents out of responses and logs. |
| DTA-10 | Readers or uploaders access the service from a shared deployment | Require authentication and enforce ownership on every analysis read. Bound request rates and isolate parsing from the API process. |
