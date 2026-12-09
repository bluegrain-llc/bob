# Architecture and ownership

Status: implemented, with production deployment gates listed in [the index](README.md).

The private bridge repository owns `packages/<family>`, synthetic/redacted fixtures, the pure Java host/trust SDK, macOS replay, and independent release tooling. The app repository owns permissions, device inventory, compiled transports, Android service/process control, evidence retention, updates and read-only backend routes. Do not create a repository per retail dongle.

`tooling/export_sdk.py --app-root ../mechanic-helper` copies the reviewed Java core and bundled standard ELM payload into the app. `android/obd-script-lock.json` records each file digest and the aggregate source-tree digest; app CI checks the snapshot without private repository credentials. Export and app changes are reviewed together. Changing scripts remotely does not update this SDK.

`ObdDrivers` wraps the existing connector in `ObdScriptConnector` when the development flag is enabled. `ObdCommandLink` provides initialization and command exchange to the unchanged native per-ECU diagnostic planner. Legacy connectors continue through the existing native path in normal builds.

The parent app pins package/source/host digests and one runtime generation per connection. An isolated child executes JS and produces bounded actions; only the parent opens the selected physical link. Android Binder death closes that link. A replacement session waits for confirmed old-process death. No automatic package fallback replays uncertain writes.

Source packages may change initialization, framing, command-language translation and supported BLE UUID mappings. Compiled permissions, new transports/chips, host capabilities, Rhino and native ECU decoder changes use app upgrades. Per-ECU protocol support and vehicle definitions determine available diagnostics; Bluetooth versus Wi-Fi alone does not.
