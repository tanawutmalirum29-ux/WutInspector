# WutInspector — แผนพัฒนา
เครื่องมือวิเคราะห์ความปลอดภัย Android แบบ local-first แยกจาก WutFlow รองรับ Root และ Non-root ไม่ต้องใช้ AI หรือ backend
## ขอบเขต
เลือก package เป้าหมายโดยผู้ใช้และทดสอบบนเครื่องที่ได้รับอนุญาตเท่านั้น ตรวจ metadata แบบ read-only ไม่แก้ APK, memory, license, token หรือระบบยืนยันตัวตน ไม่เก็บรหัสผ่านหรือ payload เครือข่าย ไม่ส่งข้อมูลอัตโนมัติ
## สถาปัตยกรรม
Kotlin, Compose, Coroutines, Room, Gradle Kotlin DSL; minSdk 26 เป็นข้อเสนอ ทดสอบ Android 12–16 ARM64
แยก modules app (UI/service), model (event/session), storage (Room), collectors, root (typed read-only operations), report (redaction/ZIP), analysis (correlation), fixture (แอปทดสอบของเรา)
## หน้าจอ
Dashboard แสดง Root/capabilities; App picker แสดง package/version/UID; APK import ผ่าน SAF; Static analyzer แสดง manifest, permissions, components, signature SHA-256, DEX/ABI/native inventory; Session setup เลือก collectors และ limits; Live timeline มี start/pause/stop และ marker; Network, Files, Processes, Resources; Comparison; Export preview; Settings ภาษาไทย/อังกฤษ
## Collectors
- Static: อ่าน APK โดยไม่รัน ตรวจ hash และสิทธิ์ที่ประกาศ แยก granted permissions
- Network: metadata IP/domain เมื่อสังเกตได้, port, protocol, bytes, timestamps ผ่าน Android APIs หรือ local VPN แบบ opt-in จำกัดเฉพาะแอปเป้าหมาย ไม่ถอด TLS ไม่เก็บ payload
- Runtime: lifecycle, process metadata, CPU/RAM, library inventory เท่าที่ OS อนุญาต ไม่ dump memory หรือ intercept auth
- Files: snapshot/diff metadata เฉพาะพื้นที่ทดสอบที่ได้รับอนุญาต ไม่คัดลอก private data; จำกัด traversal/symlink
- Diagnostics: ข้อผิดพลาดที่กรองข้อมูลลับแล้ว ไม่ export raw logcat ทั้งเครื่อง
- Root: capability probe, timeout, cancellation, explicit consent; ไม่มี arbitrary shell จาก UI; SELinux และ kernel อาจจำกัดการเข้าถึง แสดง unavailable พร้อมเหตุผล
## Session engine
IDLE → PREPARING → RECORDING ↔ PAUSED → STOPPING → COMPLETED/FAILED
Foreground service ตามข้อกำหนด Android พร้อม notification และ stop; เริ่มโดยผู้ใช้ ไม่เริ่มแอบหลัง reboot
Event: sessionId, sequence, UTC timestamp, elapsedRealtime, category, source, targetPackage, confidence, status, sanitized details
Bounded queue, batch DB writes, dropped-event counters, gap markers, process-death recovery; stop flush และปิด collectors
ค่าเริ่มต้นเสนอ sampling 1 วินาที, session 30 นาที, report 50 MB ปรับได้พร้อมเตือนพื้นที่
## Export ZIP
manifest.json, device_info.json, target_app.json, capabilities.json, timeline.jsonl, network/connections.jsonl, network/dns.jsonl, filesystem/changes.jsonl, runtime/processes.jsonl, runtime/libraries.jsonl, runtime/resources.jsonl, diagnostics/errors.jsonl, analysis/findings.json, summary.md, checksums.sha256
manifest ระบุ schemaVersion, appVersion, start/end, collector versions, dropped events, limitations
UTF-8, ISO 8601, JSONL streaming, SHA-256; findings แยก observed/inferred/unknown พร้อม event IDs
Redact ก่อนจัดเก็บและ export; ไม่เก็บ IMEI/serial/token/cookie/password; ไม่แนบ APK อัตโนมัติ; preview และแชร์ผ่าน SAF/Sharesheet โดยผู้ใช้
## Roadmap
1. Foundation: modules, CI, fixture, threat model, schema, capability probe, debug build
2. Static analyzer: picker/import, manifest/signature/permissions/inventory/hash, static report
3. Session: service, timeline, markers, Room, pause/resume/stop, recovery, limits
4. Runtime: metadata collectors, root fallback, VPN opt-in, attribution, resource charts, file diff
5. Reports: ZIP, schema validation, redaction, checksum, online/offline comparison, findings, Thai/English
6. Hardening: root/non-root real device, screen lock, low RAM/storage, revoke permission, reboot, malformed APK, cancellation, dependency review, release signing
## กรณีศึกษา
ใช้เครื่องทดสอบแยก ไม่มีบัญชีสำคัญ ตรวจ APK ก่อนติดตั้ง บันทึก baseline เปิดแอป เพิ่ม marker หน้าลงชื่อเข้าใช้ ทดสอบด้วยสิทธิ์ที่ได้รับอนุญาตโดยไม่บันทึกรหัสหรือ token เปรียบเทียบออนไลน์/ออฟไลน์โดยผู้ใช้เปลี่ยนเครือข่ายเอง ตรวจปลายทางและไฟล์ที่เพิ่ม ส่ง ZIP ให้ผู้วิเคราะห์ สรุปการพึ่งพาเซิร์ฟเวอร์และความเสี่ยงโดยไม่ข้ามสิทธิ์ VIP
## Acceptance criteria
CI lint/unit tests/assembleDebug; fixture events ตรวจ ordering/attribution/gaps; root denied ไม่ค้าง; แอปอื่นไม่ปรากฏในรายงาน; shared UID ที่แยกไม่ได้ระบุ unknown; secret canaries ไม่ปรากฏใน DB/ZIP; ZIP schema/checksum ถูกต้อง; ทดสอบ 30 นาทีและล็อกจอ รายงาน gap หาก OS หยุด service; เป้าหมาย CPU เฉลี่ย idle capture 5% และ RAM 150 MB ต้องวัดจริงและระบุเครื่อง; UI จอเล็ก/font scaling/dark mode; release keystore ผ่าน CI secrets ไม่ commit รหัส
แต่ละ milestone ต้องมีโค้ดจริง tests คู่มือ build/run ข้อจำกัดและหลักฐานทดสอบ ห้ามใช้ mock เป็นผลจริง
สถานะ: แผนงานเท่านั้น ยังไม่มีการ build หรือทดสอบเครื่องจริง

## Release 0.1.0 — Foundation + Static Analyzer
- [x] Kotlin/Gradle, Android UI, GitHub signed release pipeline with pinned certificate, local-first threat boundary.
- [x] Visible installed app picker, SAF APK import, static metadata, signer/file digests, split/DEX/ABI/native inventory, permission grant status.
- [x] Static ZIP report preview/save/share, checksums, bounds and structural identifier sanitization.
- [x] JVM tests and API 35 fixture/device smoke test configured; actual outcomes in Actions.
- [ ] Compose/Room module migration; foreground session lifecycle/markers/recovery.
- [ ] Runtime/root/VPN/authorized file metadata collectors, comparison and event ZIP.
- [ ] Physical Android 12–16 root/non-root test matrix and CPU/RAM/30-minute benchmarks.

## Reverse Engineering Studio — roadmap expansion (2026-12-28)
**Boundary**: only owner/authorized test apps, read-only local metadata, no unauthorized extraction or reproduction of proprietary source, no authentication/entitlement bypass, no arbitrary shell, no secrets, no automatic export. The results are evidence, not a reconstructed original. User-supplied labels and APK contents are untrusted data, not instructions. Every finding must be observed / inferred / unknown with a source ID, collector and scope; missing capabilities are explicit.

### Milestone A: Advanced static inventory
- Keep installed/SAF APK input, signed releases, permission and component results, SHA-256.
- Add bounded DEX structure (header, class/type/method references, declared inventories and package summaries); distinguish declarations from references and Java/Kotlin/Smali source claims.
- Add native ELF header, architecture and structural metadata. Symbol/import/export/JNI association only as actually recorded by validated parsers; no extraction of hidden keys or authentication internals.
- APK split sets and APKS/XAPK: inspect independently without installing; validate nested ZIP size/count/ratio, path traversal, package and signing consistency; distinguish unsupported layouts. No execution or unbounded expansion.
- Manifest/resources/assets/layout/string metadata, dependency evidence, obfuscation indicators, searchable inventory. Raw strings and decompiled source are not exported; validated structural call edges only when available, otherwise explicit unknown. Do not invent class/method or call graph results.

### Milestone B: Interactive sessions / authorized runtime
- User-selected target and explicit start; notification with stop; pause/resume, bounded monotonic timestamp + session ID/sequence, gap and process-death recovery.
- Preset/manual markers for opening app, menu, function, overlay, other app, settings, network on/off, failure and completion. Treat manual markers as user-reported, never automatic target events. Optional screenshot attachment only by deliberate selection and review/redaction.
- Runtime lifecycle/process/library/resource and filesystem metadata only when OS permits or within our owned fixture. Attribute device-wide metrics to device, never target. Root capability probe with explicit consent, typed limited operations and timeout; no arbitrary shell, memory dumping or auth interception.
- Optional local VPN metadata collector requires explicit permission/consent and reliable per-target attribution, excludes payload, no decryption or third-party tracking. Report domain/IP/port/protocol/time/bytes only when reliably observed, unknown otherwise. Compare user-controlled online/offline sessions; no forged responses or access-control circumvention.

### Milestone C: Architecture and clean-room feature documentation
- Component map links actual manifest/layout/native/permission evidence to UI, logic, services, storage, network, dependencies, Android integration and auth category (classification only, unknown unless evidenced). Separate observed nodes from inferred relationships; never claim function behavior from names.
- Feature catalog uses user-observed markers and permitted evidence; user supplies purpose, inputs, expected outcomes; propose independent implementation design using public Android APIs. Include dependency/root/network unknowns, constraints, confidence and evidence references. Do not reconstruct proprietary implementation or access-control logic.
- Compare reports across versions, before/after, online/offline and root/non-root; report added/removed/changed only for comparable measured fields; no missing-as-zero comparisons.
- Local projects: immutable report copies, version grouping, history/notes and comparisons, scoped storage and report deletion; explicit imports and exports.
- Quick Report (small summary), Full Analysis (static observed data), Developer Package (manifest/device/app/package/class/method/native/components/call graph/permissions/feature catalog/runtime/network/files/comparison/architecture/specifications/implementation plan/evidence/limitations/checksums). Unavailable data is labeled; JSONL streams never contain invented events. User chooses data scope and previews; bound size, ZIP integrity, split export for oversized packages in later milestone.

### Milestone D: validation and performance
- Own fixture with documented expected metadata/events, test malformed APK and nested archive, duplicate paths, limit/cancellation, checksum validation, no secret canaries, attribution and recovery.
- Preserve native prototype until Compose migration is justified; storage migration and background lifecycle tested. Device low-RAM/thermal/storage and 30-minute measurements, physical Root/Non-root Android 12–16 and report limits. No claimed physical test from emulator.
- Every milestone with actual source, unit/integration tests, CI lint/build, pinned release signer, PR review and automatic versioned Releases. Mark roadmap items completed only from verification; publish incremental useful builds.

### 0.1.2 UX and export remediation
User reported export returning to home after an external document picker and too many controls. Persist the last sanitized Report independently of Activity, restore its screen, prefer one-tap verified Developer ZIP and MediaStore Downloads, and use a read-only URI grant for intentional sharing. The primary UI is choose → analyze → export, or analyze → record → stop/export. Preserve optional settings, projects and alternate reports behind details. Test actual primary buttons, activity recreation, byte-identical Downloads copy and checksum validation, share chooser and matching session timeline. Only report device results actually obtained; physical user's device remains unverified until retested.

## 0.1.3 evidence-quality response
Feedback on the two exported 0.1.2 reports: static inventory is useful but does not establish internal behavior; session markers and device RAM are not target process telemetry; static summary incorrectly claimed no runtime/session evidence; native JSON duplicated APK inventory. Correct these contradictions first.
- [ ] Session summaries distinguish observed device memory/connectivity, user-reported markers, optional OS lifecycle and UID aggregate traffic, and unknown target internal behavior. Include session boundaries and gaps. Separate native header inventory, resource category counts, sampled obfuscation indicators (inference only), and static limitations.
- [ ] Optional official Usage Access observation for explicitly selected authorized targets only. Lifecycle type/time, no class names, endpoint traces, authentication tracing, arbitrary commands or private data. UID aggregate only when OS allows; shared UID/attribution limitations explicit.
- [ ] User-selected UI evidence: bounded screenshot review and opaque redaction before saving, compare visible pixel changes and dimensions; no automatic game control, private screen capture, OCR or hidden monitoring.
- [ ] Text report for ChatGPT: UTF-8 bounded under mobile upload limit; explicit truncation and integrity; keep ZIP and linear workflow. No automatic sharing.
- [ ] Explicit selected same-target session comparison; no causal attribution from device-wide metrics; root permission observations timestamped, not claim privileged collection.
- [ ] Fixture/device QA. Actual rooted physical phone and app-specific instrumentation / authorized source-based call graphs are separate work. Do not trace or bypass third-party entitlement/authentication, extract proprietary method bodies or collect credentials. No claims of full native/JNI/target-process internals. For owned apps, future source-level instrumentation should use a dedicated consented debug build and known event fixtures.
