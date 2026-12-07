from contextlib import closing
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from diagnostics import catalog, elm, gm_identity, mcp


class GmIdentityTests(unittest.TestCase):
    source = b'''// case 999999: PCMInfo(PcmType.Wrong);
switch (osid) {
case 12593358: case 0012202088:
 PCMInfo(PcmType.P01); this.Description = "P01 Service No 12200411";
 this.ServiceNumber = 12200411; break;
case 12587603:
 PCMInfo(PcmType.P59); this.Description = "P59 Service No 12586243";
 this.ServiceNumber = 12589463; break;
case 1250001:
 PCMInfo(PcmType.P01);
 switch (something) {case 1: this.Description = "nested } case 123:";break;default:break;}
 break;
case 111111: if (unknown) PCMInfo(PcmType.P01); else PCMInfo(PcmType.P59); break;
case 222222: PCMInfo(PcmType.Undefined); break;
default: PCMInfo(PcmType.Undefined); break;
}
'''

    def database(self, root):
        folder = root / "source"
        catalog.save(folder / gm_identity.PATH, self.source)
        catalog.save(folder / "metadata.json", {"repository": gm_identity.REPOSITORY, "commit": "a" * 40,
                     "hashes": {gm_identity.PATH: hashlib.sha256(self.source).hexdigest()}})
        records = gm_identity.compile_records(folder)
        for osid, name in [("12593358", "P01_RAM"), ("12587603", "P59_RAM"), ("999999", "OTHER")]:
            records.append({"kind": "gm_ram_logger_parameter", "scope": "fixture", "key": name,
                            "definition": {"locations": [{"os": osid, "address": "0xFF0000"}]}})
        records.append({"kind": "gm_vpw_pid_metric", "scope": "fixture", "key": "generic",
                        "definition": {"source_os_ids": ["all"]}})
        with closing(sqlite3.connect(root / "references.sqlite3")) as db, db:
            db.execute("CREATE TABLE records(kind TEXT,key TEXT,definition TEXT)")
            db.executemany("INSERT INTO records VALUES(?,?,?)", [(r["kind"], r["key"], json.dumps(r)) for r in records])

    def response(self, value, block=0x0A, width=4):
        return "6CF0107C" + f"{block:02X}" + value.to_bytes(width, "big").hex()

    def test_source_parser_skips_comments_nested_cases_and_dynamic_mapping(self):
        records = {r["os_id"]: r for r in gm_identity.parse_os_cases(self.source)}
        self.assertEqual(len(records), 6)
        self.assertEqual(records["12593358"]["controller_family"], "P01")
        self.assertEqual(records["12202088"]["controller_family"], "P01")
        self.assertEqual(records["12587603"]["controller_family"], "P59")
        self.assertIn("source_description_and_service_number_disagree", records["12587603"]["issues"])
        self.assertIsNone(records["1250001"]["controller_family"])
        self.assertIsNone(records["111111"]["controller_family"])
        self.assertIn("source_explicitly_undefined_controller", records["222222"]["issues"])
        self.assertNotIn("999999", records)
        for bad in [b'switch(osid){case 1:break;case 1:break;}', b'switch(osid){case dynamic:break;}', b'switch(osid){case 1:break;']:
            with self.assertRaises(ValueError):
                gm_identity.parse_os_cases(bad)

    def test_property_messages_are_strictly_associated(self):
        self.assertEqual(gm_identity.request("os_id")["message_without_crc"], "6C10F03C0A")
        for width in [3, 4]:
            decoded = gm_identity.decode_property(self.response(12593358, width=width), "os_id")
            self.assertEqual(decoded["value"], 12593358)
            self.assertEqual(decoded["data_bytes"], width)
            self.assertFalse(decoded["crc_checked_here"])
        valid = self.response(12593358)
        for bad in [valid.replace("6CF010", "6CF011"), self.response(12593358, block=4), valid + "00", valid[:-4], "6CF0107F3C12"]:
            with self.assertRaises(ValueError):
                gm_identity.decode_property(bad, "os_id")

    def test_J1850_CRC_matches_published_AUTOSAR_codewords(self):
        for payload, expected in [("00000000", 0x59), ("F20183", 0x37), ("0FAA0055", 0x79),
                                  ("00FF5511", 0xB8), ("332255AABBCCDDEEFF", 0xCB), ("926B55", 0x8C), ("FFFFFFFF", 0x74)]:
            self.assertEqual(gm_identity.j1850_crc(bytes.fromhex(payload)), expected)
        self.assertEqual(gm_identity.j1850_crc(b"123456789"), 0x4B)

    def test_ELM_capture_verifies_CRC_and_preserves_ambiguity(self):
        raw = self.response(12593358)
        frame = raw + f"{gm_identity.j1850_crc(bytes.fromhex(raw)):02X}"
        result = gm_identity.decode_elm_capture("3C0A\r" + frame + "\r>")
        self.assertEqual(result["decoded"]["value"], 12593358)
        self.assertTrue(result["decoded"]["crc_checked_here"])
        self.assertEqual(result["response_without_crc"], raw.upper())
        multiple = gm_identity.decode_elm_capture(frame + "\n" + frame)
        self.assertEqual(multiple["status"], "ambiguous_response")
        self.assertIsNone(multiple["decoded"])
        self.assertEqual(gm_identity.decode_elm_capture("NO DATA")["status"], "no_data")
        bad = frame[:-2] + f"{int(frame[-2:],16)^1:02X}"
        with self.assertRaisesRegex(ValueError, "CRC"):
            gm_identity.decode_elm_capture(bad)
        other_header = "6CF011" + raw[6:]
        other_header += f"{gm_identity.j1850_crc(bytes.fromhex(other_header)):02X}"
        with self.assertRaisesRegex(ValueError, "header"):
            gm_identity.decode_elm_capture(other_header)
        wrong = self.response(9386530, 4)
        wrong += f"{gm_identity.j1850_crc(bytes.fromhex(wrong)):02X}"
        self.assertEqual(gm_identity.decode_elm_capture(wrong)["status"], "does_not_match_request")
        negative = "6CF0107F3C12"
        negative += f"{gm_identity.j1850_crc(bytes.fromhex(negative)):02X}"
        result = gm_identity.decode_elm_capture(negative)
        self.assertEqual(result["status"], "negative_response")
        self.assertEqual(result["capture"]["messages"][0]["negative_response_code"], "12")
        self.assertIsNone(result["decoded"])
        with self.assertRaisesRegex(ValueError, "bounded"):
            gm_identity.decode_elm_capture("3C0A\n" * (elm.MAX_REPLY // 5 + 1))

    def test_exact_os_binding_does_not_promote_all_filter_or_hardware_fitment(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            result = mcp.call("diagnostic_gm_controller", {"response_without_crc": self.response(12593358), "limit": 1}, root)
            self.assertEqual(result["source_controller_matches"][0]["definition"]["controller_family"], "P01")
            self.assertEqual(result["exact_os_logger_reference_count"], 1)
            self.assertEqual(result["exact_os_logger_references"][0]["source"]["key"], "P01_RAM")
            self.assertFalse(result["vehicle_engine_fitment_verified"])
            self.assertFalse(result["programming_supported"])
            conflict = gm_identity.inspect(root, os_id="12587603")
            self.assertIn("source_description_and_service_number_disagree", conflict["source_controller_matches"][0]["definition"]["issues"])
            self.assertEqual(gm_identity.inspect(root, os_id="1111111")["source_controller_matches"], [])
            with self.assertRaisesRegex(ValueError, "disagree"):
                gm_identity.inspect(root, os_id="12587603", response_without_crc=self.response(12593358))

    def test_fallback_requires_primary_sentinel_and_its_own_block(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            primary = self.response(0xFFFFFFFF)
            result = gm_identity.inspect(root, response_without_crc=primary)
            self.assertTrue(result["os_id_unavailable"])
            self.assertEqual(result["fallback_read_candidate"]["message_without_crc"], "6C10F03C0B")
            result = gm_identity.inspect(root, response_without_crc=primary, fallback_response_without_crc=self.response(12587603, 0x0B))
            self.assertEqual(result["os_id"], "12587603")
            self.assertEqual(result["decoded_primary"]["value"], 0xFFFFFFFF)
            self.assertEqual(result["decoded_fallback"]["block_id"], 0x0B)
            for args in [{"fallback_response_without_crc": self.response(12593358, 0x0B)},
                         {"response_without_crc": self.response(12593358), "fallback_response_without_crc": self.response(12587603, 0x0B)},
                         {"response_without_crc": primary, "fallback_response_without_crc": self.response(12593358, 0x04)}]:
                with self.assertRaises(ValueError):
                    gm_identity.inspect(root, **args)

    def test_hardware_and_calibration_blocks_do_not_become_os_ids(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for property, block in [("hardware_id", 4), ("calibration_id", 8), ("engine_calibration_id", 11)]:
                result = gm_identity.inspect(root, property=property, response_without_crc=self.response(12593358, block))
                self.assertIsNone(result["os_id"])
                self.assertEqual(result["source_controller_matches"], [])
                self.assertFalse(result["decoded_primary"]["measured_hardware_identity_established"])
            with self.assertRaises(ValueError):
                gm_identity.inspect(root, property="hardware_id", os_id="12593358")

    def test_import_checks_snapshot_hash(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.database(root)
            (root / "source" / gm_identity.PATH).write_bytes(self.source + b"// changed")
            with self.assertRaisesRegex(ValueError, "integrity"):
                gm_identity.compile_records(root / "source")
            folder = root / "source"
            catalog.save(folder / gm_identity.PATH, self.source)
            changed = next(iter(gm_identity.PROPERTY_SOURCES))
            catalog.save(folder / changed, b"changed property protocol")
            meta = json.loads((folder / "metadata.json").read_text())
            meta["hashes"][changed] = hashlib.sha256(b"changed property protocol").hexdigest()
            catalog.save(folder / "metadata.json", meta)
            # A self-consistent newer snapshot still needs layout review.
            with self.assertRaisesRegex(ValueError, "Reviewed GM property source changed"):
                gm_identity.compile_records(folder)


if __name__ == "__main__":
    unittest.main()
