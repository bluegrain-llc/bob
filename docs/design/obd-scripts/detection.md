# Adapter detection and automatic basic reads

Status: proposed; [design index](README.md). This reproduces a convenient user
experience through standard discovery, not a claim that PolyDiag internals were
recovered or that every adapter is interchangeable.

## Select a physical target

Honor the saved target first. Otherwise use already authorized inventory: paired
Classic devices, explicitly permitted BLE discovery, configured Wi-Fi endpoint
or granted USB attachment. A single recognized candidate can be selected without
asking for a retail model. Multiple plausible physical devices require selection;
a connection failure never authorizes silently choosing another device.

Do not request permissions/pairing or alter Wi-Fi from script execution. Existing
[dongle setup](../dongle-setup.md) reconciles pending actions and consent. Remember
the successful target and package association, rechecking attachment identity and
compatibility on every connection.

## Select and confirm a package

Signed package metadata carries bounded declarative `identification` hints:
transport kinds, name prefixes, BLE advertised/service UUIDs, supported USB
VID/PID pairs and known adapter identification patterns. Limits: 32 hints per
package, strings at most 128 UTF-8 bytes, exact/prefix matching only; no downloaded
regex or executable code in native inventory matching. Public identifiers are
hints, not unique identity, firmware attestation or evidence of ECU support.

The catalog advertises only a bounded summary for finding compatible downloads;
after verification the package's signed metadata is authoritative. Cache a
successful association keyed by target, host and package digest. Rank compatible
candidates by previous success, exact service/USB evidence, name hint and generic
transport support. An equal best rank remains ambiguous. Do not let a newly
downloaded broad name match silently override a saved association.

One selected script performs its qualified identification/initialization flow.
The ELM family can handle tested ELM/STN variants inside that flow; successful
commands establish observed capabilities rather than trusting a reported product
name/version. Record adapter identity separately from the vehicle protocol.
Unrecognized replies stop with retained evidence. Do not cycle through unrelated
packages and repeat writes blindly. A new dialect needs fixtures and explicit
safe probing rules before automatic selection can include it.

Generic fallback is limited to transports/layouts actually known to the host:
arbitrary BLE devices do not have a universal serial GATT mapping, arbitrary USB
chips do not share the FTDI protocol, and Wi-Fi transport does not establish a
command language. BLE layout discovery is qualified against properties/UUIDs;
unknown layouts remain unsupported instead of guessed.

## Discover vehicle data

After the adapter is confirmed, its script initializes the supported automatic
vehicle protocol search. Shared diagnostics discover responding ECUs and their
advertised standard services/PID bitmaps. Read requested basic live values and
stored/pending/permanent faults only where supported, retaining ECU separation,
negative/partial replies and trace evidence. Make/model/year is unnecessary for
these standard reads; a missing reply is unavailable data, not zero or no faults.

Transport describes how bytes reach the adapter. Adapter hardware/firmware and
command language determine accessible vehicle buses/features. ECU protocol,
implemented services and app definitions determine available measurements. A BLE
adapter can expose the same standard data as a Classic/Wi-Fi variant, while
enhanced manufacturer diagnostics need additional evidenced definitions and
capabilities. Switching radio type alone does not add diagnostic depth.

## Acceptance evidence

Qualify the owner's actual VEEPEAK model/firmware and Android permissions with no
manual adapter-type or vehicle questionnaire after target authorization. Retain
the identification transcript, transport properties, automatic protocol result,
per-ECU live/fault outcomes and interruption behavior. Model names alone cannot
substitute for that physical session. Test ambiguity, saved-target failure,
unknown BLE layout, unsupported ECU and no-data recovery alongside the happy path.
