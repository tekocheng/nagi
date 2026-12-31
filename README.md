# Nagi (`com.dev.nagi`)

Minimal offline HyperOS companion app split out from Kuro.

- Pure Kotlin + Jetpack Compose Material 3 (no Rust, no `INTERNET` permission).
- Tabs: **Joyose** (live in-place `cloud_config` optimizer), **Power** (PowerKeeper presets + HyperOS Cool-Down with optional boot reapply), **Daemon** (`com.miui.daemon` telemetry silencer + Security Center controls), and **Ads** (MSA ad blocker + AdGuard Private DNS, Root or Shizuku).
- Release preview builds are R8-minified and debug-signed via GitHub Actions artifacts.
