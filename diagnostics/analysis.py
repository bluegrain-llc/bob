"""Offline analyses of supplied observations; no unsupported fault verdicts."""
import hashlib
import math
from pathlib import Path
import statistics


def number(value):
    if type(value) not in (int, float) or not math.isfinite(value):
        raise ValueError("A finite numeric measurement is required")
    return value


def battery_summary(cell_voltages, temperatures_c=None, pack_voltage=None, pack_current=None):
    if not isinstance(cell_voltages, list) or not cell_voltages:
        raise ValueError("A nonempty simultaneous cell-voltage snapshot is required")
    values = [number(v) for v in cell_voltages]
    if any(v < 0 for v in values):
        raise ValueError("Negative cell voltage")
    result = {"cell_count": len(values), "min_cell_v": min(values), "max_cell_v": max(values),
              "cell_spread_mv": (max(values) - min(values)) * 1000,
              "mean_cell_v": statistics.fmean(values),
              "min_cell_indices": [i for i, v in enumerate(values) if v == min(values)],
              "max_cell_indices": [i for i, v in enumerate(values) if v == max(values)],
              "index_base": 0, "health_verdict": None,
              "limits": "Cell/module interpretation, SOC, load and temperature context must come from the vehicle definition."}
    if temperatures_c is not None:
        if not isinstance(temperatures_c, list) or not temperatures_c:
            raise ValueError("Temperature snapshot must be nonempty")
        temps = [number(v) for v in temperatures_c]
        result["temperatures_c"] = {"min": min(temps), "max": max(temps), "spread": max(temps) - min(temps)}
    if pack_voltage is not None or pack_current is not None:
        if pack_voltage is None or pack_current is None:
            raise ValueError("Both pack voltage and current are required")
        result["signed_pack_power_kw"] = number(pack_voltage) * number(pack_current) / 1000
        result["power_sign"] = "Uses supplied current sign; source charge/discharge convention must be retained"
    return result


def energy_summary(samples, max_gap_seconds=60):
    """Trapezoid integrate seconds/kW. Positive is discharge by caller contract."""
    if not isinstance(samples, list) or len(samples) < 2 or len(samples) > 100000:
        raise ValueError("Expected 2..100000 samples")
    gap_limit = number(max_gap_seconds)
    if gap_limit <= 0:
        raise ValueError("Gap bound must be positive")
    points = [(number(s["seconds"]), number(s["power_kw"])) for s in samples]
    total = covered = 0.0
    gaps = []
    for (a, pa), (b, pb) in zip(points, points[1:]):
        delta = b - a
        if delta <= 0:
            raise ValueError("Samples must have strictly increasing timestamps")
        if delta > gap_limit:
            gaps.append({"from_seconds": a, "to_seconds": b})
            continue
        total += (pa + pb) / 2 * delta / 3600
        covered += delta
    return {"signed_net_energy_kwh": total, "covered_seconds": covered, "gaps": gaps,
            "current_convention": "positive discharge, negative charge, supplied by caller",
            "capacity_or_soh_estimate": None}


def compare_dtcs(before, after):
    for codes in (before, after):
        if not isinstance(codes, list) or any(not isinstance(c, str) for c in codes):
            raise ValueError("DTC lists must contain strings")
    a, b = set(before), set(after)
    return {"new": sorted(b - a), "no_longer_reported": sorted(a - b), "persistent": sorted(a & b),
            "repair_verified": False, "limits": "Compare the same ECU, DTC status and conditions; absence alone does not prove a repair."}


def inspect_firmware(path):
    """File identity only; never modifies or programs an ECU."""
    filename = Path(path)
    size = filename.stat().st_size
    if size > 64 * 1024 * 1024:
        raise ValueError("Firmware inspection limited to 64 MiB")
    digest = hashlib.sha256()
    with filename.open("rb") as f:
        while block := f.read(1024 * 1024):
            digest.update(block)
    return {"file": filename.name, "bytes": size, "sha256": digest.hexdigest(),
            "ecu_compatibility": "unknown", "manufacturer_signature_verified": False,
            "ecu_checksum_verified": False, "programming_supported": False}
