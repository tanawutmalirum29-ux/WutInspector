# Studio preview QA / physical device checklist

Verified source 2ac5a3dd13e8a7ab89c58fd7a128ccfec41c29f4:
- [Debug build, JUnit, lint](https://github.com/tanawutmalirum29-ux/WutInspector/actions/runs/52155317790) passed.
- [Android API 35 device checks](https://github.com/tanawutmalirum29-ux/WutInspector/actions/runs/52155317845): both shards passed. Actual owned fixture installed, PackageManager declarations and DEX structure, APK copy import, signer/hash, UI; interactive session foreground start, markers, pause/resume/stop, JSONL write/export. Fixed root UID probe returned within timeout (not a physical rooted device claim).
- Subsequent comparison fix recognizes APK-set source and incomplete base-manifest scope. Final source checks run separately.
- DEX parser test includes bounded structural fixture data and separate locally generated D8 DEX. No third-party app execution or claim of full decompilation.

## Physical test (owner, authorized device)
1. Install signed APK from Releases. Verify version and open dashboard on each Android device.
2. Non-root: open Capabilities, run Root probe. Expected denied/unavailable or not-root, UI responsive, no automatic rooting. Try Cancel.
3. Root: approve fixed diagnostics in your root manager if desired. Confirm UID result Granted when authorized and actual SELinux mode (unknown if restricted). Deny on a second attempt and verify graceful result. Do not change SELinux or grant access to target data.
4. Select owned fixture or an authorized app; inspect installed and imported APK. Check SHA-256 and permissions against expected values. For XAPK/APKS use one unambiguous base/split set; report indicates unknown split manifest/signature if unavailable.
5. Create a project, save two versions, compare, export ZIP and validate checksums. Quick/Full/Developer modes should distinguish unknown fields.
6. Start interactive session, approve notification permission, open target manually, mark actions, pause/resume, stop. Verify monotonic sequence and that RAM/connectivity are device-wide, not target traffic. Attach only selected completed session to Developer ZIP.
7. Record 30 minutes and exercise lock/rotation/background, revoke notifications, kill app and reopen; check explicit stop/gap or recovery. Measure CPU/RAM/battery separately on real hardware. No benchmark claims until measured.

Not yet tested on actual Root/Non-root hardware. No target network endpoint, private file, memory, raw log, credential or authentication bypass collection.
