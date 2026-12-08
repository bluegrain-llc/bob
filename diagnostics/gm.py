"""Compile PCM Logger PID conversions and inspect GM VPW recorded replies.

Uses the source's physical engine address (10) and tester address (F0).
The adapter supplies/removes the VPW CRC; this module never handles a bus.
"""
from contextlib import closing
import hashlib
import json
import re
import sqlite3
import xml.etree.ElementTree as ET

from . import expressions

STORAGE = {"uint8": (1, False), "int8": (1, True), "uint16": (2, False), "int16": (2, True)}
REVIEWED_SOURCES = {
    "Apps/UI/WindowsForms/PcmLogger/Parameters.Standard.xml": "cbedf3696e93138aedfe7f976e2f04481543dd8975236c48563c87f8d328c000",
    "Apps/PcmLibrary/Messages/Protocol.Logging.cs": "4efb981e9be9efb5bf8ef2a4a6b752405101db8dfe20a0eec4b35bbfa0a9bcbe",
}
REVIEWED_COMMIT = "742cdceaa4f68cd5b8bcd6da3f0bc1d045d63550"


def request(pid):
    if type(pid) is not int or not 0 <= pid <= 0xFFFF:
        raise ValueError("Expected a 16-bit GM PID")
    # The trailing 01 is present in PCM Hammer's VPW PID request. Do not
    # confuse this with the three-byte UDS ReadDataByIdentifier request.
    return {"header": "6C10F0", "payload": f"22{pid:04X}01", "message_without_crc": f"6C10F022{pid:04X}01",
            "crc": "Adapter must supply/check VPW CRC; not present in this message", "bus": "J1850_VPW",
            "live_vehicle_connection": False}


def compile_records(payload, provenance):
    for node in ET.fromstring(payload).findall("Parameter"):
        source = dict(node.attrib)
        conversions = [dict(c.attrib) for c in node.findall("Conversion")]
        issue = None
        try:
            if not re.fullmatch(r"[0-9A-Fa-f]{4}", source["pid"]):
                raise ValueError("Unsupported GM PID identifier")
            pid = int(source["pid"], 16)
            width, signed = STORAGE[source["storageType"]]
        except (ValueError, KeyError) as error:
            issue, pid, width, signed = str(error), None, None, None
        for conversion in conversions:
            try:
                if source.get("bitMapped", "").lower() == "true":
                    bit = int(source["bitIndex"])
                    labels = conversion["expression"].split(",")
                    if width is None or not 0 <= bit < width * 8 or len(labels) != 2 or any(not v or len(v) > 256 for v in labels):
                        raise ValueError("Unsupported source bit-label conversion")
                    conversion.update(kind="bit_label", bit_index=bit, true_label=labels[0], false_label=labels[1])
                else:
                    expressions.parse(conversion["expression"])
                    conversion["kind"] = "arithmetic"
                conversion["decoder_issue"] = None
            except (ValueError, KeyError) as error:
                conversion["decoder_issue"] = str(error)
        if any(c.get("units") == "kph" and c.get("expression", "").strip() == "x" for c in conversions):
            for conversion in conversions:
                if conversion.get("units") == "mph" and not conversion["decoder_issue"]:
                    # One international mile is exactly 1.609344 km. Preserve
                    # an inconsistent source formula, but do not execute it.
                    if abs(expressions.evaluate(conversion["expression"], 1) - 1 / 1.609344) > 1e-6 or expressions.evaluate(conversion["expression"], 0) != 0:
                        conversion["decoder_issue"] = "Source kph-to-mph conversion disagrees with the unit relationship; requires source review"
        definition = {"parameter": source, "conversions": conversions, "storage": {"byte_count": width, "signed": signed, "byte_order": "big"},
                      "source_os_ids": [c.get("id") for c in node.findall("OS")], "decoder_issue": issue,
                      "read_request": request(pid) if pid is not None else None, "healthy_reference": None,
                      "limits": "Source OS=all is within the upstream logger's controller scope, not every GM vehicle/year/ECU. VPW PID polling only; no RAM kernel, CAN translation or verified vehicle fitment. The separate explicit TCP reader is simulator-tested only."}
        yield {"kind": "gm_vpw_pid_metric", "scope": "GM:source_logger_controller_scope", "key": source["id"],
               "definition": definition, "provenance": provenance, "vehicle_verified": False}


def inspect(root, parameter, unit=None, os_id=None, response_without_crc=None):
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = [json.loads(row[0]) for row in db.execute("SELECT definition FROM records WHERE kind='gm_vpw_pid_metric' AND key=? LIMIT 2", (parameter,))]
    if len(rows) != 1:
        raise ValueError("No unique GM PID definition in the catalog")
    return inspect_definition(rows[0], unit, os_id, response_without_crc)


def inspect_definition(row, unit=None, os_id=None, response_without_crc=None):
    """Interpret one already source-validated definition without a catalog lookup."""
    definition = row["definition"]
    if definition["decoder_issue"]:
        raise ValueError(definition["decoder_issue"])
    if os_id is not None and (not isinstance(os_id, str) or not re.fullmatch(r"[0-9]{1,10}", os_id)):
        raise ValueError("Expected source GM operating-system ID as decimal text")
    allowed = definition["source_os_ids"]
    os_match = None if os_id is None else not allowed or "all" in allowed or os_id in allowed
    if os_match is False:
        raise ValueError("Operating-system ID disagrees with the source definition")
    result = {"source": row, "source_os_filter_match": os_match,
              "vehicle_controller_compatibility_established": False, "decoded": None, "crc_checked_by_this_module": False,
              "live_vehicle_connection": False}
    if response_without_crc is None:
        return result
    if not isinstance(response_without_crc, str) or len(response_without_crc) > 256:
        raise ValueError("Expected one short GM response message without CRC")
    data = bytes.fromhex(response_without_crc)
    prefix = bytes.fromhex("6CF01062" + definition["parameter"]["pid"])
    width = definition["storage"]["byte_count"]
    if not data.startswith(prefix) or len(data) != len(prefix) + width:
        raise ValueError("GM response header, PID echo or data length disagrees with the definition")
    conversion = select_conversion(definition, unit)
    raw = int.from_bytes(data[len(prefix):], "big", signed=definition["storage"]["signed"])
    if conversion["kind"] == "bit_label":
        value = bool(raw & (1 << conversion["bit_index"]))
        label = conversion["true_label"] if value else conversion["false_label"]
    else:
        value, label = expressions.evaluate(conversion["expression"], raw), None
    result["decoded"] = {"raw": raw, "value": value, "source_label": label, "source_numeric_value": raw if conversion["kind"] == "bit_label" else value,
                         "unit": conversion.get("units"), "source_expression": conversion["expression"],
                         "source_bitmapped": definition["parameter"].get("bitMapped"),
                         "healthy_assessment": None, "vehicle_verified": False}
    return result


def select_conversion(definition, unit):
    """Resolve a source conversion before connecting or transmitting."""
    choices = definition["conversions"]
    if unit is None:
        if len(choices) != 1:
            raise ValueError("Choose an exact source conversion unit")
        conversion = choices[0]
    else:
        selected = [c for c in choices if c.get("units") == unit]
        if len(selected) != 1:
            raise ValueError("No unique source conversion for the chosen unit")
        conversion = selected[0]
    if conversion["decoder_issue"]:
        raise ValueError(conversion["decoder_issue"])
    return conversion


def prepare_read(root, parameter, unit=None, os_id=None):
    """Source-bound candidate for one VPW read, never arbitrary PID/RAM input."""
    result = inspect(root, parameter, unit, os_id)
    row = result["source"]
    definition = row["definition"]
    select_conversion(definition, unit)
    folder = root / "references" / "PcmHammer--PcmHammer"
    meta = json.loads((folder / "metadata.json").read_text())
    if meta["repository"] != "PcmHammer/PcmHammer" or meta["commit"] != REVIEWED_COMMIT:
        raise ValueError("Unreviewed GM logger source revision")
    for path, expected in REVIEWED_SOURCES.items():
        if meta["hashes"].get(path) != expected or hashlib.sha256((folder / path).read_bytes()).hexdigest() != expected:
            raise ValueError("GM logger source hash requires review")
    source_path = "Apps/UI/WindowsForms/PcmLogger/Parameters.Standard.xml"
    source_rows = [r for r in compile_records((folder / source_path).read_bytes(), {}) if r["key"] == parameter]
    provenance = row["provenance"]
    if (len(source_rows) != 1 or source_rows[0]["definition"] != definition
            or provenance.get("repository") != meta["repository"] or provenance.get("commit") != REVIEWED_COMMIT
            or provenance.get("path") != source_path or provenance.get("sha256") != REVIEWED_SOURCES[source_path]
            or provenance.get("protocol_reference", {}).get("sha256") != REVIEWED_SOURCES["Apps/PcmLibrary/Messages/Protocol.Logging.cs"]):
        raise ValueError("GM catalog and reviewed logger source disagree; rebuild references")
    return result


def decode_elm_capture(root, text, parameter, unit=None, os_id=None):
    """Decode one ATH1 VPW PID capture, retaining CRC and reply ambiguity."""
    reference = inspect(root, parameter, unit, os_id)
    return decode_elm_definition(reference["source"], text, unit, os_id)


def decode_elm_definition(row, text, unit=None, os_id=None):
    """Reuse the exact VPW codec with a pinned packaged source definition."""
    from . import elm, gm_identity
    reference = inspect_definition(row, unit, os_id)
    definition = row["definition"]
    select_conversion(definition, unit)
    command = request(int(definition["parameter"]["pid"], 16))["payload"]
    if not isinstance(text, str) or len(text.encode()) > elm.MAX_REPLY:
        raise ValueError("Expected a bounded ELM capture")
    cleaned = "\n".join(line for line in text.replace("\r", "\n").replace(">", "\n").splitlines()
                        if line.strip().replace(" ", "").upper() != command)
    capture = elm.parse_response(cleaned, 2)
    expected = bytes.fromhex("62" + definition["parameter"]["pid"])
    for message in capture["messages"]:
        raw = bytes.fromhex(message["ecu"] + message["payload"])
        if gm_identity.j1850_crc(raw) != int(message["checksum_byte"], 16):
            raise ValueError("GM VPW response CRC disagrees")
        if message["ecu"] != "6CF010":
            raise ValueError("Unexpected GM VPW response header")
        message.update(checksum_checked_by_this_module=True, checksum_valid=True)
        payload = bytes.fromhex(message["payload"])
        if payload.startswith(b"\x7F\x22"):
            if len(payload) != 3:
                raise ValueError("Malformed GM PID negative response")
            message.update(status="negative_response", negative_response_code=f"{payload[2]:02X}")
        elif not payload.startswith(expected):
            message["status"] = "does_not_match_request"
        else:
            width = definition["storage"]["byte_count"]
            if len(payload) != len(expected) + width:
                raise ValueError("GM response data length disagrees with the definition")
            message.update(status="positive_response", response_without_crc=raw.hex().upper(),
                           raw_value=int.from_bytes(payload[len(expected):], "big", signed=definition["storage"]["signed"]))
            try:
                decoded = inspect_definition(row, unit, os_id, raw.hex())["decoded"]
            except ValueError as error:
                # A source formula can be undefined at a valid raw value (for
                # example a reciprocal at zero). Keep the validated frame;
                # an unavailable conversion is not a transport failure.
                message.update(decoded=None, conversion_issue=str(error))
            else:
                message.update(decoded=decoded, conversion_issue=None)
    messages = capture["messages"]
    status = messages[0]["status"] if len(messages) == 1 else "ambiguous_response" if messages else "no_data" if "NO DATA" in capture["adapter_messages"] else "no_response"
    return {"protocol": 2, "request": command, "source": reference["source"],
            "source_os_filter_match": reference["source_os_filter_match"], "status": status, "capture": capture,
            "decoded": messages[0].get("decoded") if len(messages) == 1 else None,
            "conversion_issue": messages[0].get("conversion_issue") if len(messages) == 1 else None,
            "crc_checked_by_this_module": bool(messages), "vehicle_verified": False,
            "physical_adapter_verified": False,
            "limits": "CRC/header/PID/length and source conversion checks only. Multiple replies have no selected value. Source OS filter agreement is not engine/model fitment or programming compatibility."}
