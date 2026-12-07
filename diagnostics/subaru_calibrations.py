"""Historical Subaru J2534 package facts, not firmware or flash instructions.

Fetch/extract uses Poppler tools. Runtime queries need only read-only SQLite.
The manufacturer PDF is archived by NHTSA; only factual table fields and DTC/
campaign identifiers are compiled. Problem-history prose is not redistributed.
"""
import argparse
from collections import Counter
from contextlib import closing
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import subprocess
import xml.etree.ElementTree as ET

from . import catalog

URL = "https://static.nhtsa.gov/odi/tsbs/2016/MC-10140522-9999.pdf"
PDF_SHA256 = "7134d24914b52d64a29332ed266c98f4f84726fd3cb5e73f2e2efd1ae973b816"
NAME = "MC-10140522-9999"
FOLDER = "manufacturer-references/subaru-j2534"
REVISION = "April 2016"
PAGES = 31
KIND = "manufacturer_calibration_package_reference"
MODELS = {"Legacy": "Subaru-Legacy", "Outback": "Subaru-Outback", "Forester": "Subaru-Forester",
          "Impreza": "Subaru-Impreza", "XV Crosstrek": "Subaru-Crosstrek"}
RECT = re.compile(r"M ([\d.]+) ([\d.]+) L ([\d.]+) ([\d.]+) L ([\d.]+) ([\d.]+) L ([\d.]+) ([\d.]+) Z")
FIELDS = ("unit", "year", "vehicle", "engine", "aspiration", "transmission", "specification", "pack_number", "history", "connector")


def table_cells(svg, words):
    """Use the actual vector grid, not nearest-row text or whitespace guesses."""
    xs, ys = set(), set()
    root = ET.fromstring(svg)
    for node in root.iter():
        match = RECT.match(node.get("d", ""))
        if not match or node.get("fill") != "rgb(0%, 0%, 0%)":
            continue
        values = list(map(float, match.groups()))
        x, y = values[::2], values[1::2]
        width, height = max(x) - min(x), max(y) - min(y)
        if width < 2 and height > 80:
            xs.add(round((min(x) + max(x)) / 2, 3))
        if width > 650 and height < 2:
            ys.add(round((min(y) + max(y)) / 2, 3))
    xs, ys = sorted(xs), sorted(ys)
    if len(xs) != 11 or not 3 <= len(ys) <= 100:
        raise ValueError("Unreviewed Subaru PDF table geometry")
    cells = [[[] for _ in FIELDS] for _ in range(len(ys) - 1)]
    for node in words:
        left, right, top, bottom = (float(node.get(k)) for k in ("xMin", "xMax", "yMin", "yMax"))
        x, y = (left + right) / 2, (top + bottom) / 2
        if not (ys[0] < y < ys[-1] and xs[0] < x < xs[-1]):
            continue  # title/footer outside the grid
        columns = [i for i in range(10) if xs[i] < x < xs[i + 1]]
        rows = [i for i in range(len(ys) - 1) if ys[i] < y < ys[i + 1]]
        if len(columns) != 1 or len(rows) != 1:
            raise ValueError("Ambiguous word position in Subaru table")
        col, row = columns[0], rows[0]
        if left < xs[col] - 1 or right > xs[col + 1] + 1 or top < ys[row] - 1 or bottom > ys[row + 1] + 1:
            raise ValueError("Subaru table word crosses a cell boundary")
        cells[row][col].append((round(top, 1), left, node.text or ""))
    rows = [dict(zip(FIELDS, (" ".join(w[2] for w in sorted(cell)) for cell in row))) for row in cells]
    if not rows or rows[0]["unit"] != "Affected Unit" or rows[0]["pack_number"] != "Pack Number":
        raise ValueError("Unexpected Subaru table header")
    return rows[1:]


def fact(row, page, index):
    """Convert field facts only; no prose or package-to-ROM-ID inference."""
    issues = []
    year_text = re.sub(r"\s+", "", row["year"])
    if re.fullmatch(r"20\d{2}(?:,20\d{2})*", year_text):
        years = [int(y) for y in year_text.split(",")]
        if len(set(years)) != len(years) or any(not 2000 <= y <= 2016 for y in years):
            raise ValueError("Unexpected Subaru package model years")
    else:
        years = []
        issues.append("source_has_no_model_year")
    engine = re.fullmatch(r"([1-6]\.\d)L", row["engine"])
    if engine is None:
        issues.append("source_has_no_engine_displacement")
    if row["aspiration"] not in ("Turbo", "non-Turbo"):
        issues.append("source_aspiration_unspecified")
    if not row["pack_number"]:
        issues.append("source_package_number_blank")
    elif not re.fullmatch(r"[A-Za-z0-9_-]{4,40}", row["pack_number"]):
        raise ValueError("Unexpected Subaru package number")
    # Exact code strings only: P030X is a source wildcard, never DTC P0300.
    codes = sorted(set(re.findall(r"\b[PCBU][0-3][0-9A-F]{3}\b", row["history"])))
    wildcards = sorted(set(re.findall(r"\b[PCBU][0-3][0-9A-FX*]{3}(?![0-9A-Z*])", row["history"])))
    wildcards = [c for c in wildcards if "X" in c or "*" in c]
    campaigns = sorted(set(re.findall(r"\bW[A-Z]{2}[- ]\d{2}\b", row["history"])))
    fields = {key: value for key, value in row.items() if key != "history"}
    specifications = [v.strip() for v in row["specification"].split(",")] if row["specification"] != "-" else []
    return {"source_fields": fields, "model_years": years, "priority_dataset": MODELS.get(row["vehicle"]),
            "engine_displacement_liters": float(engine[1]) if engine else None,
            "transmission_source_tokens": [v.strip() for v in row["transmission"].split(",")] if row["transmission"] != "-" else [],
            "specification_source_tokens": specifications,
            "explicit_Canada_only_source_specification": specifications == ["CANADA"],
            "market_verified_for_actual_vehicle": False,
            "historical_issue_DTC_identifiers": codes, "historical_issue_DTC_wildcards": wildcards,
            "historical_campaign_identifiers": campaigns, "source_page_one_based": page,
            "source_row_one_based_after_header": index, "issues": issues,
            "package_is_ECU_ROM_ID": False, "update_currentness_established": False,
            "metric_compatibility_established": False, "programming_supported": False,
            "limits": "Historical package listing, not installed ECU identification, current update eligibility, firmware bytes or a programming recipe. Pack Number must not be treated as SSM ROM ID, OBD calibration ID or interchangeable software. None in the connector column does not mean no pass-through interface is needed. Listed DTCs are historical issue references, not a diagnosis or promised repair."}


def fetch(root):
    folder = root / FOLDER
    path = folder / (NAME + ".pdf")
    if not path.exists():
        catalog.save(path, catalog.download(URL))
    if hashlib.sha256(path.read_bytes()).hexdigest() != PDF_SHA256:
        raise ValueError("Subaru calibration PDF changed; review required")
    bbox = folder / (NAME + ".bbox.html")
    subprocess.run(["pdftotext", "-bbox", str(path), str(bbox)], check=True, capture_output=True, timeout=30)
    doc = ET.fromstring(bbox.read_bytes())
    pages = [n for n in doc.iter() if n.tag.rsplit("}", 1)[-1] == "page"]
    if len(pages) != PAGES:
        raise ValueError("Unexpected Subaru PDF page count")
    facts, hashes = [], {path.name: PDF_SHA256, bbox.name: hashlib.sha256(bbox.read_bytes()).hexdigest()}
    for index, page in enumerate(pages, 1):
        svg = folder / f"page-{index:02d}.svg"
        subprocess.run(["pdftocairo", "-svg", "-f", str(index), "-l", str(index), str(path), str(svg)], check=True, capture_output=True, timeout=30)
        payload = svg.read_bytes()
        hashes[svg.name] = hashlib.sha256(payload).hexdigest()
        words = [n for n in page if n.tag.rsplit("}", 1)[-1] == "word"]
        for number, row in enumerate(table_cells(payload, words), 1):
            facts.append(fact(row, index, number))
    catalog.save(folder / "facts.json", {"facts": facts})
    hashes["facts.json"] = hashlib.sha256((folder / "facts.json").read_bytes()).hexdigest()
    catalog.save(folder / "snapshot.json", {"id": "subaru-j2534-package-reference", "url": URL, "revision": REVISION,
                 "pages": PAGES, "hashes": hashes, "facts": len(facts),
                 "reuse": "Independently extracted factual identifiers/configurations; no blanket PDF/prose/firmware redistribution license asserted",
                 "extractor": "Poppler pdftotext -bbox words assigned to actual vector grid cells from pdftocairo SVG"})
    return {"facts": len(facts), "counts_by_unit": dict(Counter(f["source_fields"]["unit"] for f in facts)),
            "pages": PAGES, "ready_targets_added": 0}


def records(root):
    folder = root / FOLDER
    snapshot = folder / "snapshot.json"
    if not snapshot.exists():
        return
    meta = json.loads(snapshot.read_text())
    if meta["url"] != URL or meta["revision"] != REVISION or meta["hashes"].get(NAME + ".pdf") != PDF_SHA256:
        raise ValueError("Unreviewed Subaru calibration snapshot")
    # Hash-check all extraction evidence; facts never silently outlive their PDF.
    for name, expected in meta["hashes"].items():
        if Path(name).name != name or hashlib.sha256((folder / name).read_bytes()).hexdigest() != expected:
            raise ValueError("Subaru package snapshot integrity failure")
    facts = json.loads((folder / "facts.json").read_text())["facts"]
    if len(facts) != meta["facts"]:
        raise ValueError("Subaru package fact count disagrees")
    for item in facts:
        yield {"kind": KIND, "scope": item["priority_dataset"] or "Subaru:" + item["source_fields"]["vehicle"],
               "key": f"subaru-2016-04:p{item['source_page_one_based']}:r{item['source_row_one_based_after_header']}",
               "definition": item, "vehicle_verified": False,
               "provenance": {"source_id": meta["id"], "url": URL, "revision": REVISION,
                              "sha256": PDF_SHA256, "fact_snapshot_sha256": meta["hashes"]["facts.json"],
                              "page_one_based": item["source_page_one_based"], "reuse": meta["reuse"]}}


def candidates(root, dataset, year, engine_liters=None, aspiration=None, transmission=None, specification=None, unit=None, pack_number=None, limit=20):
    if (dataset not in set(MODELS.values()) or type(year) is not int or not 2000 <= year <= 2026
            or type(limit) is not int or not 1 <= limit <= 100):
        raise ValueError("Invalid Subaru dataset, year or limit")
    if engine_liters is not None and (type(engine_liters) not in (int, float) or not 1 <= engine_liters <= 6):
        raise ValueError("Invalid engine displacement")
    filters = {"aspiration": aspiration, "transmission": transmission, "specification": specification, "unit": unit, "pack_number": pack_number}
    if any(not isinstance(v, str) or not 1 <= len(v) <= 64 for v in filters.values() if v is not None):
        raise ValueError("Expected exact source field text")
    rows = []
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? AND scope=? ORDER BY key", (KIND, dataset)):
            row = json.loads(raw)
            item = row["definition"]
            fields = item["source_fields"]
            if item["explicit_Canada_only_source_specification"] and specification != "CANADA":
                continue
            if year not in item["model_years"] or (engine_liters is not None and engine_liters != item["engine_displacement_liters"]):
                continue
            if any(value is not None and value != fields[field] for field, value in filters.items() if field not in ("transmission", "specification")):
                continue
            if transmission is not None and transmission not in item["transmission_source_tokens"]:
                continue
            if specification is not None and specification not in item["specification_source_tokens"]:
                continue
            rows.append(row)
    return {"dataset": dataset, "year": year, "candidate_count": len(rows), "candidates": rows[:limit], "truncated": len(rows) > limit,
            "unspecified_filters": [k for k, v in {"engine_liters": engine_liters, **filters}.items() if v is None],
            "installed_software_identity_established": False, "update_eligibility_established": False,
            "metric_compatibility_established": False, "programming_supported": False,
            "market_filter": "Explicit CANADA-only source specifications excluded unless specification=CANADA; unspecified market is not verified US fitment",
            "limits": "Exact historical table-field filters only. Multiple packages/revisions remain separate; no newest/superseding package or live vehicle match is inferred. No result is a snapshot/filter gap, not proof no update or vehicle exists."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("command", choices=["fetch"])
    args = parser.parse_args()
    print(json.dumps(fetch(args.root), indent=2))


if __name__ == "__main__":
    main()
