# Detection and basic reads

Status: implemented standard ELM flow; no proprietary scanner implementation is included.

An explicit basic read uses a saved target first. Without one, native inventory can select exactly one matching paired Classic Bluetooth candidate using bundled name hints. Zero, multiple or truncated inventory results require deliberate selection. Failure of a saved target does not silently choose another dongle. Permission and pairing stay in native user flows.

The ELM script opens the target, selects a supported BLE layout when needed, establishes AT settings, requests automatic vehicle protocol (`ATSP0`), reads support (`0100`) and confirms the selected protocol (`ATDPN`). Native diagnostics discover responding ECU addresses and support bitmaps, then read supported standard values and stored/pending/permanent faults. Neither transport choice nor make/model/year is needed for these standard requests.

Finite basic reads and continuous monitoring can create an unassigned session when no car is selected. Car selection is recommended and stays in the separate Cars screen; adapter setup and acquisition never require car details. Finite snapshots use an explicit unassigned reference with no make/model/year claim. Existing sessions keep their original car snapshot even if the selected profile is edited or another car is selected. Later selection never relabels historical data. Native code keeps per-ECU identity, source/version evidence and incomplete/no-data distinctions; an empty fault reply is not proof of vehicle health.

The first package supports standard ELM-compatible command language over four compiled transports and the CX BLE mapping. Name matching is only a candidate hint; firmware behavior, adapter hardware, vehicle protocol, ECU support and available definitions determine diagnostic depth. No broad PolyDiag compatibility claim or copied proprietary scanner code is made. New families need fixtures, native-host qualification and affected physical hardware evidence before signing.
