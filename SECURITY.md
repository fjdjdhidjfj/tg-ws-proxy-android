# Security Policy

Do not open public issues for security vulnerabilities or leaked secrets. Report them privately via GitHub Security Advisories on this repository.

## Release Signing & Verification

Official release APKs are signed with the same release certificate (and verified via `.sha256` checksums attached to each GitHub Release):

- **SHA-256 certificate fingerprint:** `B4:21:10:12:AC:D4:BE:46:DD:DF:87:69:A8:FC:4E:98:CD:B4:BA:E6:02:BD:2A:49:CB:52:00:D8:26:1F:95:F0`
- **Privacy defaults:** `android:allowBackup="false"`, `dependenciesInfo { includeInApk = false }`, no analytics or tracking SDKs.
