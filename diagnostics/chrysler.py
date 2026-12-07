"""Offline references and captured CCD decoding for legacy Chrysler networks.

Source: GPL-3.0 ChryslerScanner at the registered 2021 revision. No upstream
program is executed. CCD broadcasts are not standard OBD PID responses. This
module does not open a scanner, send requests, implement SCI or program an ECU.
"""
from contextlib import closing
import hashlib
import json
from pathlib import Path
import re
import sqlite3

from .decode import decode_signal

REPOSITORY = "laszlodaniel/ChryslerScanner"
BASE = "GUI/ChryslerCCDSCIScanner/"
CCD_SHA256 = "1befcbe986421cfab15aab151e2e7d0ee8d359f28beb0291d898479499c594a4"
LAYOUTS = {"CCD.cs": "CCD", "SCIPCM.cs": "SCI_PCM", "SCITCM.cs": "SCI_TCM"}
ROWS = re.compile(r"row = MessageDatabase.NewRow\(\);(.*?)MessageDatabase.Rows.Add\(row\);", re.S)
DTC_ROWS = re.compile(r"row = (EngineDTC|TransmissionDTC).NewRow\(\);(.*?)\1.Rows.Add\(row\);", re.S)
FIELD = re.compile(r'row\["(id|length|parameterCount|description|unit)"\]\s*=\s*("(?:[^"\\]|\\.)*"|[^;\r\n]+);')

# Independently expressed source scales. Positions refer to payload only,
# excluding the CCD message ID and additive checksum. Source UI rounding is
# deliberately left to presentation; no normal operating ranges are inferred.
# Entries: id suffix, name, bit offset, bit length, multiplier, divisor, offset, unit.
METRICS = {
    0x0C: [("battery_voltage", "Battery voltage", 0, 8, .125, 1, 0, "volt"),
           ("oil_pressure", "Oil pressure", 8, 8, .5 * 6.894757, 1, 0, "kilopascal"),
           ("coolant_temperature", "Coolant temperature", 16, 8, 1, 1, -64, "celsius"),
           ("intake_air_temperature", "Intake air temperature", 24, 8, 1, 1, -64, "celsius")],
    0x24: [("speed_mph", "Vehicle speed (source mph byte)", 0, 8, 1, 1, 0, "mph"),
           ("speed_kmh", "Vehicle speed (source km/h byte)", 8, 8, 1, 1, 0, "km/h")],
    0x25: [("fuel_level", "Fuel tank level", 0, 8, .3922, 1, 0, "percent")],
    0x42: [("throttle_position", "Throttle position", 0, 8, .65, 1, 0, "percent"),
           ("cruise_set_speed", "Cruise set speed", 8, 8, 1, 1, 0, "km/h")],
    0x54: [("barometric_pressure", "Barometric pressure", 0, 8, .1217 * 25.4 * .133322368, 1, 0, "kilopascal"),
           ("temperature", "Temperature accompanying barometric pressure", 8, 8, 1, 1, -128, "celsius")],
    0x7B: [("outside_temperature", "Outside air temperature", 0, 8, 1, 1.8, -102 / 1.8, "celsius")],
    0x7E: [("ac_clutch", "A/C clutch relay bit", 7, 1, 1, 1, 0, "boolean")],
    0x83: [("outside_temperature", "Outside air temperature", 0, 8, 1, 1.8, -102 / 1.8, "celsius")],
    0x84: [("distance_increment", "Odometer/tripmeter distance increment", 8, 8, .000125 * 1.609344, 1, 0, "kilometer")],
    0x8C: [("coolant_temperature", "Coolant temperature", 0, 8, 1, 1, -128, "celsius"),
           ("intake_air_temperature", "Intake air temperature", 8, 8, 1, 1, -128, "celsius")],
    0xCE: [("odometer", "Vehicle distance/odometer", 0, 32, .000125 * 1.609344, 1, 0, "kilometer")],
    0xD4: [("battery_voltage", "Battery voltage", 0, 8, .0625, 1, 0, "volt"),
           ("charging_voltage", "Calculated charging voltage", 8, 8, .0625, 1, 0, "volt")],
    0xDA: [("mil_lamp", "MIL lamp state bit", 1, 1, 1, 1, 0, "boolean")],
    0xE4: [("engine_speed", "Engine speed", 0, 8, 32, 1, 0, "rpm"),
           ("map", "Intake manifold absolute pressure", 8, 8, .1217 * 25.4 * .133322368, 1, 0, "kilopascal")],
    0xEE: [("trip_distance", "Trip distance", 0, 24, .016 * 1.609344, 1, 0, "kilometer")],
}


def compile_records(payload, provenance):
    """Read literal row metadata; code and expressions are never executed."""
    path = provenance["path"]
    name = path.rsplit("/", 1)[-1]
    if name not in LAYOUTS:
        raise ValueError("Unsupported Chrysler source table")
    digest = hashlib.sha256(payload).hexdigest()
    if digest != provenance["sha256"]:
        raise ValueError("Chrysler source integrity failure")
    bus = LAYOUTS[name]
    text = payload.decode("utf-8-sig")
    records, seen = [], set()
    for block in ROWS.finditer(text):
        source_fields = dict(FIELD.findall(block.group(1)))
        fields = {}
        for key in ("id", "length", "parameterCount"):
            value = source_fields.get(key, "")
            if not re.fullmatch(r"0x[0-9A-Fa-f]+|[0-9]+", value):
                raise ValueError("Nonliteral Chrysler table field")
            fields[key] = int(value, 16 if value.startswith("0x") else 10)
        for key in ("description", "unit"):
            value = source_fields.get(key, "string.Empty")
            fields[key] = "" if value == "string.Empty" else json.loads(value)
            if not isinstance(fields[key], str):
                raise ValueError("Invalid Chrysler table string")
        identifier = fields["id"]
        if not 0 <= identifier <= 255 or not 1 <= fields["length"] <= 255 or not 0 <= fields["parameterCount"] <= 255 or identifier in seen:
            raise ValueError("Invalid or duplicate Chrysler source message")
        seen.add(identifier)
        key = f"{bus}:{identifier:02X}"
        origin = {**provenance, "line": text.count("\n", 0, block.start()) + 1}
        definition = {"bus": bus, "message_id": f"{identifier:02X}", "source_fields": fields,
                      "source_code_executed": False, "not_an_obd_pid_request": True,
                      "applicability": "Legacy ChryslerScanner source message layout only; exact year, engine and ECU fitment unknown",
                      "interface": "CCD/SCI-capable interface required for these buses; not an ELM AT command protocol",
                      "auto_execute": False}
        records.append({"kind": "chrysler_legacy_message", "scope": "Chrysler:" + bus, "key": key,
                        "definition": definition, "provenance": origin, "vehicle_verified": False})
        # Hard-coded scale review applies only to the exact inspected file.
        if bus != "CCD" or digest != CCD_SHA256:
            continue
        for suffix, label, start, length, mul, div, add, unit in METRICS.get(identifier, []):
            if start + length > (fields["length"] - 2) * 8:
                raise ValueError("CCD metric exceeds source message length")
            signal_id = f"CCD_{identifier:02X}_{suffix}"
            signal = {"id": signal_id, "name": label,
                      "fmt": {"bix": start, "len": length, "mul": mul, "div": div, "add": add, "unit": unit}}
            case = re.search(r"^ {20}case 0x" + f"{identifier:02X}" + r":", text, re.M)
            if case is None:
                raise ValueError("Missing inspected CCD decoder case")
            records.append({"kind": "chrysler_ccd_metric", "scope": "Chrysler:CCD", "key": signal_id,
                            "definition": {**definition, "signal": signal,
                                           "exact_frame_length": fields["length"], "checksum": "sum_ID_and_payload_mod_256",
                                           "value_presentation": "Unrounded source scale; source UI applies display rounding",
                                           "healthy_reference": None},
                            "provenance": {**origin, "decoder_line": text.count("\n", 0, case.start()) + 1},
                            "vehicle_verified": False})
    seen_dtcs = set()
    for block in DTC_ROWS.finditer(text):
        fields = dict(FIELD.findall(block.group(2)))
        code = fields.get("id", "")
        if not re.fullmatch(r"0x[0-9A-Fa-f]+|[0-9]+", code):
            raise ValueError("Nonliteral Chrysler fault identifier")
        identifier = int(code, 16 if code.startswith("0x") else 10)
        if not 0 <= identifier <= 255 or identifier in seen_dtcs:
            raise ValueError("Invalid or duplicate Chrysler fault identifier")
        expected_table = "EngineDTC" if bus == "SCI_PCM" else "TransmissionDTC" if bus == "SCI_TCM" else None
        if block.group(1) != expected_table:
            raise ValueError("Chrysler fault table disagrees with source module")
        seen_dtcs.add(identifier)
        description = json.loads(fields["description"])
        if not isinstance(description, str):
            raise ValueError("Invalid Chrysler fault description")
        records.append({"kind": "chrysler_legacy_dtc", "scope": "Chrysler:" + bus, "key": f"{bus}:{identifier:02X}",
                        "definition": {"code": f"{identifier:02X}", "description": description,
                                       "format": "Chrysler_source_one_byte_not_SAE_two_byte_or_UDS",
                                       "repair_diagnosis": None, "exact_vehicle_fitment": None},
                        "provenance": {**provenance, "line": text.count("\n", 0, block.start()) + 1},
                        "vehicle_verified": False})
    return records


def decode_recorded(root, frame):
    """Decode one complete CCD bus frame, without timestamp or scanner wrapper."""
    if not isinstance(frame, str) or not re.fullmatch(r"[0-9A-Fa-f ]{4,128}", frame):
        raise ValueError("Expected one hexadecimal CCD frame, including ID and checksum")
    data = bytes.fromhex(frame)
    if not 2 <= len(data) <= 32 or sum(data[:-1]) & 255 != data[-1]:
        raise ValueError("Invalid CCD frame length or additive checksum")
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = [json.loads(r[0]) for r in db.execute("SELECT definition FROM records WHERE kind=? AND key LIKE ? ORDER BY key", ("chrysler_ccd_metric", f"CCD_{data[0]:02X}_%"))]
    if any(len(data) != r["definition"]["exact_frame_length"] for r in rows):
        raise ValueError("CCD frame length disagrees with inspected source layout")
    metrics = [{**decode_signal(r["definition"]["signal"], data[1:-1]), "provenance": r["provenance"]} for r in rows]
    return {"bus": "CCD", "frame": data.hex().upper(), "message_id": f"{data[0]:02X}",
            "checksum_valid": True, "status": "source_decoded" if metrics else "no_supported_metric_definition",
            "metrics": metrics, "vehicle_verified": False, "healthy_assessment": None,
            "limits": "Supplied CCD frame only; not CAN/PCI/SCI, standard OBD or proof of exact vehicle fitment. No connection opened."}


if __name__ == "__main__":
    import argparse
    from .catalog import DEFAULT_ROOT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("frame")
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(decode_recorded(args.root, args.frame), indent=2))
