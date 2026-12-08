import hashlib
import json
from pathlib import Path
import socket
import sqlite3
import subprocess
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

from diagnostics import captures, mcp
from diagnostics.test_calibration_info import CAMRY_CAPTURE

OWNER = "11111111-1111-4111-8111-111111111111"
OTHER = "22222222-2222-4222-8222-222222222222"


def document(owner=OWNER):
    return {"schema_version": 1, "owner": owner, "origin": "simulator",
            "vehicle": {"reference": "car_100%", "dataset": "Toyota-Camry", "year": 2012, "engine": "2GR-FE", "drivetrain": "2WD"},
            "adapter": "Generated ELM observations, not physical vehicle evidence",
            "events": [{"observed_at": "2026-12-07T12:00:00Z", "protocol": 6, "request": "0904", "text": CAMRY_CAPTURE, "transmit_id": "7DF"},
                       {"observed_at": "2026-12-07T12:00:01Z", "protocol": 6, "request": "0906", "text": "7E9 07 49 06 01 89 AB CD EF"},
                       {"observed_at": "2026-12-07T12:00:02Z", "protocol": 6, "request": "010C", "text": "7E8 04 41 0C 1A F8"}]}


def encode(doc):
    return json.dumps(doc).encode()


class CaptureTests(unittest.TestCase):
    def test_capture_provenance_is_retained_and_not_replaced_by_current_decoder(self):
        doc = document()
        doc['provenance'] = dict(app_version='0.9.0', reader_sha256='a'*64, source_review_sha256='b'*64)
        _, summary, _ = captures.compile_payload(encode(doc))
        self.assertEqual(doc['provenance'], summary['capture_provenance_claim'])
        doc['provenance']['reader_sha256'] = 'not-a-hash'
        with self.assertRaises(ValueError):
            captures.compile_payload(encode(doc))

    def test_android_core_plan_matches_reviewed_requests_widths_and_retains_acquisition(self):
        from diagnostics.standard_core import REVIEW
        import re
        source = Path('android/app/src/main/java/com/bluegrain/garageaid/ObdPlan.kt').read_text()
        declared = re.findall(r'ObdMetric\("(01[0-9A-F]{2})", "[^"]+", ([12])\)', source)
        self.assertEqual({(r['id'], r['byte_width']) for r in REVIEW['metrics']},
                         {(request, int(width)) for request, width in declared})
        doc = document()
        plan = {'protocol': 6, 'ecu': '7E8', 'interrupted': False, 'results': [
            {'request': r['id'], 'status': 'support_unknown', 'event_index': None} for r in REVIEW['metrics']]}
        plan['results'][0] = {'request': '010C', 'status': 'reply_retained_unverified', 'event_index': 2}
        doc['acquisition'] = plan
        _, summary, _ = captures.compile_payload(encode(doc))
        self.assertEqual(plan, summary['acquisition_claim'])
        plan['results'][0]['event_index'] = 3
        with self.assertRaises(ValueError):
            captures.compile_payload(encode(doc))

    def test_setup_only_capture_preserves_unconfirmed_protocol_attempts(self):
        from diagnostics.standard_core import REVIEW
        doc = document()
        doc['events'] = []
        plan = {'protocol': 6, 'ecu': '7E8', 'interrupted': True, 'failure': 'The adapter timed out',
                'results': [{'request': r['id'], 'status': 'not_attempted', 'event_index': None} for r in REVIEW['metrics']],
                'setup_events': [{'observed_at': '2026-12-07T12:00:00Z', 'command': '0100', 'text': '7E8 06 41 00', 'complete': False}]}
        doc['acquisition'] = plan
        _, summary, events = captures.compile_payload(encode(doc))
        self.assertEqual([], events)
        self.assertEqual(0, summary['event_count'])
        self.assertEqual(1, summary['acquisition_claim']['setup_event_count'])
        self.assertNotIn('setup_events', summary['acquisition_claim'])
        plan['interrupted'] = False
        with self.assertRaises(ValueError):
            captures.compile_payload(encode(doc))
        plan['ecu'] = None
        plan['protocol'] = None
        _, summary, _ = captures.compile_payload(encode(doc))
        self.assertIsNone(summary['acquisition_claim']['ecu'])
        self.assertEqual(1, summary['acquisition_claim']['setup_event_count'])
        plan['results'][0]['status'] = 'unsupported'
        with self.assertRaises(ValueError):
            captures.compile_payload(encode(doc))

    def test_immutable_content_ID_keeps_ECUs_source_bytes_and_raw_metric_association(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            payload = encode(document())
            summary = captures.retain(root, payload)
            self.assertEqual(summary["capture_id"], hashlib.sha256(payload).hexdigest())
            self.assertEqual(captures.retain(root, payload), summary)
            self.assertEqual(len(list((root / "captures").glob("*.json"))), 1)
            self.assertEqual((root / "captures" / (summary["capture_id"] + ".json")).read_bytes(), payload)
            self.assertEqual((root / "captures" / (summary["capture_id"] + ".json")).stat().st_mode & 0o777, 0o600)
            self.assertEqual((root / "captures.sqlite3").stat().st_mode & 0o777, 0o600)
            self.assertEqual(summary["ECU_response_addresses"], ["7E8", "7E9"])
            self.assertFalse(summary["vehicle_verified"])
            self.assertFalse(summary["trusted_measurement_validation"])
            first = captures.inspect(root, OWNER, summary["capture_id"])
            self.assertTrue(first["raw_integrity_verified"])
            self.assertEqual(first["event"]["capture"]["messages"][0]["calibration_information"]["records"][0]["calibration_id"], "30677000")
            second = captures.inspect(root, OWNER, summary["capture_id"], 1)
            self.assertEqual(second["event"]["capture"]["messages"][0]["ecu"], "7E9")
            third = captures.inspect(root, OWNER, summary["capture_id"], 2)
            self.assertEqual(third["event"]["capture"]["messages"][0]["signal_bytes"], "1AF8")
            self.assertEqual(third["summary"]["metric_configuration_binding"], "not_established")
            self.assertEqual(captures.search(root, OWNER, query="car_100%", dataset="Toyota-Camry", year=2012), [summary])
            self.assertEqual(captures.search(root, OWNER, query="car_100_"), [])
            self.assertEqual(captures.search(root, OWNER, year=2013), [])

    def test_owner_isolation_and_distinct_contents_never_merge_vehicle_claims(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            first = captures.retain(root, encode(document()))
            second = captures.retain(root, encode(document(OTHER)))
            self.assertNotEqual(first["capture_id"], second["capture_id"])
            self.assertEqual(captures.search(root, OWNER), [first])
            self.assertEqual(captures.search(root, OTHER), [second])
            self.assertEqual(captures.search(root, "local"), [])
            with self.assertRaisesRegex(ValueError, "owner"):
                captures.inspect(root, OTHER, first["capture_id"])
            for capture_id in ("../" + first["capture_id"], first["capture_id"].upper(), "a" * 63):
                with self.assertRaises(ValueError):
                    captures.inspect(root, OWNER, capture_id)
            for index in (-1, 3, True):
                with self.assertRaises(ValueError):
                    captures.inspect(root, OWNER, first["capture_id"], index)

    def test_incomplete_malformed_negative_mismatched_and_legacy_observations_remain_explicit(self):
        doc = document()
        base = doc["events"][0]
        doc["events"] = [{**base, "text": CAMRY_CAPTURE.splitlines()[0]},
                         {**base, "text": "7E8 03 49 04 01\n7E9 03 7F 09 11\n7EA 03 49 06 00"},
                         {**base, "protocol": 2, "request": "010C", "text": "48 6B 10 41 0C 1A F8 00", "transmit_id": None}]
        doc["events"][2].pop("transmit_id")
        _, summary, events = captures.compile_payload(encode(doc))
        self.assertEqual(summary["complete_event_count"], 2)
        self.assertFalse(events[0]["capture"]["capture_complete"])
        malformed, negative, wrong = events[1]["capture"]["messages"]
        self.assertIn("calibration_decode_issue", malformed)
        self.assertIsNone(malformed["calibration_information"])
        self.assertEqual(negative["calibration_information"]["status"], "negative_response")
        self.assertEqual(wrong["status"], "does_not_match_request")
        self.assertNotIn("calibration_information", wrong)
        self.assertFalse(events[2]["capture"]["messages"][0]["checksum_checked_by_this_module"])

    def test_raw_and_index_corruption_are_detected_and_original_import_repairs_index(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            payload = encode(document())
            summary = captures.retain(root, payload)
            with sqlite3.connect(root / "captures.sqlite3") as db:
                db.execute("UPDATE captures SET summary='{}'")
            with self.assertRaisesRegex(ValueError, "index disagrees"):
                captures.search(root, OWNER)
            captures.retain(root, payload)
            self.assertEqual(captures.search(root, OWNER), [summary])
            path = root / "captures" / (summary["capture_id"] + ".json")
            path.write_bytes(payload + b" ")
            with self.assertRaisesRegex(ValueError, "integrity"):
                captures.inspect(root, OWNER, summary["capture_id"])
            with self.assertRaisesRegex(ValueError, "immutable"):
                captures.retain(root, payload)
            path.unlink()
            target = root / "outside.json"
            target.write_bytes(payload)
            path.symlink_to(target)
            with self.assertRaisesRegex(ValueError, "symlink"):
                captures.inspect(root, OWNER, summary["capture_id"])

    def test_index_failure_leaves_recoverable_immutable_bytes_without_duplicate_records(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            payload = encode(document())
            capture_id = hashlib.sha256(payload).hexdigest()
            with patch.object(captures.sqlite3, "connect", side_effect=sqlite3.OperationalError("simulated disk failure")):
                with self.assertRaises(sqlite3.OperationalError):
                    captures.retain(root, payload)
            self.assertEqual((root / "captures" / (capture_id + ".json")).read_bytes(), payload)
            captures.retain(root, payload)
            with sqlite3.connect(root / "captures.sqlite3") as db:
                self.assertEqual(db.execute("SELECT COUNT(*) FROM captures").fetchone()[0], 1)

    def test_invalid_claims_writes_duplicate_JSON_and_bad_addressing_fail_before_publication(self):
        bad = []
        for key, value in (("year", True), ("dataset", "../Toyota"), ("reference", "car\n1")):
            doc = document()
            doc["vehicle"][key] = value
            bad.append(encode(doc))
        for update in ({"owner": "test-token-secret"}, {"schema_version": True}, {"origin": "physically_verified"}, {"events": []}):
            bad.append(encode({**document(), **update}))
        for update in ({"request": "2701"}, {"receive_id": "7E9"}, {"protocol": True}, {"transmit_id": "800"}, {"receive_extension": True}, {"unexpected": "ignored?"}):
            doc = document()
            doc["events"][0].update(update)
            bad.append(encode(doc))
        bad += [b'{"owner":"local","owner":"local"}', b" " * (captures.MAX_INPUT + 1)]
        doc = document()
        doc["events"] = [doc["events"][0]] * 65
        bad.append(encode(doc))
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for payload in bad:
                with self.subTest(payload=payload[:100]), self.assertRaises(ValueError):
                    captures.retain(root, payload)
            self.assertEqual(list(root.iterdir()), [])

    def test_timestamps_require_timezone_and_preserve_source_order(self):
        for stamp in ("2026-12-07T12:00:00", "2026-13-07T12:00:00Z"):
            doc = document()
            doc["events"][1]["observed_at"] = stamp
            with self.subTest(stamp=stamp), self.assertRaises(ValueError):
                captures.compile_payload(encode(doc))
        doc = document()
        doc["events"][1]["observed_at"] = "2026-12-07T08:00:00-04:00"
        _, _, events = captures.compile_payload(encode(doc))
        self.assertEqual(events[1]["observation"]["observed_at"], "2026-12-07T08:00:00-04:00")
        doc["events"][1]["observed_at"] = "2026-12-07T11:59:00Z"
        _, summary, events = captures.compile_payload(encode(doc))
        self.assertFalse(summary["timestamps_nondecreasing_in_capture_order"])
        self.assertEqual(events[1]["observation"]["observed_at"], "2026-12-07T11:59:00Z")

    def test_MCP_requires_server_owner_and_rejects_caller_owner_override(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            summary = captures.retain(root, encode(document()))
            with self.assertRaisesRegex(ValueError, "disabled"):
                mcp.call("diagnostic_capture_search", {}, root)
            self.assertEqual(mcp.call("diagnostic_capture_search", {}, root, capture_owner=OTHER), [])
            self.assertEqual(mcp.call("diagnostic_capture_search", {}, root, capture_owner=OWNER), [summary])
            with self.assertRaisesRegex(ValueError, "Unexpected"):
                mcp.call("diagnostic_capture_search", {"owner": OTHER}, root, capture_owner=OWNER)
            request = {"capture_id": summary["capture_id"], "event_index": 1}
            self.assertEqual(mcp.call("diagnostic_capture_event", request, root, capture_owner=OWNER)["event"]["capture"]["messages"][0]["ecu"], "7E9")

    def test_large_event_previews_are_explicitly_truncated_and_detail_is_pageable(self):
        doc = document()
        doc["events"] = [doc["events"][1]]
        complete = [f"{0x600 + i:03X} 07 49 06 01 00 00 00 00" for i in range(45)]
        incomplete = [f"{0x650 + i:03X} 10 13 49 06 04 00 00 00" for i in range(45)]
        doc["events"][0]["text"] = "\n".join(complete + incomplete)
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            summary = captures.retain(root, encode(doc))
            preview = summary["event_previews"][0]
            self.assertEqual(preview["message_count"], 45)
            self.assertTrue(preview["messages_truncated"])
            self.assertEqual(len(preview["messages"]), 4)
            self.assertEqual(preview["incomplete_count"], 45)
            seen, partial = [], []
            for offset in (0, 20, 40):
                detail = captures.inspect(root, OWNER, summary["capture_id"], message_offset=offset)
                seen += [m["ecu"] for m in detail["event"]["capture"]["messages"]]
                partial += [m["ecu"] for m in detail["event"]["capture"]["incomplete"]]
                self.assertEqual(detail["next_message_offset"], offset + 20 if offset < 40 else None)
            self.assertEqual(seen, [f"{0x600 + i:03X}" for i in range(45)])
            self.assertEqual(partial, [f"{0x650 + i:03X}" for i in range(45)])
            with self.assertRaises(ValueError):
                captures.inspect(root, OWNER, summary["capture_id"], message_offset=45)
        doc = document()
        doc["events"] = [doc["events"][0]] * 9
        _, summary, _ = captures.compile_payload(encode(doc))
        self.assertEqual(len(summary["event_previews"]), 8)
        self.assertTrue(summary["event_previews_truncated"])

    def test_operator_CLI_import_and_owner_scoped_stdio_roundtrip(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "supplied.json"
            source.write_bytes(encode(document()))
            proc = subprocess.run([sys.executable, "-m", "diagnostics.captures", "--root", str(root), "import", str(source)], capture_output=True, text=True, check=True, timeout=5)
            summary = json.loads(proc.stdout)
            requests = [{"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {"protocolVersion": "2025-11-25"}},
                        {"jsonrpc": "2.0", "method": "notifications/initialized"},
                        {"jsonrpc": "2.0", "id": 2, "method": "tools/list"},
                        {"jsonrpc": "2.0", "id": 3, "method": "tools/call", "params": {"name": "diagnostic_capture_event", "arguments": {"capture_id": summary["capture_id"], "event_index": 2}}}]
            proc = subprocess.run([sys.executable, "-m", "diagnostics.mcp", "--root", str(root), "--capture-owner", OWNER], input="".join(json.dumps(r) + "\n" for r in requests), capture_output=True, text=True, check=True, timeout=5)
            replies = [json.loads(line)["result"] for line in proc.stdout.splitlines()]
            self.assertEqual(len(replies[1]["tools"]), len(mcp.TOOLS) + len(mcp.CAPTURE_TOOLS))
            self.assertFalse(replies[2]["isError"])
            self.assertEqual(json.loads(replies[2]["content"][0]["text"])["event"]["request_hex"], "010C")

    def test_explicit_ELM_CLI_read_saves_RAW_incomplete_and_legacy_events(self):
        for protocol, request, reply, complete, grouped in (
                (6, "0904", CAMRY_CAPTURE, True, False), (6, "0904", CAMRY_CAPTURE.splitlines()[0], False, False),
                (2, "010C", "48 6B 10 41 0C 1A F8 00", True, False),
                (6, "010C", "7E8 04 41 0C 1A F8", True, True), (6, "0904", CAMRY_CAPTURE, True, True),
                (2, "010C", "", False, True)):
            with self.subTest(protocol=protocol, complete=complete, grouped=grouped, request=request), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                sequence = [(c, "OK") for c in ("ATD", "ATE0", "ATL0", "ATS1", "ATH1", "ATCAF1", "ATCFC1", "ATTAF1", "ATSP0")]
                sequence += [("0100", "7E8 06 41 00 BE 3E B8 11" if protocol == 6 else "48 6B 10 41 00 BE 3E B8 11 FA"), ("ATDPN", "A" + str(protocol))]
                reads = [(request, reply)]
                if grouped:
                    reads = [(req, body) for req, body in (("0904", CAMRY_CAPTURE), ("0906", "7E9 07 49 06 01 89 AB CD EF")) if req != request] + reads if protocol == 6 else []
                for req, body in reads:
                    if protocol == 6:
                        sequence += [("ATSH7DF", "OK"), ("ATCRA", "OK")]
                    sequence.append((req, body))
                listener = socket.socket()
                listener.bind(("127.0.0.1", 0))
                listener.listen(1)
                listener.settimeout(3)
                port = listener.getsockname()[1]
                errors, received = [], []
                def serve():
                    try:
                        connection, _ = listener.accept()
                        with connection:
                            connection.settimeout(3)
                            for expected, response in sequence:
                                command = bytearray()
                                while not command.endswith(b"\r"):
                                    part = connection.recv(1)
                                    if not part:
                                        raise AssertionError("client closed")
                                    command.extend(part)
                                received.append(command[:-1].decode())
                                if received[-1] != expected:
                                    raise AssertionError((received[-1], expected))
                                connection.sendall((response + "\r>").encode())
                    except Exception as error:
                        errors.append(error)
                    finally:
                        listener.close()
                thread = threading.Thread(target=serve)
                thread.start()
                try:
                    proc = subprocess.run([sys.executable, "-m", "diagnostics.elm", "--host", "127.0.0.1", "--port", str(port), "--request", request, "--save-capture", "--capture-owner", OWNER, "--vehicle-ref", "test-car", "--dataset", "Toyota-Camry", "--year", "2012", "--root", str(root), *(["--capture-calibrations"] if grouped else [])], capture_output=True, text=True, timeout=5)
                finally:
                    thread.join(4)
                self.assertFalse(thread.is_alive())
                self.assertEqual(errors, [])
                self.assertEqual(received, [c for c, _ in sequence])
                if protocol == 2 and grouped:
                    self.assertNotEqual(proc.returncode, 0)
                    self.assertIn("require CAN", proc.stderr)
                    self.assertFalse((root / "captures.sqlite3").exists())
                    continue
                self.assertEqual(proc.returncode, 0, proc.stderr)
                output = json.loads(proc.stdout)
                detail = captures.inspect(root, OWNER, output["retained_capture"]["capture_id"], len(reads) - 1)
                self.assertEqual(detail["event"]["observation"]["text"], reply)
                self.assertEqual(detail["event"]["capture"]["capture_complete"], complete)
                self.assertEqual(detail["summary"]["requests"], [req for req, _ in reads])
                if grouped:
                    self.assertEqual(len(output["calibration_readings"]), len(reads) - 1)
                    self.assertEqual(detail["summary"]["ECU_response_addresses"], ["7E8", "7E9"])
                self.assertEqual(detail["summary"]["origin"], "local_reader_unverified")
                self.assertFalse(detail["summary"]["trusted_measurement_validation"])

    def test_ELM_invalid_capture_claims_rejected_before_connection(self):
        for extra in (["--save-capture"], ["--capture-calibrations"], ["--save-capture", "--vehicle-ref", "car", "--dataset", "Toyota-Camry", "--year", "1999"],
                      ["--vehicle-ref", "car"], ["--save-capture", "--vehicle-ref", "car", "--dataset", "Toyota-Camry", "--year", "2012", "--capture-owner", "secret-token"]):
            with self.subTest(extra=extra):
                proc = subprocess.run([sys.executable, "-m", "diagnostics.elm", "--host", "unresolvable.invalid", "--port", "1234", *extra], capture_output=True, text=True, timeout=5)
                self.assertNotEqual(proc.returncode, 0)
                self.assertNotIn("create_connection", proc.stderr)


if __name__ == "__main__":
    unittest.main()
