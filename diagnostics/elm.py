"""ELM327 read requests and header-aware response decoding.

Supports classic CAN normal/extended-address captures and legacy OBD headers.
Does not implement CAN FD, DoIP or ECU writes.
The TCP client is explicit and bounded; importing this module opens no device.
"""
import argparse
from datetime import datetime, timezone
import json
import math
from pathlib import Path
import re
import socket
import time

MAX_REPLY = 128 * 1024
CAN_PROTOCOLS = {6: 3, 7: 8, 8: 3, 9: 8}
READ_LENGTHS = {0x01: 2, 0x02: 3, 0x03: 1, 0x06: 2, 0x07: 1, 0x09: 2, 0x0A: 1, 0x21: 2, 0x22: 3}
ERRORS = ("UNABLE TO CONNECT", "CAN ERROR", "BUS ERROR", "BUS INIT: ERROR", "BUFFER FULL", "STOPPED", "DATA ERROR", "RX ERROR", "LV RESET", "?")


def request_bytes(value):
    if not isinstance(value, str) or not re.fullmatch(r"[0-9A-Fa-f ]{2,32}", value):
        raise ValueError("Expected one hexadecimal diagnostic request")
    data = bytes.fromhex(value)
    # One reviewed Toyota multi-local-ID read. Do not broadly allow arbitrary
    # longer services or concatenate unrelated requests.
    if not data or (READ_LENGTHS.get(data[0]) != len(data) and data != bytes.fromhex("21CED0CF")):
        raise ValueError("Unsupported read service or request length")
    return data


def protocol_number(value):
    if not isinstance(value, str):
        raise ValueError("Expected ELM protocol number")
    text = value.strip().upper()
    if text.startswith("A"):
        text = text[1:]
    if not re.fullmatch(r"[1-9]", text):
        raise ValueError("Unsupported or undetected ELM protocol")
    return int(text)


def parse_response(text, protocol, request=None, receive_extension=None):
    """Reassemble only complete responses, preserving ECU identity and raw bytes."""
    if not isinstance(text, str) or len(text.encode()) > MAX_REPLY or type(protocol) is not int or protocol not in range(1, 10):
        raise ValueError("Invalid response or unsupported protocol")
    if receive_extension is not None and (type(receive_extension) is not int or not 0 <= receive_extension <= 255 or protocol not in CAN_PROTOCOLS):
        raise ValueError("Expected a CAN receive extension byte")
    requested = request_bytes(request) if request is not None else None
    if ">" in text and text.partition(">")[2].strip():
        raise ValueError("Expected one ELM command response, not multiple prompt-delimited exchanges")
    echo = requested.hex().upper() if requested else None
    packets, statuses, pending = [], [], {}
    for raw_line in text.replace(">", "\n").replace("\r", "\n").splitlines():
        line = raw_line.strip().upper()
        if not line or line.replace(" ", "") == echo:
            continue
        if line in ("NO DATA", "OK", "BUS INIT: OK") or line.startswith("SEARCHING"):
            statuses.append(line)
            continue
        if any(error in line for error in ERRORS):
            raise ValueError("ELM adapter error: " + line)
        compact = "".join(line.split())
        if not re.fullmatch(r"[0-9A-F]+", compact):
            raise ValueError("Unrecognized ELM response line: " + line)
        if protocol in CAN_PROTOCOLS:
            header_length = CAN_PROTOCOLS[protocol]
            if len(compact) <= header_length or (len(compact) - header_length) % 2:
                raise ValueError("Missing CAN header or malformed data")
            ecu = compact[:header_length]
            if int(ecu, 16) > (0x7FF if header_length == 3 else 0x1FFFFFFF):
                raise ValueError("CAN ID outside protocol range")
            data = bytes.fromhex(compact[header_length:])
            if not 1 <= len(data) <= 8:
                raise ValueError("Expected a classic CAN frame with at most eight bytes")
            capacity = 8
            if receive_extension is not None:
                if len(data) < 2 or data[0] != receive_extension:
                    raise ValueError("CAN address extension does not match the requested receiver")
                data, capacity = data[1:], 7
            kind = data[0] >> 4
            if kind == 0:
                size = data[0] & 15
                if not 1 <= size < capacity or len(data) < size + 1 or ecu in pending:
                    raise ValueError("Invalid or overlapping ISO-TP single frame")
                packets.append({"ecu": ecu, "payload": data[1:size + 1].hex().upper(), "raw_frames": [line]})
            elif kind == 1:
                if len(data) != capacity or ecu in pending:
                    raise ValueError("Invalid or overlapping ISO-TP first frame")
                size = ((data[0] & 15) << 8) | data[1]
                if not capacity <= size <= 4095:
                    raise ValueError("Unsupported ISO-TP length")
                pending[ecu] = {"size": size, "data": bytearray(data[2:]), "next": 1, "frames": [line]}
            elif kind == 2:
                if ecu not in pending or data[0] & 15 != pending[ecu]["next"]:
                    raise ValueError("Missing or out-of-sequence ISO-TP frame")
                state = pending[ecu]
                remaining = state["size"] - len(state["data"])
                if len(data) < 2 or len(data) - 1 < min(remaining, capacity - 1):
                    raise ValueError("Truncated ISO-TP consecutive frame")
                state["data"].extend(data[1:])
                state["frames"].append(line)
                state["next"] = (state["next"] + 1) % 16
                if len(state["data"]) >= state["size"]:
                    packets.append({"ecu": ecu, "payload": bytes(state["data"][:state["size"]]).hex().upper(), "raw_frames": state["frames"]})
                    del pending[ecu]
            elif kind == 3:
                statuses.append("FLOW_CONTROL " + line)
            else:
                raise ValueError("Unsupported CAN PCI type")
        else:
            # ATH1 supplies header/CRC bytes. This module deliberately preserves
            # the complete header; the third byte alone is not a universal ECU ID.
            if len(compact) % 2:
                raise ValueError("Malformed legacy OBD response")
            data = bytes.fromhex(compact)
            if len(data) < 5:
                raise ValueError("Expected legacy header, payload and checksum")
            packets.append({"ecu": data[:3].hex().upper(), "payload": data[3:-1].hex().upper(),
                            "checksum_byte": f"{data[-1]:02X}", "checksum_checked_by_this_module": False,
                            "raw_frames": [line]})
    incomplete = [{"ecu": ecu, "expected_bytes": value["size"], "received_bytes": len(value["data"])} for ecu, value in pending.items()]
    for packet in packets:
        packet["protocol"] = protocol
        if receive_extension is not None:
            packet["address_extension"] = f"{receive_extension:02X}"
        if requested:
            payload = bytes.fromhex(packet["payload"])
            if payload[:2] == bytes([0x7F, requested[0]]):
                if len(payload) != 3:
                    if requested[0] in (2, 3, 7, 10):
                        packet.update(status="malformed_negative_response")
                        continue
                    raise ValueError("Malformed negative diagnostic response")
                packet.update(status="negative_response", negative_response_code=f"{payload[2]:02X}")
            else:
                expected = bytes([requested[0] + 0x40])
                if requested == bytes.fromhex("21CED0CF"):
                    # Combined Toyota reads echo later IDs at their section
                    # boundaries. The selected profile checks those sections.
                    expected += requested[1:2]
                elif requested[0] in (0x01, 0x06, 0x09, 0x21, 0x22):
                    expected += requested[1:]
                elif requested[0] == 0x02:
                    expected += requested[1:]
                if not payload.startswith(expected):
                    packet["status"] = "does_not_match_request"
                else:
                    packet["status"] = "positive_response"
                    if requested[0] in (0x01, 0x02, 0x21, 0x22):
                        packet["signal_bytes"] = payload[len(expected):].hex().upper()
    return {"messages": packets, "adapter_messages": statuses, "incomplete": incomplete,
            "capture_complete": not incomplete, "vehicle_verified": False}


class ELMClient:
    """One serial command at a time over an explicitly supplied TCP socket."""
    def __init__(self, connection, timeout=5):
        if type(timeout) not in (int, float) or not math.isfinite(timeout) or not 0 < timeout <= 30:
            raise ValueError("Timeout must be in (0,30] seconds")
        self.connection, self.timeout, self.protocol = connection, timeout, None
        self.closed = False
        self._custom_can_state = False
        self._custom_legacy_state = False
        self._tester_address = 0xF1

    def close(self):
        self.closed = True
        self.connection.close()

    def _exchange(self, command):
        if self.closed:
            raise ValueError("ELM connection is closed")
        deadline = time.monotonic() + self.timeout
        reply = bytearray()
        try:
            self.connection.settimeout(self.timeout)
            self.connection.sendall(command.encode("ascii") + b"\r")
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise TimeoutError("ELM command deadline expired")
                self.connection.settimeout(remaining)
                chunk = self.connection.recv(4096)
                if not chunk:
                    raise ConnectionError("ELM connection closed before its prompt")
                reply.extend(chunk)
                if len(reply) > MAX_REPLY:
                    raise ValueError("ELM reply exceeds limit")
                if b">" in reply:
                    body, tail = bytes(reply).split(b">", 1)
                    if tail.strip():
                        raise ValueError("Unsolicited bytes after ELM prompt")
                    text = body.decode("ascii", errors="strict")
                    lines = [line.strip() for line in text.replace("\r", "\n").splitlines() if line.strip() and line.strip().upper().replace(" ", "") != command.upper().replace(" ", "")]
                    if any(any(error in line.upper() for error in ERRORS) for line in lines):
                        raise ValueError("ELM adapter error: " + " ".join(lines))
                    return "\n".join(lines)
        except (OSError, ValueError, UnicodeError):
            # An expired/invalid exchange loses framing. Do not let its delayed
            # response be mistaken for the next command's response.
            self.close()
            raise

    def _configure(self, command):
        if self._exchange(command).strip().upper() != "OK":
            self.close()
            raise ValueError("Adapter did not acknowledge " + command)

    def _reset_configuration(self, protocol_command):
        self.protocol = None
        for command in ("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATTAF1", protocol_command):
            self._configure(command)
        self._custom_can_state, self._tester_address = False, 0xF1
        self._custom_legacy_state = False

    def initialize(self):
        self._reset_configuration("ATSP0")
        try:
            discovery = self._exchange("0100")
            self.protocol = protocol_number(self._exchange("ATDPN"))
            return parse_response(discovery, self.protocol, "0100")
        except (ValueError, TypeError):
            self.close()
            raise

    def read(self, request, transmit_id=None, receive_id=None, transmit_extension=None, receive_extension=None, force_flow_control=False):
        data = request_bytes(request)
        if self.protocol is None:
            raise ValueError("Initialize adapter first")
        if data[0] in (0x21, 0x22) and (transmit_id is None or receive_id is None):
            raise ValueError("Enhanced read requires explicit transmit and receive IDs")
        if type(force_flow_control) is not bool:
            raise ValueError("Expected a flow-control flag")
        extended = transmit_extension is not None or receive_extension is not None
        if extended and (any(type(v) is not int or not 0 <= v <= 255 for v in (transmit_extension, receive_extension)) or self.protocol not in (6, 8) or transmit_id is None or receive_id is None):
            raise ValueError("Extended read requires both extension bytes and explicit 11-bit CAN IDs")
        if force_flow_control and (self.protocol not in CAN_PROTOCOLS or transmit_id is None or receive_id is None):
            raise ValueError("Forced flow control requires explicit CAN transmit/receive IDs")
        if self.protocol in CAN_PROTOCOLS:
            width = CAN_PROTOCOLS[self.protocol]
            default = "7DF" if width == 3 else "18DB33F1"
            for value in (transmit_id, receive_id):
                if value is not None and (not isinstance(value, str) or not re.fullmatch(r"[0-9A-Fa-f]{" + str(width) + "}", value) or int(value, 16) > (0x7FF if width == 3 else 0x1FFFFFFF)):
                    raise ValueError("Invalid CAN address for selected protocol")
            tester_address = receive_extension if extended else 0xF1
            change_tester = tester_address != self._tester_address
            if change_tester:
                # ELM warns against changing TA on an active protocol. Close,
                # select the already detected protocol without SP's EEPROM write,
                # configure while inactive, then bypass standard OBD discovery.
                for command in ("ATPC", f"ATTP{self.protocol:X}", f"ATTA{tester_address:02X}"):
                    self._configure(command)
                self._tester_address = tester_address
            self._configure("ATSH" + (transmit_id or default).upper())
            self._configure("ATCRA" + (receive_id or "").upper())
            if self._custom_can_state:
                for command in ("ATCEA", "ATFCSM0"):
                    self._configure(command)
                self._custom_can_state = False
            if extended:
                self._configure(f"ATCEA{transmit_extension:02X}")
                self._custom_can_state = True
            if force_flow_control or extended:
                self._configure("ATFCSH" + transmit_id.upper())
                self._configure("ATFCSD" + (f"{transmit_extension:02X}" if extended else "") + "300000")
                self._configure("ATFCSM1")
                self._custom_can_state = True
            if change_tester:
                self._configure("ATBI")
        else:
            if transmit_id is not None or receive_id is not None or data[0] in (0x21, 0x22):
                raise ValueError("Custom legacy addressing is not implemented")
            if self._custom_legacy_state:
                if self.protocol != 2:
                    self.close()
                    raise ValueError("Legacy protocol changed during GM acquisition")
                # ATD restores the protocol's own functional header, receive
                # filtering and IFR defaults. Reapply framing, then try only
                # the previously detected VPW protocol without an immediate
                # EEPROM write (TP may still save a successful protocol under M1).
                self._reset_configuration("ATTP2")
                self.protocol = 2
        text = self._exchange(data.hex().upper())
        observed_at = datetime.now(timezone.utc).isoformat()
        try:
            result = parse_response(text, self.protocol, data.hex(), receive_extension)
        except (ValueError, TypeError):
            self.close()
            raise
        if receive_id is not None:
            if any(m["ecu"] != receive_id.upper() for m in result["messages"]):
                self.close()
                raise ValueError("Adapter returned an unexpected ECU despite receive filter")
        result["request"] = data.hex().upper()
        result["raw_elm_text"] = text
        result["observed_at"] = observed_at
        if data[0] == 0x06 and self.protocol not in CAN_PROTOCOLS:
            from . import legacy_mode06
            legacy_mode06.annotate(result, self.protocol, data[1])
        elif data[0] == 0x06:
            from . import mode06
            mode06.annotate(result, self.protocol, data[1])
        return result

    def read_standard_profile(self, **addressing):
        """Bounded Service 01 bitmap chain, then PID 01 only if advertised.

        Functional requests may reach several ECUs. Any positive continuation
        can trigger the next request; their capability claims remain separate.
        """
        from . import standard_obd
        readings, readiness_advertised = [], False
        for pid in standard_obd.BITMAP_PIDS:
            reading = self.read(f"01{pid:02X}", **addressing)
            standard_obd.annotate(reading, reading["request"])
            readings.append(reading)
            decoded = [m["standard_observation"] for m in reading["messages"]
                       if (m.get("standard_observation") or {}).get("status") == "positive_response"]
            if pid == 0:
                readiness_advertised = any("01" in d["advertised_pids"] for d in decoded)
            if not any(d["next_bitmap_pid"] is not None for d in decoded):
                break
        if readiness_advertised:
            reading = self.read("0101", **addressing)
            standard_obd.annotate(reading, reading["request"])
            readings.append(reading)
        return readings

    def read_gm_property(self, property="os_id"):
        """Explicit P01/P59-convention property read on detected low-speed VPW."""
        from . import gm_identity
        gm_identity.request(property)  # Validate before any adapter I/O.
        if self.protocol != 2:
            raise ValueError("GM property acquisition requires detected J1850 VPW protocol 2")
        for command in ("ATSH6C10F0", "ATSRF0", "ATIFR1", "ATIFRH"):
            self._configure(command)
        self._custom_legacy_state = True
        text = self._exchange(f"3C{gm_identity.PROPERTIES[property]:02X}")
        try:
            return gm_identity.decode_elm_capture(text, property)
        except (ValueError, TypeError):
            self.close()
            raise

    def read_gm_pid(self, root, parameter, unit=None, os_fallback=False):
        """Acquire OS evidence, then explicitly request one catalog VPW PID."""
        from . import gm, gm_identity
        if self.protocol != 2:
            raise ValueError("GM PID acquisition requires detected J1850 VPW protocol 2")
        if type(os_fallback) is not bool:
            raise ValueError("Expected an explicit GM OS fallback flag")
        candidate = gm.prepare_read(root, parameter, unit)  # No I/O on invalid source/unit.
        primary = self.read_gm_property("os_id")
        identity_reading, fallback = primary, None
        if (os_fallback and primary["status"] == "positive_response"
                and primary["decoded"]["value"] == 0xFFFFFFFF):
            fallback = self.read_gm_property("engine_calibration_id")
            identity_reading = fallback
        result = {"status": "metric_not_requested", "identity_reading": primary,
                  "fallback_identity_reading": fallback, "identity_reference": None,
                  "reading": None, "vehicle_verified": False, "physical_adapter_verified": False}
        if identity_reading["status"] != "positive_response" or identity_reading["decoded"]["value"] in (0, 0xFFFFFFFF):
            result["reason"] = "No unique usable OS response; no metric requested"
            return result
        kwargs = {"response_without_crc": primary["response_without_crc"]}
        if fallback:
            kwargs["fallback_response_without_crc"] = fallback["response_without_crc"]
        identity = gm_identity.inspect(root, **kwargs)
        result["identity_reference"] = identity
        matches = identity["source_controller_matches"]
        if len(matches) != 1 or matches[0]["definition"]["controller_family"] not in ("P01", "P59"):
            result["reason"] = "OS source mapping is not one reviewed P01/P59 candidate; no metric requested"
            return result
        try:
            candidate = gm.prepare_read(root, parameter, unit, identity["os_id"])
        except ValueError as error:
            result["reason"] = str(error)
            return result
        # read_gm_property already established the fixed header/receive/IFR
        # configuration. Do not dispatch this four-byte VPW payload through
        # the general CAN/OBD read-service allowlist.
        text = self._exchange(candidate["source"]["definition"]["read_request"]["payload"])
        try:
            result["reading"] = gm.decode_elm_capture(root, text, parameter, unit, identity["os_id"])
        except (ValueError, TypeError):
            self.close()
            raise
        result["status"] = "metric_requested"
        return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True)
    parser.add_argument("--port", type=int, required=True)
    reads = parser.add_mutually_exclusive_group()
    reads.add_argument("--request")
    from . import gm_identity
    reads.add_argument("--gm-property", choices=list(gm_identity.PROPERTIES))
    reads.add_argument("--gm-parameter")
    parser.add_argument("--gm-unit")
    parser.add_argument("--root", type=Path, default=None)
    parser.add_argument("--gm-os-fallback", action="store_true")
    parser.add_argument("--transmit-id")
    parser.add_argument("--receive-id")
    parser.add_argument("--transmit-extension", type=lambda value: int(value, 16))
    parser.add_argument("--receive-extension", type=lambda value: int(value, 16))
    parser.add_argument("--force-flow-control", action="store_true")
    parser.add_argument("--toyota-hybrid-profile", choices=["betsy-nhw20-14"], help="Explicitly interpret the selected Toyota read using the reviewed 14-block/INF layout")
    parser.add_argument("--timeout", type=float, default=5)
    parser.add_argument("--save-capture", action="store_true", help="Retain this explicit read as immutable vehicle-associated evidence")
    parser.add_argument("--capture-calibrations", action="store_true", help="With --save-capture, read CAN 0904/0906 before the selected request and retain all replies")
    parser.add_argument("--capture-standard-profile", action="store_true", help="With --save-capture, acquire advertised Service 01 bitmap ranges and PID 01 readiness; retain separate ECU replies")
    parser.add_argument("--capture-owner", default="local", help="local or the backend owner's UUID; never a token")
    parser.add_argument("--vehicle-ref")
    parser.add_argument("--dataset")
    parser.add_argument("--year", type=int)
    parser.add_argument("--engine")
    parser.add_argument("--drivetrain")
    args = parser.parse_args()
    from . import captures, catalog, gm, toyota_hybrid
    root = args.root or catalog.DEFAULT_ROOT
    if args.toyota_hybrid_profile:
        chosen = (args.request or "").upper()
        route = toyota_hybrid.REQUESTS.get(chosen)
        if (route is None or args.transmit_id != route[0] or args.receive_id != route[1]
                or args.transmit_extension is not None or args.receive_extension is not None):
            parser.error("Toyota profile requires its exact read and explicit unextended source route")
    if args.capture_calibrations and not args.save_capture:
        parser.error("--capture-calibrations requires --save-capture")
    if args.capture_standard_profile and not args.save_capture:
        parser.error("--capture-standard-profile requires --save-capture")
    vehicle = None
    if args.save_capture:
        if args.gm_property or args.gm_parameter:
            parser.error("Capture persistence for GM property/PID workflows is separate; omit --save-capture")
        if args.vehicle_ref is None or args.dataset is None or args.year is None:
            parser.error("--save-capture requires --vehicle-ref, --dataset and --year")
        vehicle = {"reference": args.vehicle_ref, "dataset": args.dataset, "year": args.year}
        vehicle.update({k: v for k, v in (("engine", args.engine), ("drivetrain", args.drivetrain)) if v is not None})
        # Validate supplied claims/owner before opening a connection. Actual
        # protocol, timestamp and response replace these placeholders.
        captures.compile_payload(json.dumps({"schema_version": 1, "owner": args.capture_owner,
            "origin": "local_reader_unverified", "vehicle": vehicle, "adapter": "ELM TCP reader; hardware identity unverified",
            "events": [{"observed_at": "2000-01-01T00:00:00Z", "protocol": 6, "request": args.request or "0100", "text": "NO DATA"}]}).encode())
    elif any(v is not None for v in (args.vehicle_ref, args.dataset, args.year, args.engine, args.drivetrain)) or args.capture_owner != "local":
        parser.error("Capture claim options require --save-capture")
    if args.gm_property or args.gm_parameter:
        if any((args.transmit_id, args.receive_id, args.transmit_extension is not None, args.receive_extension is not None, args.force_flow_control)):
            parser.error("GM reads use fixed VPW addressing; omit CAN options")
    else:
        request_bytes(args.request or "0100")
    if args.gm_os_fallback and args.gm_property != "os_id" and not args.gm_parameter:
        parser.error("--gm-os-fallback requires --gm-property os_id or --gm-parameter")
    if args.gm_unit and not args.gm_parameter:
        parser.error("--gm-unit requires --gm-parameter")
    if args.gm_parameter:
        gm.prepare_read(root, args.gm_parameter, args.gm_unit)
    if not 1 <= args.port <= 65535:
        parser.error("Port must be 1..65535")
    with socket.create_connection((args.host, args.port), timeout=args.timeout) as connection:
        client = ELMClient(connection, args.timeout)
        discovery = client.initialize()
        if args.gm_parameter:
            result = client.read_gm_pid(root, args.gm_parameter, args.gm_unit, args.gm_os_fallback)
            output = {"discovery": discovery, "reading": result}
        elif args.gm_property:
            result = client.read_gm_property(args.gm_property)
            fallback = None
            if args.gm_os_fallback and result["status"] == "positive_response" and result["decoded"]["value"] == 0xFFFFFFFF:
                fallback = client.read_gm_property("engine_calibration_id")
            output = {"discovery": discovery, "reading": result, "fallback_reading": fallback}
        else:
            calibration_readings = []
            if args.capture_calibrations:
                if client.protocol not in CAN_PROTOCOLS:
                    raise ValueError("Grouped calibration observations require CAN protocol 6..9; no legacy Mode 09 sequence is inferred")
                selected_request = request_bytes(args.request or "0100").hex().upper()
                for identity_request in ("0904", "0906"):
                    if identity_request != selected_request:
                        calibration_readings.append(client.read(identity_request, args.transmit_id, args.receive_id,
                            args.transmit_extension, args.receive_extension, args.force_flow_control))
            standard_readings = []
            if args.capture_standard_profile:
                standard_readings = client.read_standard_profile(transmit_id=args.transmit_id, receive_id=args.receive_id,
                    transmit_extension=args.transmit_extension, receive_extension=args.receive_extension,
                    force_flow_control=args.force_flow_control)
            readings = calibration_readings + standard_readings
            selected_request = request_bytes(args.request or "0100").hex().upper()
            result = next((r for r in standard_readings if r["request"] == selected_request), None)
            if result is None:
                result = client.read(selected_request, args.transmit_id, args.receive_id, args.transmit_extension, args.receive_extension, args.force_flow_control)
                readings.append(result)
            if args.toyota_hybrid_profile:
                toyota_hybrid.annotate(result, client.protocol, selected_request, args.transmit_id)
            output = {"discovery": discovery, "reading": result}
            if args.capture_calibrations:
                output["calibration_readings"] = calibration_readings
            if args.capture_standard_profile:
                output["standard_profile_readings"] = standard_readings
            if args.save_capture:
                events = []
                for reading in readings:
                    event = {"observed_at": reading["observed_at"], "protocol": client.protocol,
                             "request": reading["request"], "text": reading["raw_elm_text"]}
                    if client.protocol in CAN_PROTOCOLS:
                        event["transmit_id"] = (args.transmit_id or ("7DF" if CAN_PROTOCOLS[client.protocol] == 3 else "18DB33F1")).upper()
                    if args.receive_id is not None:
                        event["receive_id"] = args.receive_id.upper()
                    if args.receive_extension is not None:
                        event["receive_extension"] = args.receive_extension
                    if args.toyota_hybrid_profile and reading["request"] == selected_request:
                        event["decoder_profile"] = args.toyota_hybrid_profile
                    events.append(event)
                payload = {"schema_version": 1, "owner": args.capture_owner, "origin": "local_reader_unverified",
                           "vehicle": vehicle, "adapter": "ELM TCP reader; hardware identity unverified", "events": events}
                output["retained_capture"] = captures.retain(root, json.dumps(payload, ensure_ascii=False).encode())
    print(json.dumps(output, indent=2))


if __name__ == "__main__":
    main()
