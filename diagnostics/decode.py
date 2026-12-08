"""Decode explicitly supplied diagnostic payloads. No vehicle communication.

signal_bytes means only the signal-data bytes: CAN/ISO-TP framing and the
positive response service/PID/DID must already have been removed by a protocol
driver. Keeping this boundary explicit avoids silently shifting every metric.
"""
import math


def format_issue(signal):
    """Audit layout compatibility with synthetic bytes, not actual ECU data."""
    try:
        fmt = signal["fmt"]
        bits = fmt.get("bix", 0) + fmt["len"]
        if type(bits) is not int or not 1 <= bits <= 65536:
            return "layout_outside_offline_decoder_bound"
        decode_signal(signal, bytes((bits + 7) // 8))
        return None
    except (ValueError, TypeError, KeyError, OverflowError) as error:
        return str(error)


def decode_signal(signal, signal_bytes):
    payload = bytes.fromhex(signal_bytes) if isinstance(signal_bytes, str) else bytes(signal_bytes)
    if not isinstance(signal, dict) or not isinstance(signal.get("fmt"), dict):
        raise ValueError("Expected a signal format object")
    fmt = signal["fmt"]
    if "map" in fmt and not isinstance(fmt["map"], dict):
        raise ValueError("Expected an enumeration map object")
    allowed = {"len", "bix", "blsb", "sign", "mul", "div", "add", "min", "max", "nullmin", "nullmax", "unit", "map"}
    if set(fmt) - allowed:
        raise ValueError("Unsupported decoding fields: " + ", ".join(sorted(set(fmt) - allowed)))
    length, start = fmt["len"], fmt.get("bix", 0)
    if type(length) is not int or type(start) is not int or not 1 <= length <= 256 or start < 0:
        raise ValueError("Invalid bit layout")
    if start + length > len(payload) * 8:
        raise ValueError("Truncated signal data")
    if fmt.get("blsb"):
        if start % 8 or length % 8:
            raise ValueError("Unaligned little-endian layout is not supported")
        raw = int.from_bytes(payload[start // 8:(start + length) // 8], "little")
    else:
        raw = (int.from_bytes(payload, "big") >> (len(payload) * 8 - start - length)) & ((1 << length) - 1)
    if fmt.get("sign") and raw & (1 << (length - 1)):
        raw -= 1 << length
    for key in ("mul", "div", "add", "min", "max", "nullmin", "nullmax"):
        if key in fmt and (type(fmt[key]) not in (int, float) or not math.isfinite(fmt[key])):
            raise ValueError("Invalid scaling or range")
    if fmt.get("div", 1) == 0:
        raise ValueError("Zero divisor")
    numeric = raw * fmt.get("mul", 1) / fmt.get("div", 1) + fmt.get("add", 0)
    if not math.isfinite(numeric):
        raise ValueError("Nonfinite decoded value")
    null = ("nullmin" in fmt and numeric <= fmt["nullmin"]) or ("nullmax" in fmt and numeric >= fmt["nullmax"])
    out_of_encoding_range = ("min" in fmt and numeric < fmt["min"]) or ("max" in fmt and numeric > fmt["max"])
    return {"signal_id": signal.get("id"), "raw": raw, "value": None if null else numeric,
            "unit": fmt.get("unit"), "enumeration": None if null else fmt.get("map", {}).get(str(raw)),
            "status": "source_null" if null else "outside_source_encoding_range" if out_of_encoding_range else "decoded",
            "healthy_assessment": None, "vehicle_verified": False}


def decode_dtc_bytes(payload):
    """SAE two-byte DTC identifiers only, after response header removal."""
    data = bytes.fromhex(payload) if isinstance(payload, str) else bytes(payload)
    if len(data) % 2:
        raise ValueError("Truncated two-byte DTC")
    codes = []
    for a, b in zip(data[::2], data[1::2]):
        if a == b == 0:
            continue
        codes.append(f"{'PCBU'[a >> 6]}{(a >> 4) & 3}{a & 15:X}{b:02X}")
    return {"codes": codes, "description": None, "repair_diagnosis": None,
            "format": "SAE_two_byte_not_UDS_three_byte"}


def supported_pids(base, payload):
    data = bytes.fromhex(payload) if isinstance(payload, str) else bytes(payload)
    if type(base) is not int or base not in range(0, 225, 32) or len(data) != 4:
        raise ValueError("Expected a PID block base and exactly four bitmap bytes")
    bits = int.from_bytes(data, "big")
    # E0 covers E1..FF; its final bit cannot name a one-byte PID 100.
    return [f"{base + i + 1:02X}" for i in range(min(32, 255 - base)) if bits & (1 << (31 - i))]
