# Nagi (`com.dev.nagi`)

Minimal offline HyperOS companion app split out from Kuro.

- **Stack:** 100% Kotlin + Jetpack Compose Material 3 (no Rust, no `INTERNET` permission).
- **Theme & icon:** Material You dynamic color on Android 12+ with fallback to an *aizome-slate* palette, System/Light/Dark mode, adaptive Japanese *enso* + moon + calm-wave icon with Android 13+ monochrome layer, and a persisted 3-step Setup Wizard (reopenable from the top bar).
- **Joyose (Root):** live in-place `cloud_config` optimizer for `teg_config.db` and HyperOS 3 `SmartP.db` (presets, cloud auto-sync lock, read-only `0444` lock disabled on `SmartP.db` to avoid `SmartOpService` crashes, atomic backup/restore with SQLite integrity check).
- **Power (Root):** PowerKeeper presets, dynamic FPS cache cleanup, and HyperOS Cool-Down (logcat silencing, telemetry/interconnect freeze, ZRAM/WALT tuning) with independent `Reapply on boot` toggles.
- **Daemon (Root):** `com.miui.daemon` telemetry silencer (keeps HyperOS 3 startup JobServices enabled so `MiuiPerfService` stays stable), MQS dump cleanup, and Security Center toggles.
- **Ads (Root or Shizuku):** Xiaomi MSA/ad package manager with confirmation dialogs, plus AdGuard Private DNS (`dns.adguard-dns.com`) that saves and restores your previous Private DNS setting on toggle-off or stock restore.
- **Build:** release preview APKs are R8-minified and debug-signed via GitHub Actions (`testDebugUnitTest lintDebug assembleRelease`).
