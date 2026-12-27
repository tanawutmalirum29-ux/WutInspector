# Owned fixture process telemetry
The separately installed fixture `com.wutinspector.fixture` instruments its own source and process only. It is not a generic external process inspector and needs no privileged permissions, hooks, network capture, root or private-file access.

1. Open **Inspector test fixture** and tap **Start diagnostics**.
2. Tap **Increment** and **Write fixture sample**. Navigate away/back if testing lifecycle.
3. Tap **Stop diagnostics**. The fixture atomically saves a local JSON report. Tap **Export diagnostics JSON** to choose a destination through Android's document picker.

Schema `wutinspector.owned_fixture.telemetry.v1`: session UUID, UTC start/end, target package, explicit scopes and definitions, dropped-event count, ordered events with sequence, elapsed time, UTC, type and fixed typed details. Events:
- `session_start`, `session_end` (stop reason).
- `activity_lifecycle` (resume, pause, stop, destroy), observed from real callbacks during active session.
- `counter_increment` emitted only on actual fixture Increment.
- `fixture_file_write` reports success and sizes before/after a single controlled deterministic 1024-byte test-file write; never records file contents.
- `own_process_sample`: cumulative process CPU milliseconds (Android Process elapsed CPU time) and delta since first valid sample, process PSS in KiB (Android Debug MemoryInfo, not device RAM), and current count of own numeric native TIDs under /proc/self/task. Each metric uses null if unavailable; thread count can vary during enumeration.

Samples are requested each second while the Activity is resumed, not in background. A 30-minute elapsed session limit is enforced on resumption/sampling; 3000 events including a reserved terminal event. If the activity is destroyed, the fixture stops and saves the report; unexpected process death before stop may lose the active in-memory session. A completed report remains private until explicitly exported. The previous completed report is overwritten when a new session is stopped. A metric does not prove which code path consumed CPU or memory.

External apps would need their own authorized debug instrumentation with its own consent and schema; no third-party reverse engineering is performed or implied. Reports are app-provided evidence, not independent validation of another app's internal behavior.
