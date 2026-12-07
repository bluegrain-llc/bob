import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from diagnostics import expressions, mcp, references, ssm

# Published RomRaider ssm_info.txt example; this is not a capture from our car.
DOC_INIT = "80F01039FFA2100F1B1440050573FAEB802BC102AA00100060CE54F8B0600000E00000000000DC000055100000020000000000000000000000000000001F"
XML = b'''<ecus><logprotocols><logprotocol type="SSM">
<ecu id="base" type="ssmbase">
 <parameter id="Engine Speed" offset="#000E" storagetype="uint16" expr="[value]/4" byte="1" bit="1" metric="RPM"/>
 <parameter id="Coolant Temperature" offset="#0008" storagetype="uint8" expr="[value]-40" byte="1" bit="7" metric="C"/>
 <parameter id="Battery Voltage" offset="#001C" storagetype="uint8" expr="[value]*8/100" byte="3" bit="8" metric="V"/>
</ecu>
<ecu id="base" type="ssmbase16" include="ssmbase">
 <parameter id="RAM example" offset="#20124" storagetype="uint8" expr="[value]" metric=""><alt offset="#20200"/></parameter>
</ecu>
<ecu id="1B14400505" name="MY01/02 Impreza 2.0 WRX (US)" type="AF423" include="ssmbase16"/>
<ecu id="1644500305" name="MY99/00 Impreza (EURO)" type="AE800" include="ssmbase"/>
<ecu id="1E12" name="Impreza (US)" type="partial" include="ssmbase"/>
</logprotocol></logprotocols></ecus>'''


def response(payload):
    body = bytes([0x80, 0xF0, 0x10, len(payload)]) + payload
    return (body + bytes([sum(body) & 255])).hex().upper()


class SSMTests(unittest.TestCase):
    def catalog(self, root):
        records = list(ssm.compile_records(XML, {"license": "test-generated", "url": "https://example.invalid/test"}))
        with sqlite3.connect(root / "references.sqlite3") as db:
            db.execute("CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,search_text TEXT,definition TEXT)")
            for row in records:
                encoded = json.dumps(row)
                db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (row["kind"], row["scope"], row["key"], encoded, encoded))
        return records

    def test_published_frames_and_single_shot_request(self):
        self.assertEqual(ssm.init_request(), "8010F001BF40")
        identity = ssm.init_response(DOC_INIT)
        self.assertEqual(identity["ecu_id"], "1B14400505")
        self.assertEqual(len(bytes.fromhex(identity["capability_bytes"])), 48)
        self.assertEqual(ssm.read_request([8, 28]), "8010F008A80000000800001C54")
        self.assertEqual(ssm.read_response("80F01003E87DB199", [8, 28]), {8: 125, 28: 177})
        for bad in (DOC_INIT[:-2] + "00", DOC_INIT + "00", "8010F001BF40", "80F01003E87D"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                ssm.init_response(bad)
        for addresses in ([], [8, 8], [True], [-1], [0x1000000], list(range(85))):
            with self.subTest(addresses=addresses), self.assertRaises(ValueError):
                ssm.read_request(addresses)
        with self.assertRaises(ValueError):
            ssm.read_response("80F01003E87DB199", [8])

    def test_exact_identity_inheritance_capabilities_and_ambiguous_ram(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            records = self.catalog(root)
            self.assertEqual(len(records), 4)
            result = mcp.call("diagnostic_ssm_profile", {"init_capture": DOC_INIT}, root)
            self.assertTrue(result["profile_found"])
            self.assertEqual(result["matching_profile_metric_records"], 4)
            rows = {r["definition"]["parameter"]["id"]: r for r in result["metrics"]}
            self.assertTrue(rows["Engine Speed"]["capability_advertised"])
            self.assertEqual(rows["Engine Speed"]["definition"]["source_claimed_model_years"], [2001, 2002])
            self.assertFalse(rows["Engine Speed"]["definition"]["year_applicability_verified"])
            issue = rows["Engine Speed"]["definition"]["model_year_claim_issues"][0]
            self.assertEqual(issue["source_claimed_year"], 2001)
            self.assertEqual(issue["status"], "contradicted_for_US_model_year")
            self.assertEqual(issue["review_id"], "subaru-impreza-US-2001-WRX-year-conflict")
            self.assertEqual(rows["Engine Speed"]["definition"]["addresses"], [14, 15])
            self.assertTrue(rows["Coolant Temperature"]["capability_advertised"])
            self.assertFalse(rows["RAM example"]["capability_advertised"])
            self.assertIsNone(rows["RAM example"]["definition"]["read_request"])
            self.assertIn("Alternate", rows["RAM example"]["definition"]["decoder_issue"])
            self.assertFalse(rows["Battery Voltage"]["live_read_performed"])
            # The primary evidence URL now legitimately contains %2F. %20 is
            # absent; treating its percent as a wildcard would match year 20xx.
            self.assertEqual(ssm.profile(root, DOC_INIT, "%20")["metrics"], [])
            self.assertTrue(references.search(root, "Impreza 2001 Coolant", "ssm_ecu_metric"))
            self.assertEqual(references.search(root, "Impreza 2004 Coolant", "ssm_ecu_metric"), [])
            payload = ssm.response_frame(DOC_INIT)
            unknown = response(payload[:4] + bytes.fromhex("FFFFFFFFFF") + payload[9:])
            self.assertFalse(ssm.profile(root, unknown)["profile_found"])

    def test_decode_uses_catalog_identity_and_capability_without_health_claim(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.catalog(root)
            arguments = {"init_capture": DOC_INIT, "parameter": "Coolant Temperature", "request_addresses": [8, 28], "response": "80F01003E87DB199"}
            result = mcp.call("diagnostic_ssm_decode", arguments, root)
            self.assertEqual(result["value"], 85)
            self.assertIsNone(result["healthy_assessment"])
            self.assertFalse(result["vehicle_verified"])
            self.assertEqual(result["provenance"]["license"], "test-generated")
            arguments["parameter"] = "Battery Voltage"
            self.assertAlmostEqual(mcp.call("diagnostic_ssm_decode", arguments, root)["value"], 14.16)
            arguments["parameter"] = "Engine Speed"
            with self.assertRaisesRegex(ValueError, "address"):
                mcp.call("diagnostic_ssm_decode", arguments, root)
            arguments["parameter"] = "Coolant Temperature"
            init = bytearray(ssm.response_frame(DOC_INIT))
            init[9] &= ~0x40
            arguments["init_capture"] = response(init)
            with self.assertRaisesRegex(ValueError, "capability"):
                mcp.call("diagnostic_ssm_decode", arguments, root)

    def test_inheritance_cycles_and_unknown_bases_fail(self):
        for xml in (XML.replace(b'include="ssmbase16"', b'include="absent"'), XML.replace(b'type="ssmbase">', b'type="ssmbase" include="ssmbase16">')):
            with self.assertRaises(ValueError):
                list(ssm.compile_records(xml, {}))


class ExpressionTests(unittest.TestCase):
    def test_restricted_arithmetic_and_rejection_of_code(self):
        self.assertEqual(expressions.evaluate("[value]/4", 8000), 2000)
        self.assertEqual(expressions.evaluate("(x-40)*9/5+32", 125), 185)
        self.assertEqual(expressions.evaluate("-x + +2", 5), -3)
        self.assertEqual(expressions.evaluate("x % 2", -5), -1)
        for expression in ("__import__('os').system('false')", "x.real", "[x][0]", "x**2", "x << 4", "True", "x/0", "GetLogParam('RPM')", "1e999", "y+1"):
            with self.subTest(expression=expression), self.assertRaises(ValueError):
                expressions.evaluate(expression, 1)


if __name__ == "__main__":
    unittest.main()
