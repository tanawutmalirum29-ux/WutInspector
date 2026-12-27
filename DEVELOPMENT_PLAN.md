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
