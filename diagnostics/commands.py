"""OBDb command identity and supported capture addressing.

Identity format checked against OBDb/vscode-obdb commandIdUtils.ts at
e009cf3bdfd6eb892c2a34a078643d7404e5acc8. This implements the documented
field mapping independently; it does not execute upstream TypeScript.
"""
import re


def filter_id(value):
    if not isinstance(value, dict) or set(value) - {"from", "to", "years"}:
        raise ValueError("Unsupported year filter")
    start, end, years = value.get("from"), value.get("to"), value.get("years", [])
    if not isinstance(years, list) or any(type(y) is not int for y in years):
        raise ValueError("Invalid filter years")
    if any(v is not None and type(v) is not int for v in (start, end)):
        raise ValueError("Invalid filter bound")
    parts = []
    if start is not None and end is not None and start < end:
        parts.append(f"{start}-{end}")
    else:
        if start is not None:
            parts.append(f"{start}-")
        if end is not None:
            parts.append(f"-{end}")
    parts.extend(str(y) for y in sorted(years))
    return ";".join(parts)


def identity(request):
    """Preserve every identity qualifier; unsupported transport fields fail."""
    command = request["cmd"]
    if not isinstance(command, dict) or len(command) != 1:
        raise ValueError("Expected one service/identifier")
    service, suffix = next(iter(command.items()))
    message = service + suffix
    if not re.fullmatch(r"[0-9A-F]+", message):
        raise ValueError("Invalid source request")
    header = request.get("hdr")
    receive = request.get("rax")
    if not isinstance(header, str) or not re.fullmatch(r"[0-9A-F]{3,8}", header):
        raise ValueError("Unknown source header")
    if receive is not None and (not isinstance(receive, str) or not re.fullmatch(r"[0-9A-F]{2,8}", receive)):
        raise ValueError("Unknown source receive filter")
    result = ".".join([header] + ([receive] if receive else []) + [message])
    props = []
    for field, short in (("tmo", "t"), ("eax", "e"), ("tst", "ta")):
        if field in request:
            val = request[field]
            if isinstance(val, str) and re.fullmatch(r"[0-9A-F]{1,2}", val):
                val = int(val, 16)
            if type(val) is not int or not 0 <= val <= 255:
                raise ValueError("Invalid source transport byte")
            props.append(f"{short}={val:02X}")
    if request.get("fcm1"):
        props.append("fc=1")
    if "proto" in request:
        if request["proto"] == "iso9141_2":
            props.append("p=9141-2")
        elif request["proto"] not in ("iso15765_4_11bit", "iso15765_4_29bit"):
            raise ValueError("Unsupported source protocol")
    if "pri" in request:
        val = request["pri"]
        if isinstance(val, str) and re.fullmatch(r"[0-9A-F]{1,2}", val):
            val = int(val, 16)
        if type(val) is not int or not 0 <= val <= 255:
            raise ValueError("Invalid CAN priority")
        props.append(f"c={val:02X}")
    if "filter" in request:
        props.append("f=" + filter_id(request["filter"]))
    for field in ("din", "dout"):
        if field in request:
            val = request[field]
            if isinstance(val, str) and re.fullmatch(r"[0-9A-F]{1,2}", val):
                val = int(val, 16)
            if type(val) is not int or not 0 <= val <= 255:
                raise ValueError("Invalid diagnostic level")
            props.append(f"{field}={val:02X}")
    return result + ("|" + ",".join(props) if props else "")


def capture_addressing(command_id):
    """Resolve explicit source addressing; no inferred receive CAN ID."""
    base, _, qualifiers = command_id.partition("|")
    pairs = [part.split("=", 1) for part in qualifiers.split(",")] if qualifiers else []
    if any(len(pair) != 2 for pair in pairs) or len({pair[0] for pair in pairs}) != len(pairs):
        raise ValueError("Malformed or duplicate addressing qualifier")
    props = dict(pairs)
    if set(props) - {"f", "fc", "t", "e", "ta", "c"} or "fc" in props and props["fc"] != "1":
        raise ValueError("Capture addressing/protocol qualifier is not implemented")
    if any(not re.fullmatch(r"[0-9A-F]{2}", props[k]) for k in ("t", "e", "ta", "c") if k in props):
        raise ValueError("Invalid source addressing byte")
    tokens = base.split(".")
    if len(tokens) == 2 and tokens[0] in ("7E0", "7DF", "DB33") and re.fullmatch(r"01[0-9A-F]{2}", tokens[1]) and not props:
        return {"protocol": 7 if tokens[0] == "DB33" else 6, "transmit_id": "18DB33F1" if tokens[0] == "DB33" else tokens[0], "receive_id": None, "request": tokens[1], "qualifiers": {}, "standard": True}
    if len(tokens) in (2, 3) and re.fullmatch(r"[0-9A-F]{3}", tokens[0]) and int(tokens[0], 16) <= 0x7FF:
        if len(tokens) == 3 and (not re.fullmatch(r"[0-9A-F]{3}", tokens[1]) or int(tokens[1], 16) > 0x7FF):
            raise ValueError("Invalid source receive CAN ID")
        if "c" in props or "ta" in props and "e" not in props:
            raise ValueError("Unsupported priority/tester qualifier for this address")
        result = {"protocol": 6, "transmit_id": tokens[0], "receive_id": tokens[1] if len(tokens) == 3 else None,
                  "request": tokens[-1], "qualifiers": props, "standard": False}
        if "e" in props:
            result.update(transmit_extension=int(props["e"], 16), receive_extension=int(props.get("ta", "F1"), 16))
        return result
    if len(tokens) == 3 and re.fullmatch(r"DA[0-9A-F]{2}", tokens[0]) and tokens[1] == tokens[0][-2:] and "e" not in props:
        priority, tester = props.get("c", "18"), props.get("ta", "F1")
        if int(priority, 16) > 0x1F:
            raise ValueError("CAN priority exceeds 29-bit identifier range")
        return {"protocol": 7, "transmit_id": priority + tokens[0] + tester, "receive_id": priority + "DA" + tester + tokens[1], "request": tokens[2], "qualifiers": props, "standard": False}
    raise ValueError("Unsupported capture addressing")
