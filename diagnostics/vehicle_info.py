"""Explicit network lookups against documented US government APIs."""
from datetime import datetime, timezone
import json
import re
from urllib.parse import quote, urlencode

from .catalog import download


def lookup(kind, *, vin=None, year=None, make=None, model=None):
    if type(year) is not int or not 2000 <= year <= 2026:
        raise ValueError("A model year in the current catalog scope (2000..2026) is required")
    if kind == "vin":
        if not isinstance(vin, str) or not re.fullmatch(r"[A-HJ-NPR-Z0-9*]{5,17}", vin.upper()):
            raise ValueError("Expected a VIN or a documented partial VIN, without I/O/Q")
        url = "https://vpic.nhtsa.dot.gov/api/vehicles/DecodeVinValues/" + quote(vin.upper(), safe="") + "?" + urlencode({"format": "json", "modelyear": year})
        limits = "VIN data does not identify the installed ECU software or prove diagnostic compatibility. Inspect ErrorCode/ErrorText; partial decoding may be incomplete."
    elif kind in ("recalls", "complaints"):
        if any(not isinstance(v, str) or not 1 <= len(v) <= 100 for v in (make, model)):
            raise ValueError("Make and model are required")
        endpoint = "recalls/recallsByVehicle" if kind == "recalls" else "complaints/complaintsByVehicle"
        url = "https://api.nhtsa.gov/" + endpoint + "?" + urlencode({"make": make, "model": model, "modelYear": year})
        limits = "Model/year results are reference information. They do not establish an open recall for this VIN, a confirmed fault, or a verified repair."
    else:
        raise ValueError("Unknown lookup kind")
    body = json.loads(download(url))
    return {"kind": kind, "source_url": url, "fetched_at": datetime.now(timezone.utc).isoformat(),
            "provider": "NHTSA", "data": body, "limits": limits}
