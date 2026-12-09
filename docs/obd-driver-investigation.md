# OBD adapter investigation and driver boundary

The owner has selected Rhino for independently downloadable JavaScript packages.
See the [implementation design and CI/CD plan](design/obd-scripts/README.md).
The implemented foundation below still uses bundled JSON; runtime and publishing
are implemented behind a development flag, with production provisioning and physical qualification still gated. The design supersedes earlier delivery recommendations, not
this report's recorded implementation or evidence.

Date: 2026-12-08. Scope: the owner's USB-connected Android phone and the current
GarageAid source. Installed-app identities and APK hashes are in
[obd-driver-evidence.json](obd-driver-evidence.json).

## Findings

1. A separate driver per retail dongle is usually unnecessary. ELM-compatible
   adapters share an ASCII command language over a byte transport. Their radio,
   BLE UART layout, USB bridge, electrical bus support and firmware limitations
   vary. Keep these separate from vehicle-specific requests and decoders.
2. Non-executable driver profiles are practical for names, transport selection,
   GATT UUIDs and capability limits. A profile cannot implement an uncompiled
   USB bridge, a new binary command language or proprietary adapter handshake.
3. Downloadable native code is technically possible, but use Play Feature
   Delivery for a Play-distributed app. Independent signed plugin APKs with a
   versioned Binder interface are an alternative for separately installed
   plugins. Arbitrary downloaded DEX/JAR/SO inside a Play app is restricted by
   Play policy. Signing alone does not remove that distribution restriction.
4. PolyDiag's standard live values and emissions codes do not require vehicle
   registration. Automatic vehicle-protocol detection and supported-PID queries
   provide the necessary information. Manufacturer-specific modules remain a
   separate problem.

## What was inspected

| Installed app | Connection evidence in the installed build | Limits of this inspection |
| --- | --- | --- |
| PolyDiag 32.0 | Bluetooth Classic SPP; generic BLE UART discovery; Wi-Fi TCP. Automatic ELM protocol selection. | Static inspection does not identify the exact transport or settings used in the owner's earlier successful session. |
| EOBD Facile 3.92.1215 | Classic Bluetooth; multiple BLE UART layouts; USB FTDI, Silicon Labs CP2102, Prolific and CDC/ACM implementations. | The main diagnostic implementation is native `libobd-facile.so`; its complete compatibility and OEM behavior were not reconstructed. |
| OBDocker 3.2.7 | Configurable SPP/BLE/Wi-Fi adapter definitions, separate read/write GATT services and characteristics; native ELM command manager and manufacturer diagnostic modules. | OEM modules and bundled diagnostic databases are proprietary native/data assets. Their presence does not establish compatibility of another app. |

APK copies and decompiler output are local working evidence under
`/tmp/garageaid-obd-research/` (a link to the owner workspace cache after the
temporary filesystem quota was reached). No APKs, proprietary implementations, OEM
databases or credentials were added to this repository. The implementation here
uses independent code and standard protocol information.

### PolyDiag: what automatic detection actually does

The installed DEX contains these relevant paths; obfuscated class names apply
only to the hashed build in the evidence record:

- `q30.k`: builds an inventory from Android bonded devices plus BLE scan results.
  It also includes explicit simulator and Wi-Fi entries. Device type and BLE
  observations distinguish connection paths. A paired device alone is not a
  verified adapter or vehicle connection.
- `a30.onScanResult`: examines advertised UART service prefixes, including
  FFE0, FFF0, 18F0 and Nordic UART. Named BLE devices can also enter its list.
- `pf`, `p4` comparator case 6 and `mf.onServicesDiscovered`: prefer known UART
  services, then find a characteristic offering notification/indication and a
  writable characteristic in the service. This is capability discovery rather
  than a required brand questionnaire. It negotiates an MTU, subscribes and
  exchanges ELM text. This path also tolerates layouts without a CCCD.
- `nl`/`ll`: the Classic path uses the standard SPP UUID
  `00001101-0000-1000-8000-00805f9b34fb`.
- `ho1` and `p11`: the preferred vehicle protocol defaults to `0` (automatic).
- `q30` initialization: reset adapter, disable echo/linefeeds, enable spaces,
  disable headers, enable adaptive timing, select the preferred protocol, query
  adapter identity/voltage, send `0100`, then query protocol description/number.
  Additional paths request `03`, `07`, live PIDs and optional VIN information.

The VEEPEAK/OBDLink/etc. strings in `dt0` belong to diagnostic-log redaction.
They must **not** be presented as evidence of PolyDiag's adapter autodetection.
Nor did this inspection establish that PolyDiag silently picks one device from
several candidates: protocol/layout discovery and physical-device selection are
different operations.

The phone reports the owner's VEEPEAK as bonded, **DUAL**, with SPP advertised.
That proves a Classic transport is available to try; it does not prove an ECU
currently answers. Veepeak's own instructions describe both BLE and Classic,
with Classic available on Android. The retail word “BLE” does not force use of
GarageAid's OBDLink CX profile.

GarageAid currently initializes with `ATD`, echo/linefeed/space/header settings,
CAN formatting/flow-control settings and `ATSP0`, then `0100`/`ATDPN`. PolyDiag
uses a reset and a different presentation/timing setup. These are concrete
differences to test against retained wire evidence, not proof of the cause of
the earlier VEEPEAK failure. Disabling headers would lose ECU separation in
GarageAid, so its parser must not simply inherit PolyDiag's setup sequence.

### Other BLE and USB families found

EOBD Facile's `ak0` includes FFE0/FFE1/FFE2, Nordic UART
6E400001/2/3, 49535343 serial services, 18F0/2AF0/2AF1,
FFF0/FFF1/FFF2, FEFB and vendor-specific E47C8027 and F000FFC0 layouts.
These UUID constants are evidence of candidate transport families, not proof
that UUID substitution alone implements every handshake. The USB classes `pt`,
`li`, `ed0`, `gc` identify FTDI, CP2102, Prolific and CDC/ACM respectively.

OBDocker's `OBDAdapterBean`, `YSBluetoothBean`, `YSConnectSavedBean` and
`YSBleReadWriteCharacteristicAndService` carry BLE endpoint data separately
from the connection engine. Its split APK contains `libLink.so` and distinct
manufacturer diagnostic libraries. This supports a data/engine/module boundary,
not copying its modules into GarageAid.

## Implemented boundary

### What determines the information available

Available readings are the intersection of adapter electrical buses/pins,
firmware commands/buffering, vehicle protocol, ECU services/PID support, any
gateway authorization, and the app's request definitions/decoder. The phone
transport mainly changes access, throughput and latency. It does not turn
standard emissions OBD into a complete ABS/airbag/body-module scan.

| Layer | Evidence needed | Effect on available information |
| --- | --- | --- |
| Classic/BLE/Wi-Fi/USB | SPP service, actual GATT layout, documented endpoint or USB descriptors | How bytes reach the interpreter; radio choice alone does not establish diagnostic depth. |
| Adapter hardware/firmware | Documented bus/pin support and successful command replies | CX excludes J1850; adapters with extra buses/pin switching can reach networks generic adapters cannot. Reported ELM version alone is insufficient. |
| Vehicle and ECU | Detected protocol, full response address and that ECU's support bitmap | Which standard values and fault services actually answer. Preserve each ECU separately. |
| App definitions and access | Reviewed OEM requests, decoder and any required authorization | Manufacturer-specific parameters/modules, which cannot be inferred merely from a dongle brand. |

### Production code changes

```mermaid
flowchart LR
    A[App and assistant] --> B[Shared reader and per-ECU evidence]
    B --> C[ObdConnector / ObdLink]
    D[Validated JSON profiles] --> E[ObdDrivers factory]
    E --> C
    C --> F[TCP engine]
    C --> G[Classic SPP engine]
    C --> H[BLE UART engine]
    C --> I[FTDI USB engine]
```

`ObdDriverTarget` holds endpoint and attachment identity. `ObdDriverCatalog`
holds versioned data. `ObdDrivers` instantiates a compiled engine. The existing
byte-link contract remains the common reader interface; the snapshot UI and
monitoring service now use the factory. BLE UUIDs are profile data instead of
being fixed inside the Android GATT implementation. Existing CX setup continues
to select the CX profile explicitly.

The bundled catalog retains the four existing support scopes. It does not claim
that every dongle accepted by the inspected apps now works. Data-driven BLE
matching rejects missing capabilities and ambiguous layouts; new profile data
cannot turn off acknowledgement checks, invent Android permission or add ECU
write commands. The factory accepts a validated catalog, allowing an updated
profile set to instantiate existing engines without changing their code.

An explicit assistant `obd.read` can use one recognized, already-paired Classic
candidate when no endpoint is saved. Pure BLE devices, several recognized
candidates, missing access and unresolved pairing require setup. No scan or
pairing starts automatically. Saved targets take precedence, and a failed saved
target never causes a switch to another dongle. Candidate names are hints; the
reader must still establish protocol and complete per-ECU support replies.

This read requires no make/model/year or local vehicle record. Fresh telemetry
connections additionally read stored and pending emissions faults, plus
permanent faults on CAN. `samples[].faults` keeps codes and unavailable states
separate by ECU and fault kind for assistant responses. Live values retain the
existing numeric decoder/view contract. Fault codes are not numeric graph data.

The small phone decoder handles complete single-frame CAN fault replies and
seven-byte legacy fragments. Multi-frame replies stay raw and explicitly
undecoded. A legacy fragment has no complete-list proof, and its checksum is
unchecked. `NO DATA`, negative responses, pending responses, duplicates and
malformed/count-inconsistent replies never become empty code lists. A finite
read now stops after connection failure instead of automatically reconnecting
and repeating uncertain requests. Continuous monitoring retains its reconnect
behavior under the existing monitoring action.

## Profile-package feasibility and delivery

`android/app/src/main/assets/obd/drivers.json` is a working non-code profile
package. The parser bounds size/counts, rejects unknown fields and unknown engine
IDs, validates UUIDs and protocol ranges, and rejects duplicate profile IDs.
`ObdDriverCatalog.verified` verifies an exact-byte RSA/SHA-256 signature using a
caller-pinned release public key and rejects non-increasing versions. Tests
demonstrate adding an acknowledged BLE layout using data alone, plus tampered,
wrong-key and rollback rejection.

This is a **working packaging boundary and verifier**, not a deployed download
service. Runtime currently loads the bundled pack. Before remote activation,
implement a backend manifest/download endpoint, pin its release key in the app,
persist verified packs atomically in app-private storage, retain the last good
pack, and snapshot one pack/version for each connection. Downloading must not
open an adapter, change its selection or interrupt an active read. The release
signature is separate from backend access credentials and AI keys.

| Change | Data pack sufficient? | Additional implementation |
| --- | --- | --- |
| New retail name using existing SPP/TCP behavior | Yes | Validated matching hints; real adapter qualification. |
| Different BLE UUIDs with notifications and acknowledged writes | Yes | Reviewed profile and explicit selection/discovery integration. |
| BLE indications, writes without response, cross-service UART or unlock handshake | Not in this engine version | Extend and test the compiled BLE engine, then describe supported options as data. |
| New USB VID/PID, bridge or interface layout | Not in the current FTDI engine | Extend chip/interface support; a maintained serial library is preferable to extracting another app's driver. |
| New OEM readings/decoding over supported transports | Often data | A separate reviewed request/decoder package and ECU applicability evidence. |
| New binary adapter protocol or proprietary module | No | New compiled engine/module and a documented/licensed protocol. |

For truly new code, prefer one module per protocol/bridge family over one module
per retail name. Play Feature Delivery modules belong to an app release; they
are not an independently versioned third-party plugin store. An installed plugin
APK can have its own update lifecycle and Binder API, with explicit Android
installation, signature verification, interface-version checks, bounded calls
and disconnect handling. Direct class loading provides no process isolation
and is not implemented here.

## Validation and physical limits

Android debug/instrumentation APKs build; 147 JVM tests pass, including 98 OBD
tests. Lint reports 0 errors and 93 existing warnings. The backend telemetry test
passes. Added tests cover data-only BLE extension, malformed/untrusted packs,
ambiguous adapter selection, per-ECU fault isolation and a single-connection
basic read without vehicle registration or fault-clearing commands.

The new Android service integration test passes in the separate
`com.bluegrain.garageaid.obdresearch` emulator package: it returns a decoded
coolant value and `P0133`, retains pending-fault `no_data`, and completes without
a vehicle record. This package was built using a local Gradle init script;
the production application ID was not changed in source. Its fixture waits for
completion rather than treating service-start recovery's temporary interrupted
state as a completed attempt.

An earlier broader emulator run passed the new test but failed two existing
tests: activity launch did not become idle, and the graph test encountered an
existing database at version 4 while this checkout uses version 3. These are
recorded failures, not a claim that the whole device suite passes. No existing
app database was deleted to bypass them. The isolated integration execution
avoids those persisted records and does not exercise the graph UI.

The connected phone's existing GarageAid is signed with another certificate.
Android rejected the debug update with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
The installed app and its data were preserved; the new hardware test was not
executed there. A matching signed release or a separately consented test install
is needed to verify this code against the physical VEEPEAK/vehicle. Static APK
analysis, a bonded SPP service and simulator tests are not physical compatibility
proof. Backend prompt changes also require deployment before the assistant can
use their updated descriptions.

## Primary references

- [ELM327 data sheet](https://www.elmelectronics.com/wp-content/uploads/2016/07/ELM327DS.pdf): automatic protocol selection, supported PIDs, per-module headers, fault layouts and AT commands.
- [Veepeak OBDCheck BLE instructions](https://veepeak.com/pages/obdcheck-ble): Android Classic and iOS BLE setup; exact model/firmware remains relevant.
- [OBDLink CX adapter notes](https://support.obdlink.com/support/solutions/articles/43000746707-obdlink-cx-adapter-notes): CX-specific GATT/protocol constraints.
- [Nordic UART Service](https://nrfconnectdocs.nordicsemi.com/ncs/latest/nrf/libraries/bluetooth/services/nus.html): UART service and characteristic definitions.
- [OBDocker vendor support](https://obdocker.com/forum/u/Service): ELM/STN/MIC Bluetooth/Wi-Fi scope and lack of USB support.
- [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android): maintained FTDI, CP210x, PL2303, CH34x and CDC/ACM driver families and reuse license.
- [Android dynamic code guidance](https://developer.android.com/privacy-and-security/risks/dynamic-code-loading), [Play Feature Delivery](https://developer.android.com/guide/playcore/feature-delivery), [Play device/network policy](https://support.google.com/googleplay/android-developer/answer/9888379).
