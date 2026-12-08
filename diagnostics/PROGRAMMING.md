# Exact Speeduino bench programming

Issue #44 adds a separate local owner CLI for one documented aftermarket ECU
family: **Speeduino v0.4, stock Arduino Mega2560 R3, ATmega2560, stock 16U2 USB
bridge and stock Arduino STK500v2 bootloader**. It supports only the two exact
source builds of Speeduino **202501.6 and 202501.7**, default
`megaatmega2560` environment. It can refresh either image or move between these
two images without changing calibration. Other boards, clone bridges, reset
modifications, modified firmware, build variants, unknown software and EEPROM
migrations are unsupported and fail the applicable identity/artifact gates.
Physical board/bench/power assertions are owner attestations; no software check
can identify a disconnected actuator or certify a power supply.

This is an actual restricted serial page executor plus packet/memory simulator.
Only the simulator has been exercised. No live ECU was connected or flashed.
The simulator does not execute AVR instructions, predict electrical brownouts,
recover a damaged bootloader or validate an engine tune. Physical reports can
supply that later evidence; they are not required to reproduce the preparation.

## Source qualification

The Speeduino [installation manual](https://wiki.speeduino.com/en/Installing_Firmware)
documents Mega2560 firmware installation. Its
[reset control instructions](https://wiki.speeduino.com/en/configuration/Reset_Control)
explain reset-blocking modifications. Those modifications are outside this
stock-DTR workflow. A USB bridge or MCU signature alone cannot establish an ECU
family: preparation requires the exact source image readback, both runtime
`Q`/`S` replies, EEPROM schema 24 and v0.4 board mapping 3.

| Evidence | Exact primary source |
| --- | --- |
| Speeduino .6 software and board configuration | [6429cdd1bc72eb63cbb7668b06f34f064cbfc929](https://github.com/speeduino/speeduino/tree/6429cdd1bc72eb63cbb7668b06f34f064cbfc929) |
| Speeduino .7 software | [cd3d0e38d276a7bd087a9dc86fd976780539ce8f](https://github.com/speeduino/speeduino/tree/cd3d0e38d276a7bd087a9dc86fd976780539ce8f) |
| `Q` → `speeduino 202501`; `S` → `Speeduino 2025.01.6` / `.7` | Each revision's `speeduino/comms_legacy.cpp`, `legacySerialHandler` |
| Calibration compatibility | `speeduino/updates.cpp` has `CURRENT_DATA_VERSION=24`; `globals.h`, `storage.cpp`, `storage.h`, `updates.cpp`, `init.cpp` are identical between these two revisions. No migration is requested. |
| v0.4 mapping | `init.cpp`, `setPinMapping`, case 3. `storage.h` puts config2 at EEPROM byte291; AVR compiler assertions confirm `offsetof(config2,pinMapping)=15` and `sizeof(config2)=128`: EEPROM byte306 must equal3. |
| Bootloader and protocol | [ArduinoCore-avr 11b9130371e8447920edb65a75706a6c951e51fc](https://github.com/arduino/ArduinoCore-avr/tree/11b9130371e8447920edb65a75706a6c951e51fc), `bootloaders/stk500v2/{stk500boot.c,command.h,stk500boot_v2_mega2560.hex}` |
| Transport and protection | That revision's `boards.txt`: wiring protocol, 115200baud, high fuseD8, lowFF, extendedFD, lock0F. Source genuinely reads fuses/locks with `boot_lock_fuse_bits_get`; it does not just return constants. |

The normal bootloader programming session is the legitimate prerequisite; it
requires no seed/key bypass or proprietary unlock. Only sign-on, signature,
fuse/lock reads, address selection, flash/EEPROM reads, application page writes
and leave-session are implemented. EEPROM writes, chip erase, fuse/lock writes,
bootloader replacement, coding and actuator operations have no executor here.

**The source's erase cursor differs from its loaded write address.** Every
program command erases the next sequential page beginning at zero. `APP_END`
is `FLASHEND-(2*8192)+1`, or **245760**, despite `boards.txt` allowing a
253952-byte application. The pinned shipped HEX disassembly confirms this:
`0x3f8ae..0x3f8b6` compares the erase cursor with `0x3c000`, `0x3f8d4` performs
the erase, `0x3f956` fills words and `0x3f990` commits a page. Far flash reads
use `ELPM` at `0x3fa70/0x3fa72`; the model handles addresses above128KiB.

The executor therefore writes **960 sequential 256-byte pages**, covering only
`0..245759`. Both accepted images end below that boundary (.6:225516,
.7:225172 bytes). It preserves and checks the 8192-byte application tail, the
8192-byte bootloader and all4096 EEPROM bytes. It reads all262144 flash bytes
before and after writing. Restarting at a previously completed page would
silently erase unrelated earlier pages; recovery always resets and explicitly
restarts at page zero. No same-session automatic write retry exists. `recchar_timeout` can jump to
application address0 when its first word is notFFFF, even after an interrupted
write. The simulator explicitly models idle timeout/re-entry as a bootloader
state transition; it does not execute the potentially partial application.

Source hashes, bootloader digest, normalized image hashes and exact build
versions are in [programming_sources.json](programming_sources.json). These
are allowlisted binary identities, not signature verification. The protocol
has no cryptographic hardware identity: owner asset label plus original
flash/EEPROM/bootloader binds a plan to observed contents, not an immutable MCU
serial. An owner must keep the same physically identified bench ECU connected.

Speeduino's source is GPL-licensed; Arduino bootloader files retain their own
upstream notices. This repository does not bundle either firmware binary or
upstream source files. Fetch the exact public licensed sources to build. No OEM
image, commercial activation material or vendor secret is needed or shipped.

## Reproduce source artifacts and generated evidence

The local build/owner programming CLI supports Linux with Python3.12+.
Read-only MCP plan inspection does not import Unix locking or serial libraries.
Use PlatformIO Core6.2.0 (`pio` on PATH). Fetch clean source
checkouts for the two literal revisions above. Run the helper for each checkout:

```sh
python3 -m diagnostics.programming_build --source /path/to/speeduino-202501.6 --version 202501.6 --output /path/to/202501.6.hex
python3 -m diagnostics.programming_build --source /path/to/speeduino-202501.7 --version 202501.7 --output /path/to/202501.7.hex
```

The helper exports a clean Git archive to a temporary build directory, pins
platform/framework/compiler/libraries and checks the final padded application
SHA-256 against the reviewed profile. It never uploads. A different build is
rejected; reviewing and adding a new build is a code change, not an owner
checkbox. The two accepted normalized digests were independently reproduced
with this helper after the initial builds.

With the pinned Arduino source checkout, reproduce the actual-artifact packet
simulation. The output session must not already exist:

```sh
python3 -m diagnostics.programming_replay --before-hex /path/to/202501.6.hex --target-hex /path/to/202501.7.hex --boot-hex /path/to/ArduinoCore-avr/bootloaders/stk500v2/stk500boot_v2_mega2560.hex --session /path/to/generated-session
python3 -m unittest diagnostics.test_programming -v
```

The replay uses actual source-built application and bootloader bytes with a
clearly generated schema24/mapping3 EEPROM image. It tests successful transfer,
pre-erase timeout, torn page and lost acknowledgment after commit, including
reset/reconciliation/restart, repeated interruptions at pages17→5→25, idle
autostart/re-entry, and post-reset modeled identity. The separate unit
suite also checks unknown images, identities, calibration, bootloader,
consent/plan/artifact/mode/port binding, far reads, unsupported geometry,
changed confirmed/suffix pages, post-reset identity failure and completion
replay suppression. Generated test profiles cannot enable production images.

## Local owner workflow

Run only on the supported isolated bench topology. Disconnect injectors,
ignition coils, fuel pump and every other actuator before even opening the
port: reset or application startup can drive outputs. Use stable regulated
bench/USB power, stock working DTR reset, accessible local manual reset and an
independent exported calibration. Modified16U2 reset control and unknown USB
bridges are unsupported. There is no voltage sensor; the owner confirms the
power conditions. A bootloader/fuse mismatch fails closed; ISP repair is outside
this workflow.

Install the separate serial dependency with
`python3 -m pip install -r diagnostics/requirements-programming.txt`. All
commands below are explicit local owner commands. They are not AI tools.

Create the private directories before preparing the first session. Choose a
location owned by your local account, outside every public pack:

```sh
install -d -m 0700 PRIVATE_RUNTIME PRIVATE_RUNTIME/programming-sessions
```

Preparation rejects a missing parent, an existing session destination (including
a dangling symlink) or a
public source-pack ancestor before accessing hardware. It never creates a
session inside the immutable shared pack. After preparation, retained files and
the complete ancestor directory chain are fsynced. Every start/resume repeats
this storage barrier before opening hardware, including files in a copied
session and the newly installed private parent directories. A storage sync
failure prevents the programming attempt. Storage must support and honor Linux
file/directory fsync; no filesystem crash or storage-power-loss test was run.

1. Prepare and back up, using a stable port name and a physically checked ECU
   asset label. This opens/resets hardware but does not program flash. The CLI
   explains each bench prerequisite and requires `YES` for each before opening.
   It reads runtime software identity, MCU/fuses/locks, full flash and EEPROM.
   It rejects unknown source image/bootloader/schema/mapping combinations.
   It sends no leave command, but the stock bootloader may start the old or
   partially programmed application on UART idle timeout. The workflow cannot
   hold firmware in bootloader indefinitely; outputs must stay disconnected.

   `python3 -m diagnostics.programming prepare --session PRIVATE_RUNTIME/programming-sessions/owner44 --hex /path/to/202501.7.hex --port /dev/serial/by-id/EXACT_DEVICE --controller 'bench asset 44'`

2. Review `plan.json` and the four retained artifacts (`backup.bin`,
   `target.bin`, `bootloader.bin`, `eeprom.bin`). The plan binds checksums,
   exact software, asset/port, prerequisites, changed page addresses, before/
   after page digests and changed byte counts. The original backup is retained
   throughout; a new session refuses to overwrite it. Session directories are
   private; copy them safely before beginning.

   `python3 -m diagnostics.programming inspect --session PRIVATE_RUNTIME/programming-sessions/owner44`

   Start MCP with separate public and private roots:

   `python3 -m diagnostics.mcp --root VERIFIED_PACK --capture-root PRIVATE_RUNTIME`

   Store sessions only in that private runtime root. An immutable public source
   pack must never contain ECU backups, calibration or owner consent. Plan
   lookup rejects a runtime root inside a public pack. A deliberately private
   legacy catalog may instead be explicitly selected with `--root PRIVATE_RUNTIME`
   and no `--capture-root`; this fallback is not for public source-pack versions.

   AI/helper can call the read-only `diagnostic_programming_plan` tool with
   `session_name="owner44"`. It receives the plan/diff/checksums, state,
   simulator evidence and consent record. It cannot authorize, open/reset a
   port or execute a write. Ordinary diagnostic reads never import or call a
   programming execution operation.

3. Run the plan's packet simulator. This writes only scratch simulator memory
   and local evidence, never the connected ECU.

   `python3 -m diagnostics.programming simulate --session PRIVATE_RUNTIME/programming-sessions/owner44`

4. Authorize the exact reviewed plan locally. Type `PROGRAM <plan SHA-256>`
   at the prompt, replacing the bracketed description with the literal digest.
   Consent is durable and binds the owner, plan/artifacts/controller/port/mode,
   simulator evidence, executor version and exact durable state.

   `python3 -m diagnostics.programming authorize --session PRIVATE_RUNTIME/programming-sessions/owner44 --owner 'owner name'`

5. A distinct explicit live attempt begins only with the local `start` command,
   using exactly the prepared asset and stable port. Gates and the exclusive
   session lock are checked before the deferred serial connection opens.

   `python3 -m diagnostics.programming start --session PRIVATE_RUNTIME/programming-sessions/owner44 --port /dev/serial/by-id/EXACT_DEVICE --controller 'bench asset 44'`

Before writing, actual full memory must match the bound original backup.
Durable intent is fsynced before every page command; each page is read back
before progress is committed. No transport timeout is automatically retried.
Whole flash/EEPROM comparison precedes reset, then exact runtime `Q`/`S`
identity is required for completion. Application startup can itself use EEPROM;
the executor's unchanged-EEPROM guarantee covers programming through final
pre-reset verification, not arbitrary later application activity. Review the
calibration and operation on the isolated bench before reconnecting outputs.

## Interruption and local recovery

`prepared → writing → verifying → resetting → complete` is bounded by page
count and serial read/write timeouts. Failures retain `interrupted`, completed
page count, current uncertain page, retained per-page verified/uncertain sets, attempt and error. A killed process leaves its
fsynced in-progress state, which is treated as interrupted on explicit resume.
A completed session returns its retained result without replaying writes.
Fallback to another AI provider cannot accept or replay any programming action.

After a failure, keep outputs disconnected and preserve the session. Restore
stable power and stock reset/transport. Read the plan and state. A resume needs
new local consent: use `authorize --resume` and type
`RESTART FROM PAGE ZERO <plan SHA-256>`. Then issue the separate `resume`
command with the same session/port/controller options as `start`.

Resume resets the bootloader and reads actual memory. Previously verified pages must match target and untouched pages must match
the original backup. Only pages with a durable uncertain write intent may
contain torn bytes. Per-page evidence survives multiple interrupted restarts,
including an earlier failure when restarting a later interrupted attempt. EEPROM and bootloader
must remain exact. Unexpected changes stop the attempt. Once reconciled, the
source-specific recovery restarts all960 pages from zero, repeats whole
readback and post-reset identity validation. This is an explicitly reviewed
recovery rewrite, not replay triggered by a timeout or AI fallback. The same
source-compatible images permit a separately prepared reverse plan after a
completed update; there is no automatic rollback or EEPROM restore.

If stock reset cannot re-enter the intact bootloader, or bootloader/calibration
contents changed, do not improvise an unlock or arbitrary recovery write.
Retain the original backup for separate hardware service. Physical inability
to recover that ECU does not turn simulated success into physical validation.
