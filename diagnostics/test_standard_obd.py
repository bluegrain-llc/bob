import json
from pathlib import Path
import socket
import subprocess
import sys
import tempfile
import threading
import unittest

from diagnostics import captures, decode, elm, mcp, standard_obd as obd
from diagnostics.test_captures import OWNER, OTHER, document, encode


def event(request, text, protocol=6, **route):
    return {"observed_at": "2026-12-07T12:00:00Z", "protocol": protocol,
            "request": request, "text": text, **route}


class StandardOBDTests(unittest.TestCase):
    def test_every_bitmap_bit_and_terminal_boundary(self):
        for base in obd.BITMAP_PIDS:
            for bit in range(32):
                result = obd.decode_payload(f"41{base:02X}{1 << bit:08X}", base)
                pid = base + 32 - bit
                self.assertEqual(result["advertised_pids"], [f"{pid:02X}"] if pid <= 255 else [])
                self.assertEqual(result["advertised_pids"], decode.supported_pids(base, f"{1 << bit:08X}"))
                self.assertEqual(result["next_bitmap_pid"], f"{base + 32:02X}" if bit == 0 and base < 0xE0 else None)
                self.assertEqual(result["terminal_reserved_bit_set"], base == 0xE0 and bit == 0)
                self.assertIsNone(result["healthy_assessment"])
                self.assertFalse(result["catalog_ready"])

    def test_spark_readiness_and_unavailable_completion(self):
        result = obd.decode_payload("41018307FF00")
        self.assertTrue(result["MIL_commanded_on"])
        self.assertEqual(result["reported_emissions_DTC_count"], 3)
        self.assertEqual(result["monitor_layout"], "spark_ignition")
        monitors = {m["name"]: m for m in result["monitors"]}
        self.assertTrue(monitors["catalyst"]["complete"])
        self.assertEqual(monitors[None]["status"], "uninterpreted_bit_position")
        self.assertEqual(result["uninterpreted_set_positions"], ["C4/D4"])
        self.assertIsNone(result["inspection_pass"])
        result = obd.decode_payload("410100000001")
        self.assertEqual(result["monitors"][3]["status"], "not_supported")
        self.assertIsNone(result["monitors"][3]["complete"])
        self.assertTrue(result["monitors"][3]["unsupported_incomplete_bit_set"])
        self.assertEqual(result["supported_incomplete_monitors"], [])

    def test_compression_layout_continuous_bits_and_unknown_bits(self):
        result = obd.decode_payload("410100790303")
        self.assertEqual(result["monitor_layout"], "compression_ignition")
        monitors = {m["name"]: m for m in result["monitors"] if m["name"]}
        self.assertFalse(monitors["misfire"]["complete"])
        self.assertIsNone(monitors["fuel_system"]["complete"])
        self.assertFalse(monitors["nmhc_catalyst"]["complete"])
        self.assertFalse(monitors["nox_scr_aftertreatment"]["complete"])
        self.assertNotIn("catalyst", monitors)
        for compression in (False, True):
            names = obd.COMPRESSION if compression else obd.SPARK
            for bit, name in enumerate(names):
                result = obd.decode_payload(f"410100{8 if compression else 0:02X}{1 << bit:02X}{1 << bit:02X}")
                monitor = result["monitors"][bit + 3]
                self.assertEqual(monitor["name"], name)
                self.assertEqual(monitor["complete"], False if name else None)
                self.assertEqual(len(result["supported_incomplete_monitors"]), int(name is not None))
        self.assertTrue(obd.decode_payload("410100800000")["reserved_B7_set"])

    def test_malformed_wrong_service_PID_and_unreviewed_drive_cycle_rejected(self):
        for payload in ("4101000000", "41010000000000", "410C1AF80000", "414100000000", "490100000000", "7F010000", "4101zz000000", ""):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                obd.decode_payload(payload)
        with self.assertRaises(ValueError):
            obd.decode_payload("410000000000", 1)
        for pid in (True, 2, 0x41, 0x100):
            with self.assertRaises(ValueError):
                obd.decode_payload("7F0112", pid)
        self.assertEqual(obd.decode_payload("7F0178")["negative_response_code"], "78")

    def test_CAN_legacy_duplicates_negative_malformed_and_incomplete_stay_separate(self):
        text = ("7E8 06 41 00 80 10 00 01\n7E8 06 41 00 00 00 00 00\n"
                "7E9 03 7F 01 12\n7EA 03 41 20 00\n7EB 03 41 00 01\n"
                "7EC 10 0A 41 00 00 00 00 00")
        capture = obd.decode_input(6, text=text, requested_pid=0)["capture"]
        first, duplicate, negative, mismatch, malformed = capture["messages"]
        self.assertEqual(first["standard_observation"]["advertised_pids"], ["01", "0C", "20"])
        self.assertEqual(duplicate["standard_observation"]["advertised_pids"], [])
        self.assertEqual(negative["standard_observation"]["status"], "negative_response")
        self.assertIsNone(mismatch["standard_observation"])
        self.assertIsNone(malformed["standard_observation"])
        self.assertIn("standard_decode_issue", malformed)
        self.assertFalse(capture["capture_complete"])
        for protocol in range(1, 6):
            legacy = obd.decode_input(protocol, text="486B1041018307FF00AA", requested_pid=1)["capture"]["messages"][0]
            self.assertEqual(legacy["ecu"], "486B10")
            self.assertFalse(legacy["checksum_checked_by_this_module"])
            self.assertEqual(legacy["standard_observation"]["reported_emissions_DTC_count"], 3)
        for protocol in (7, 9):
            result = obd.decode_input(protocol, text="18DAF11006410080000000", requested_pid=0)
            self.assertEqual(result["capture"]["messages"][0]["ecu"], "18DAF110")
        result = obd.decode_input(6, text="758F106410080000000", requested_pid=0, receive_extension=0xF1)
        self.assertEqual(result["capture"]["messages"][0]["address_extension"], "F1")
        with self.assertRaises(ValueError):
            obd.decode_input(6, text="NO DATA")

    def test_retained_support_chain_is_per_ECU_and_route(self):
        doc = document()
        doc["events"] = [event("0100", "7E8 06 41 00 80 10 00 01\n7E9 06 41 00 00 08 00 00", transmit_id="7DF"),
                         event("0120", "7E8 06 41 20 80 00 00 00", transmit_id="7DF"),
                         event("0101", "7E8 06 41 01 83 07 01 01", transmit_id="7DF"),
                         event("0100", "7E8 06 41 00 00 00 00 00", transmit_id="7E0", receive_id="7E8")]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            summary = captures.retain(root, encode(doc))
            a = obd.retained_profile(root, OWNER, summary["capture_id"], 6, "7E8")
            b = obd.retained_profile(root, OWNER, summary["capture_id"], 6, "7E9")
            self.assertEqual(len(a["routes"]), 2)
            chain = a["routes"][0]["support_chain"]
            self.assertEqual(chain["status"], "reported_chain_end_reached")
            self.assertEqual(chain["advertised_pids"], ["01", "0C", "20", "21"])
            self.assertEqual(b["routes"][0]["support_chain"]["advertised_pids"], ["0D"])
            self.assertNotIn("0D", chain["advertised_pids"])
            self.assertTrue(a["raw_integrity_verified"])
            self.assertEqual(a["origin"], "simulator")
            self.assertFalse(a["catalog_ready"])
            preview = summary["event_previews"][2]["messages"][0]["standard_observation"]
            self.assertEqual(preview["supported_incomplete_monitors"], ["catalyst"])
            self.assertNotIn("reported_pids", summary["event_previews"][0]["messages"][0]["standard_observation"])
            self.assertEqual(captures.search(root, OWNER), [summary])

    def test_missing_repeated_malformed_out_of_order_and_incomplete_chain_evidence(self):
        cases = [
            ([event("0100", "7E8 06 41 00 00 00 00 01")], "missing_bitmap_observation"),
            ([event("0100", "7E8 06 41 00 00 00 00 00\n7E8 06 41 00 00 00 00 00")], "multiple_bitmap_replies_no_selection"),
            ([event("0100", "7E8 03 7F 01 11")], "bitmap_reply_not_decodable_positive"),
            ([event("0100", "7E8 03 41 00 00")], "bitmap_reply_not_decodable_positive"),
            ([event("0100", "7E8 06 41 00 00 00 00 00\n7E8 10 0A 41 00 00 00 00 00")], "incomplete_bitmap_reply"),
            ([event("0100", "NO DATA")], "no_selected_ECU_bitmap_reply"),
            ([event("0100", "7E8 06 41 00 00 00 00 00"), event("0100", "NO DATA")], "multiple_bitmap_requests_no_selection"),
            ([event("0120", "7E8 06 41 20 00 00 00 00"), event("0100", "7E8 06 41 00 00 00 00 01")], "bitmap_observations_out_of_chain_order"),
        ]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for events, expected in cases:
                with self.subTest(expected=expected):
                    doc = document()
                    doc["events"] = events + [event("0140", "7E8 10 0A 41 40 00 00 00 00"), event("0160", "NO DATA")]
                    summary = captures.retain(root, encode(doc))
                    result = obd.retained_profile(root, OWNER, summary["capture_id"], 6, "7E8")
                    self.assertEqual(result["routes"][0]["support_chain"]["status"], expected)
                    self.assertGreaterEqual(len(result["incomplete"]), 1)
                    self.assertGreaterEqual(len(result["events_without_selected_ECU_reply"]), 2)

    def test_retained_owner_extension_and_raw_integrity_checks(self):
        doc = document()
        doc["events"] = [event("0100", "758F106410080000000", receive_extension=0xF1)]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            summary = captures.retain(root, encode(doc))
            args = {"capture_id": summary["capture_id"], "protocol": 6, "ecu": "758", "receive_extension": 0xF1}
            result = mcp.call("diagnostic_capture_standard_profile", args, root, capture_owner=OWNER)
            self.assertEqual(result["routes"][0]["support_chain"]["advertised_pids"], ["01"])
            self.assertEqual(obd.retained_profile(root, OWNER, summary["capture_id"], 6, "758")["routes"], [])
            for override in (None, OTHER, "local"):
                with self.assertRaises(ValueError):
                    mcp.call("diagnostic_capture_standard_profile", args, root, capture_owner=override)
            with self.assertRaises(ValueError):
                mcp.call("diagnostic_capture_standard_profile", {**args, "owner": OTHER}, root, capture_owner=OWNER)
            (root / "captures" / (summary["capture_id"] + ".json")).write_bytes(b"{}")
            with self.assertRaisesRegex(ValueError, "integrity"):
                obd.retained_profile(root, OWNER, **args)

    def test_all_eight_ranges_are_bounded_and_no_sensor_support_is_assumed(self):
        doc = document()
        doc["events"] = [event(f"01{p:02X}", f"7E8 06 41 {p:02X} 00 00 00 01") for p in obd.BITMAP_PIDS]
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            summary = captures.retain(root, encode(doc))
            result = obd.retained_profile(root, OWNER, summary["capture_id"], 6, "7E8")
            chain = result["routes"][0]["support_chain"]
            self.assertEqual(chain["status"], "terminal_reserved_bit_set")
            self.assertNotIn("100", chain["advertised_pids"])
            self.assertNotIn("0C", chain["advertised_pids"])

    def test_MCP_decoder_stdio_uses_the_actual_registry(self):
        messages = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {}},
                    {"jsonrpc": "2.0", "method": "notifications/initialized"},
                    {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
                    {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "diagnostic_decode_standard_obd", "arguments": {"protocol": 2, "payload": "410183070101"}}}]
        proc = subprocess.run([sys.executable, "-m", "diagnostics.mcp"], input="\n".join(map(json.dumps, messages)) + "\n", text=True, capture_output=True, timeout=5)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        replies = [json.loads(line)["result"] for line in proc.stdout.splitlines()]
        self.assertEqual(len(replies[1]["tools"]), len(mcp.TOOLS))
        self.assertFalse(replies[2]["isError"])
        decoded = json.loads(replies[2]["content"][0]["text"])
        self.assertEqual(decoded["supported_incomplete_monitors"], ["catalyst"])


class StandardProfileAcquisitionTests(unittest.TestCase):
    def run_cli(self, protocol, replies, request="010C", extra=()):
        sequence = [(c, "OK") for c in ("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATTAF1", "ATSP0")]
        sequence += [("0100", "NO DATA"), ("ATDPN", f"A{protocol}")]
        for command, reply in replies:
            if protocol in elm.CAN_PROTOCOLS:
                sequence += [("ATSH7DF" if protocol in (6, 8) else "ATSH18DB33F1", "OK"), ("ATCRA", "OK")]
            sequence.append((command, reply))
        listener = socket.socket()
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        listener.settimeout(3)
        port = listener.getsockname()[1]
        errors, commands = [], []
        def serve():
            try:
                with listener, listener.accept()[0] as connection:
                    connection.settimeout(3)
                    for expected, reply in sequence:
                        raw = bytearray()
                        while not raw.endswith(b"\r"):
                            chunk = connection.recv(1)
                            if not chunk:
                                raise AssertionError("early close at " + expected)
                            raw.extend(chunk)
                        commands.append(raw[:-1].decode())
                        if commands[-1] != expected:
                            raise AssertionError((commands[-1], expected))
                        connection.sendall(reply.encode() + b"\r>")
                    self.assertEqual(connection.recv(1), b"")
            except Exception as error:
                errors.append(error)
        thread = threading.Thread(target=serve)
        thread.start()
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            proc = subprocess.run([sys.executable, "-m", "diagnostics.elm", "--root", str(root), "--host", "127.0.0.1", "--port", str(port), "--timeout", "1",
                "--request", request, "--save-capture", "--capture-standard-profile", "--capture-owner", OWNER,
                "--vehicle-ref", "simulator", "--dataset", "Toyota-Camry", "--year", "2000", *extra], text=True, capture_output=True, timeout=7)
            thread.join(4)
            self.assertFalse(thread.is_alive())
            self.assertEqual(errors, [])
            self.assertEqual(commands, [c for c, _ in sequence])
            self.assertEqual(proc.returncode, 0, proc.stderr)
            output = json.loads(proc.stdout)
            summary, events = captures.load(root, output["retained_capture"]["capture_id"], OWNER)
            self.assertEqual(summary["requests"], [r for r, _ in replies])
            self.assertFalse(summary["vehicle_verified"])
            self.assertEqual([e["observation"]["text"] for e in events], [t for _, t in replies])
            return output, summary

    def test_actual_CAN_CLI_continuation_from_one_of_two_ECUs_and_readiness(self):
        output, summary = self.run_cli(6, [("0100", "7E8 06 41 00 80 10 00 01\n7E9 06 41 00 00 08 00 00"),
            ("0120", "7E8 06 41 20 00 00 00 00"), ("0101", "7E8 06 41 01 83 07 01 01"), ("010C", "7E8 04 41 0C 1A F8")])
        self.assertEqual(len(output["standard_profile_readings"]), 3)
        self.assertEqual(summary["event_previews"][2]["messages"][0]["standard_observation"]["supported_incomplete_monitors"], ["catalyst"])

    def test_actual_legacy_CLI_and_existing_profile_request_is_not_repeated(self):
        output, summary = self.run_cli(2, [("0100", "486B10410080000000FA"), ("0101", "486B10410100070000AA")], request="0101")
        self.assertEqual(output["reading"]["request"], "0101")
        self.assertEqual(len(output["standard_profile_readings"]), 2)
        self.assertEqual(summary["event_previews"][1]["messages"][0]["standard_observation"]["MIL_commanded_on"], False)

    def test_actual_CLI_combines_calibration_profile_and_measurement_in_acquisition_order(self):
        output, summary = self.run_cli(6, [("0904", "7E8 03 49 04 00"), ("0906", "7E8 03 49 06 00"),
            ("0100", "7E8 06 41 00 80 00 00 00"), ("0101", "7E8 06 41 01 00 07 01 00"),
            ("010C", "7E8 04 41 0C 1A F8")], extra=("--capture-calibrations",))
        self.assertEqual(len(output["calibration_readings"]), 2)
        self.assertEqual(len(output["standard_profile_readings"]), 2)
        self.assertEqual(summary["requests"], ["0904", "0906", "0100", "0101", "010C"])

    def test_actual_CLI_does_not_follow_negative_malformed_or_missing_bitmap(self):
        for reply in ("7E8 03 7F 01 11", "7E8 03 41 00 80", "NO DATA", "7E8 10 0A 41 00 00 00 00 00"):
            with self.subTest(reply=reply):
                output, _ = self.run_cli(6, [("0100", reply)], request="0100")
                self.assertEqual(len(output["standard_profile_readings"]), 1)

    def test_actual_CLI_all_eight_blocks_and_no_reserved_overflow_request(self):
        replies = [(f"01{p:02X}", f"7E8 06 41 {p:02X} 00 00 00 01") for p in obd.BITMAP_PIDS]
        output, summary = self.run_cli(6, replies, request="01E0")
        self.assertEqual(len(output["standard_profile_readings"]), 8)
        self.assertEqual(summary["requests"][-1], "01E0")

    def test_CLI_profile_option_requires_capture_before_any_connection(self):
        proc = subprocess.run([sys.executable, "-m", "diagnostics.elm", "--host", "unresolvable.invalid", "--port", "1", "--capture-standard-profile"], text=True, capture_output=True, timeout=5)
        self.assertEqual(proc.returncode, 2)
        self.assertIn("requires --save-capture", proc.stderr)


if __name__ == "__main__":
    unittest.main()
