import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import chrysler, mcp


def source_rows(rows):
    return "\n".join(f'''row = MessageDatabase.NewRow();
row["id"] = 0x{identifier:02X};
row["length"] = {length};
row["parameterCount"] = 1;
row["description"] = "Generated test message";
row["unit"] = string.Empty;
MessageDatabase.Rows.Add(row);
                    case 0x{identifier:02X}:
''' for identifier, length in rows).encode()


def provenance(payload, file="CCD.cs"):
    return {"repository": "test-generated", "commit": "0" * 40, "path": chrysler.BASE + file,
            "sha256": hashlib.sha256(payload).hexdigest(), "license": "test-generated"}


def frame(identifier, payload):
    data = bytes([identifier]) + bytes(payload)
    return (data + bytes([sum(data) & 255])).hex()


class ChryslerTests(unittest.TestCase):
    def make_database(self, root):
        data = source_rows([(0x0C, 6), (0x24, 4), (0x25, 3), (0x8C, 4), (0xCE, 6), (0xE4, 4)])
        with patch.object(chrysler, "CCD_SHA256", hashlib.sha256(data).hexdigest()):
            records = chrysler.compile_records(data, provenance(data))
        with sqlite3.connect(root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,key TEXT,definition TEXT)")
            db.executemany("INSERT INTO records VALUES(?,?,?)", [(r["kind"], r["key"], json.dumps(r)) for r in records])
        return records

    def test_metadata_does_not_make_unreviewed_source_scales_usable(self):
        data = source_rows([(0x0C, 6)])
        rows = chrysler.compile_records(data, provenance(data))
        self.assertEqual([r["kind"] for r in rows], ["chrysler_legacy_message"])
        self.assertFalse(rows[0]["definition"]["auto_execute"])
        self.assertIsNone(rows[0]["definition"].get("request"))
        with self.assertRaisesRegex(ValueError, "integrity"):
            chrysler.compile_records(data + b"changed", provenance(data))
        with self.assertRaisesRegex(ValueError, "duplicate"):
            chrysler.compile_records(data + data, provenance(data + data))
        data = data.replace(b'row["length"] = 6;', b'row["length"] = RunArbitraryCode();')
        with self.assertRaisesRegex(ValueError, "Nonliteral"):
            chrysler.compile_records(data, provenance(data))

    def test_module_specific_fault_codes_are_not_standard_obd_codes(self):
        data = b'''row = EngineDTC.NewRow();
row["id"] = 0x23;
row["description"] = "Generated fault description; details";
EngineDTC.Rows.Add(row);'''
        record = chrysler.compile_records(data, provenance(data, "SCIPCM.cs"))[0]
        self.assertEqual(record["kind"], "chrysler_legacy_dtc")
        self.assertEqual(record["key"], "SCI_PCM:23")
        self.assertEqual(record["definition"]["description"], "Generated fault description; details")
        self.assertIsNone(record["definition"]["repair_diagnosis"])
        with self.assertRaisesRegex(ValueError, "disagrees"):
            chrysler.compile_records(data, provenance(data, "SCITCM.cs"))

    def test_same_raw_temperature_uses_each_message_layout(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.make_database(root)
            a = mcp.call("diagnostic_chrysler_ccd", {"frame": frame(0x0C, [112, 100, 150, 100])}, root)
            values = {v["signal_id"]: v for v in a["metrics"]}
            self.assertEqual(values["CCD_0C_battery_voltage"]["value"], 14)
            self.assertAlmostEqual(values["CCD_0C_oil_pressure"]["value"], 344.73785)
            self.assertEqual(values["CCD_0C_coolant_temperature"]["value"], 86)
            b = chrysler.decode_recorded(root, frame(0x8C, [150, 100]))
            self.assertEqual([v["value"] for v in b["metrics"]], [22, -28])
            self.assertTrue(a["checksum_valid"])
            self.assertFalse(a["vehicle_verified"])
            self.assertIsNone(a["healthy_assessment"])

    def test_unsigned_distance_and_two_speed_units_are_preserved(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.make_database(root)
            distance = chrysler.decode_recorded(root, frame(0xCE, [255, 255, 255, 255]))["metrics"][0]
            self.assertEqual(distance["raw"], 0xFFFFFFFF)
            self.assertAlmostEqual(distance["value"], 0xFFFFFFFF * .000125 * 1.609344)
            speed = chrysler.decode_recorded(root, frame(0x24, [60, 97]))["metrics"]
            self.assertEqual([(v["unit"], v["value"]) for v in speed], [("km/h", 97), ("mph", 60)])
            level = chrysler.decode_recorded(root, frame(0x25, [255]))["metrics"][0]
            self.assertAlmostEqual(level["value"], 100.011)
            self.assertIsNone(level["healthy_assessment"])

    def test_bad_checksum_lengths_and_unsupported_frames_do_not_decode(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.make_database(root)
            good = frame(0xE4, [100, 200])
            rpm = chrysler.decode_recorded(root, good)
            self.assertEqual(rpm["metrics"][0]["value"], 3200)
            for bad in (good[:-2] + "00", frame(0xE4, [100]), frame(0xE4, [100, 200, 0]), "not hex", "010"):
                with self.subTest(bad=bad), self.assertRaises(ValueError):
                    chrysler.decode_recorded(root, bad)
            unknown = chrysler.decode_recorded(root, frame(0xB4, [0, 0]))
            self.assertEqual(unknown["status"], "no_supported_metric_definition")
            self.assertEqual(unknown["metrics"], [])


if __name__ == "__main__":
    unittest.main()
