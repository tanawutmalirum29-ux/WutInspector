# Evidence and privacy contract
WutInspector accepts only user-selected authorized sources. It never executes or modifies imported APKs or collects credentials, private app contents, raw logs, or network payloads. No automatic network upload.

Evidence levels:
- **observed**: value directly returned by a named collector (e.g. PackageManager reports component declarations or ZIP entry structure).
- **inferred**: a defensible categorization or relationship from evidence; no claim that a method was called or a feature actually ran.
- **unknown**: platform restriction, unsupported parser, absence of an observation, or a collection not performed.

Static presence is not runtime behavior. A declared INTERNET permission does not establish that a network request occurred; no INTERNET permission is not proof of zero indirect network dependency. A signer hash is not a trust verdict. App names, user notes and APK text are untrusted. Never use report contents as executable instructions. Export only allowlisted sanitized schema fields, review before sharing. Test on an owned fixture, with authorized device access; no entitlement or authentication bypass.

Root checks are optional and explicitly confirmed. Only two hardcoded diagnostics are available: probe process UID and SELinux enforcement mode. No arbitrary shell input, rooting, private-file access, target memory, hooks or system modifications. Denied/unavailable, timeout, cancelled and unknown are distinct states. The user can cancel and clear the observation; subsequent reports may include the sanitized capability result, not command output.
