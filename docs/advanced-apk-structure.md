# Advanced APK structural inventory
The analyzer uses read-only ZIP streaming and capped table buffers. It does not
install APKs, extract DEX/library files to disk, execute code, decode bytecode,
read method names or arbitrary strings, search credentials/tokens, or determine
authentication/premium behavior.

## DEX
Standard standalone DEX 035, 037–040 are supported. DEX 041 containers and
reverse-endian DEX are explicitly unsupported. Checks include the file/header
size and endian marker, table and map ranges, ID index bounds, class definition
uniqueness, DEX SHA-1 signature and Adler32 checksum, map-section pointers,
encoded class-data ULEB128 deltas, and declaration owner/duplicate checks.
These are structural/integrity checks, **not** a complete Android verifier or
proof that an app is safe. Unsupported or malformed members do not silently
produce plausible counts.

* `headerCounts.methodIds` includes declarations and references in a DEX.
* `declaredMethods` counts encoded direct + virtual method declarations in its
  class definitions, with declared fields counted separately.
* `methodIdsNotDeclaredInThisDex` is the difference, **not** a count of external,
  network or runtime calls. Another DEX/split may declare the same reference.
  Per-DEX counts must not be summed and described as unique app-wide methods.
* Only portable structural class descriptors referenced by class definitions are
  read, converted to dotted class/package names; long/nonportable identifiers
  are counted as omitted. Literal string pools and method names are not exported.
* Package totals include all recognized classes in that package, not only
  the exported class sample. Output capped to 300 classes / 200 packages per DEX.
* One inspection shares a budget of 24 DEX members, at most 96 MiB per DEX and
  256 MiB of unique declared DEX member bytes, up to three sequential passes
  plus the fixed header. Table counts and ZIP entries are bounded; over-budget
  entries produce explicit partial status.

## Native ELF
The inventory compares an ELF fixed header's class, byte order, machine and
header table ranges against the ABI directory name, identifies a limited
architecture set, and reports unknown or mismatch. No segment/symbol/dynamic
contents, dependency strings or native logic are inspected. Extended counts are
reported unknown. A matching header is not evidence the native code is safe.
At most 256 ELF headers are inspected across APK parts.

## Verification
Synthetic owned DEX/ELF ZIP fixtures test declaration counts, literal-string
suppression, corrupted checksums, invalid pointers, unsupported containers,
ABI mismatch, shared budgets and unsafe ZIP paths. Synthetic fixtures are not
VM execution or evidence of real-game behavior. The integration should run JVM
tests and inspect an owned built APK on Android; physical phone performance is
not inferred from fixture tests.
