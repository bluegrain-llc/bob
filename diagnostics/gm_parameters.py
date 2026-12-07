"""Publisher-indexed GM diagnostic documents and reviewed MAF criteria.

Link labels and lexical DTC mentions are evidence locators, not executed
monitor definitions, enhanced PID requests or verified configuration bindings.
"""
from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
import hashlib
from html.parser import HTMLParser
import json
import math
from pathlib import Path
import re
import sqlite3
import subprocess
from urllib.parse import quote, urljoin, urlsplit, urlunsplit

from . import catalog

PINS = catalog.PACKAGE / "gm-parameter-pins.json"
CRITERIA = catalog.PACKAGE / "gm-parameter-criteria.json"
FOLDER = "manufacturer-references/gm-diagnostic-parameters"
LIMITS = ("Historical publisher index labels and DTC page mentions. An occurrence may be a primary "
          "fault row, dependency or other reference; its role is not inferred by the lexical index. "
          "RPO/displacement tokens are label candidates, not parsed model/engine/ECU fitment. "
          "A document link or absent code mention does not establish support or health. "
          "No enhanced PID/Mode06 ID, vehicle connection, active test or programming is inferred.")


class _Links(HTMLParser):
    def __init__(self):
        super().__init__()
        self.href, self.parts, self.links = None, [], []

    def handle_starttag(self, tag, attributes):
        if tag == "a":
            self.href, self.parts = dict(attributes).get("href"), []

    def handle_data(self, data):
        if self.href:
            self.parts.append(data)

    def handle_endtag(self, tag):
        if tag == "a" and self.href is not None:
            self.links.append((self.href, " ".join(" ".join(self.parts).split())))
            self.href, self.parts = None, []


def links(payload):
    parser = _Links()
    parser.feed(payload.decode("utf-8", errors="replace"))
    return parser.links


def canonical_url(base, href):
    parts = urlsplit(urljoin(base, href))
    if (parts.scheme != "https" or parts.netloc != "gsi.ext.gm.com" or
            not parts.path.startswith("/gmspo/mode6/") or parts.query):
        raise ValueError("Expected a publisher GM diagnostic-library URL")
    return urlunsplit((parts.scheme, parts.netloc, quote(parts.path, safe="/%$&()+,;:@-._~"), "", ""))


def _checked(root, item, text=False):
    name = item["text_file"] if text else item["file"]
    relative = Path(name)
    if relative.is_absolute() or ".." in relative.parts:
        raise ValueError("Invalid GM parameter evidence path")
    path = root / FOLDER / relative
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 32 * 1024 * 1024:
        raise ValueError("GM parameter evidence must be a bounded regular file")
    payload = path.read_bytes()
    if hashlib.sha256(payload).hexdigest() != item["text_sha256" if text else "sha256"]:
        raise ValueError("GM parameter evidence integrity failure")
    return payload


def _tokens(label, unit):
    prefix = label.split("/", 1)[0]
    return {"engine_rpo_candidates": sorted(set(re.findall(r"\bL[A-Z0-9]{2}\b", prefix))) if unit == "engine" else [],
            "engine_liters_candidates": sorted({float(v) for v in re.findall(r"\b(\d+\.\d+)\s*L\b", prefix)}) if unit == "engine" else []}


def records(root):
    if not (root / FOLDER / "index.html").exists():
        return
    pin_payload = PINS.read_bytes()
    pins = json.loads(pin_payload)
    if pins["schema_version"] != 1:
        raise ValueError("Unsupported GM parameter pin schema")
    _checked(root, pins["root"])
    pin_sha = hashlib.sha256(pin_payload).hexdigest()
    documents = {row["url"]: row for row in pins["documents"]}
    source_links, text_index = defaultdict(list), {}
    for url, document in documents.items():
        _checked(root, document)
        text = _checked(root, document, text=True).decode("utf-8")
        pages = text.split("\f")
        if pages[-1] == "":
            pages.pop()
        if len(pages) != document["text_pages"]:
            raise ValueError("GM parameter text page count disagrees with pins")
        mentions = defaultdict(list)
        for page, content in enumerate(pages, 1):
            for dtc in sorted(set(re.findall(r"\b[PCBU][0-3][0-9A-F]{3}\b", content))):
                mentions[dtc].append(page)
        years = sorted({int(y) for y in re.findall(r"\b(20\d{2})\b", pages[0][:600])}) if pages else []
        text_index[url] = {"DTC_mentions": dict(mentions), "text_pages": len(pages), "first_page_year_candidates": years}
    provenance = {"provider": "General Motors", "pin_file": PINS.name, "pin_sha256": pin_sha,
                  "captured_at": pins["captured_at"], "reuse": "Independently indexed facts and identifiers; copyrighted HTML/PDF code, boilerplate and prose not bundled"}
    for index in pins["indexes"]:
        payload = _checked(root, index)
        for ordinal, (href, label) in enumerate([(h, t) for h, t in links(payload) if ".pdf" in h.lower()], 1):
            url = canonical_url(index["url"], href)
            document = documents.get(url)
            text = text_index.get(url)
            key = f"GM-PARAM-APP-{index['source_year']}-{index['unit']}-{ordinal:03}"
            definition = {"year": index["source_year"], "index_category": index["unit"],
                          "source_application_label": label, **_tokens(label, index["unit"]),
                          "document_url": url, "document_retained": document is not None,
                          "document_key": _doc_key(url) if document else None,
                          "first_page_year_candidates": text["first_page_year_candidates"] if text else [],
                          "index_year_missing_from_first_page_candidates": bool(text and text["first_page_year_candidates"] and index["source_year"] not in text["first_page_year_candidates"]),
                          "scope_selection_status": "publisher_label_candidate_only",
                          "vehicle_engine_ECU_binding_verified": False, "limits": LIMITS}
            row = {"kind": "gm_diagnostic_application_reference", "scope": f"GM:{index['source_year']}:{index['unit']}",
                   "key": key, "definition": definition, "vehicle_verified": False,
                   "provenance": {**provenance, "url": index["url"], "sha256": index["sha256"],
                                  "index_file": index["file"], "PDF_link_ordinal_one_based": ordinal}}
            source_links[url].append({"reference_key": key, "year": index["source_year"],
                                      "index_category": index["unit"], "source_application_label": label})
            yield row
    for url, document in documents.items():
        text = text_index[url]
        key = _doc_key(url)
        source = {**provenance, "url": url, "sha256": document["sha256"], "text_sha256": document["text_sha256"]}
        yield {"kind": "gm_diagnostic_document_reference", "scope": "GM:diagnostic-parameters", "key": key,
               "definition": {"source_index_claims": source_links[url], "text_pages": text["text_pages"],
                              "first_page_year_candidates": text["first_page_year_candidates"],
                              "DTCs_mentioned_in_text": sorted(text["DTC_mentions"]), "criteria_extracted": False,
                              "vehicle_engine_ECU_binding_verified": False, "limits": LIMITS},
               "provenance": source, "vehicle_verified": False}
        for dtc, pages in sorted(text["DTC_mentions"].items()):
            yield {"kind": "gm_diagnostic_DTC_mention", "scope": "GM:diagnostic-parameters", "key": key + ":" + dtc,
                   "definition": {"document_key": key, "dtc": dtc, "pages": pages,
                                  "source_index_years": sorted({r["year"] for r in source_links[url]}),
                                  "mention_role": "not_reviewed_primary_row_or_dependency",
                                  "executable_criterion": False, "limits": LIMITS},
                   "provenance": source, "vehicle_verified": False}
    review_payload = CRITERIA.read_bytes()
    review = json.loads(review_payload)
    doc = review["document"]
    if review["schema_version"] != 1:
        raise ValueError("Unsupported GM criteria review schema")
    if (doc["url"] not in documents or any(doc[k] != documents[doc["url"]][k]
            for k in ("sha256", "text_sha256", "text_pages"))):
        raise ValueError("Reviewed GM criteria document disagrees with source pins")
    review_pages = set(review["reviewed_pages"])
    if (not review_pages or any(type(p) is not int or not 1 <= p <= doc["text_pages"] for p in review_pages)
            or review["scope_page"] not in review_pages):
        raise ValueError("Invalid GM reviewed scope/page bounds")
    if (len({r["dtc"] for r in review["criteria"]}) != len(review["criteria"]) or
            any(r["page"] not in review_pages or r["operator"] not in ("<=", ">=") or r["unit"] != "Hz" or
                not 1 <= r["threshold_sample_count"] <= r["sample_window"] <= 40 or r["sample_period_ms"] != 100
                for r in review["criteria"])):
        raise ValueError("Invalid reviewed GM frequency criterion")
    if any(issue["executable"] is not False or
           any(type(p) is not int or p not in review_pages for p in issue["pages"])
           for issue in review["source_issues"]):
        raise ValueError("GM source issues must remain unexecutable with bounded pages")
    for kind, entries in (("gm_diagnostic_criterion_reference", review["criteria"]),
                          ("gm_diagnostic_source_issue", review["source_issues"])):
        for entry in entries:
            yield {"kind": kind, "scope": f"GM:{review['year']}:source-engine-scope",
                   "key": f"GM-PARAM-{review['year']}-" + entry.get("dtc", entry.get("id")),
                   "definition": {**entry, "year": review["year"], "engine_scope": review["engine_scope"],
                                  "vehicle_engine_ECU_binding_verified": False, "healthy_reference": None,
                                  "limits": review["limits"]}, "vehicle_verified": False,
                   "provenance": {**provenance, "url": doc["url"], "sha256": doc["sha256"],
                                  "page": entry.get("page"), "pages": entry.get("pages"),
                                  "review_file": CRITERIA.name, "review_sha256": hashlib.sha256(review_payload).hexdigest()}}


def _doc_key(url):
    return "GM-PARAM-DOC-" + hashlib.sha256(url.encode()).hexdigest()[:16]


def lookup(root, year, engine_rpo=None, query="", unit=None, dtc=None, limit=20):
    if type(year) is not int or not 2000 <= year <= 2026 or type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Expected model year and bounded result limit")
    if engine_rpo is not None and (not isinstance(engine_rpo, str) or not re.fullmatch(r"[A-Z0-9]{3}", engine_rpo)):
        raise ValueError("Expected a literal uppercase three-character engine RPO")
    if not isinstance(query, str) or len(query) > 128 or len(query.split()) > 8:
        raise ValueError("Invalid source-label query")
    if unit is not None and unit not in ("engine", "transmission", "combined"):
        raise ValueError("Invalid publisher index category")
    if dtc is not None and (not isinstance(dtc, str) or not re.fullmatch(r"[PCBU][0-3][0-9A-F]{3}", dtc)):
        raise ValueError("Expected a five-character DTC")
    results, total, document_cache = [], 0, {}
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("SELECT definition FROM records WHERE kind='gm_diagnostic_application_reference' AND json_extract(definition,'$.definition.year')=? ORDER BY key", (year,))
        for (raw,) in rows:
            row = json.loads(raw)
            d = row["definition"]
            if unit and d["index_category"] != unit:
                continue
            if not all(word.casefold() in d["source_application_label"].casefold() for word in query.split()):
                continue
            if engine_rpo and d["engine_rpo_candidates"] and engine_rpo not in d["engine_rpo_candidates"]:
                continue
            total += 1
            if len(results) >= limit:
                continue
            key = d["document_key"]
            if key not in document_cache:
                found = db.execute("SELECT definition FROM records WHERE kind='gm_diagnostic_document_reference' AND key=?", (key,)).fetchall()
                document_cache[key] = json.loads(found[0][0]) if len(found) == 1 else None
            document = document_cache[key]
            mention = None
            if dtc and key:
                found = db.execute("SELECT definition FROM records WHERE kind='gm_diagnostic_DTC_mention' AND key=?", (key + ":" + dtc,)).fetchall()
                mention = json.loads(found[0][0]) if len(found) == 1 else None
            results.append({"application": row, "document": document, "DTC_mention": mention,
                            "engine_RPO_selection": "label_token_match" if engine_rpo and d["engine_rpo_candidates"] else "not_established",
                            "DTC_query_status": ("not_requested" if dtc is None else "mentioned_on_indexed_pages" if mention else
                                                 "not_found_in_text_index_not_proof_of_absence" if document else "document_not_ingested")})
    return {"results": results, "total_label_candidates": total, "truncated": total > limit,
            "live_vehicle_connection": False, "vehicle_engine_ECU_binding_verified": False, "limits": LIMITS}


def assess_maf(root, dtc, year, samples, frequency_unit, engine_rpo=None, hybrid=None, cng=None,
               enable_held_seconds_before_window=None):
    if dtc not in ("P0102", "P0103") or type(year) is not int or not 2000 <= year <= 2026 or frequency_unit != "Hz":
        raise ValueError("Expected a reviewed MAF DTC, model year and explicit Hz unit")
    if engine_rpo is not None and (not isinstance(engine_rpo, str) or not re.fullmatch(r"[A-Z0-9]{3}", engine_rpo)):
        raise ValueError("Expected literal engine RPO")
    if any(value is not None and type(value) is not bool for value in (hybrid, cng)):
        raise ValueError("Engine equipment must use explicit booleans")
    def number(value):
        if value is not None and (type(value) not in (int, float) or not math.isfinite(value) or value < 0):
            raise ValueError("Expected a finite nonnegative supplied numeric field")
    number(enable_held_seconds_before_window)
    if not isinstance(samples, list) or not 1 <= len(samples) <= 40:
        raise ValueError("Expected 1..40 observations; no automatic truncation/window pairing")
    allowed = {"time_ms", "frequency_Hz", "engine_runtime_seconds", "engine_rpm", "system_voltage_V"}
    for sample in samples:
        if (not isinstance(sample, dict) or set(sample) - allowed or "time_ms" not in sample or
                type(sample["time_ms"]) is not int or sample["time_ms"] < 0):
            raise ValueError("Expected observations with integer time_ms and explicit source quantities")
        for key in allowed - {"time_ms"}:
            number(sample.get(key))
    if any(b["time_ms"] <= a["time_ms"] for a, b in zip(samples, samples[1:])):
        raise ValueError("Observation times must increase; no sorting is performed")
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("SELECT definition FROM records WHERE kind='gm_diagnostic_criterion_reference' AND key=?", (f"GM-PARAM-2006-{dtc}",)).fetchall()
    if len(rows) != 1:
        raise ValueError("No unique reviewed GM MAF criterion in the compiled index")
    row = json.loads(rows[0][0])
    rule = row["definition"]
    scopes = [s for s in rule["engine_scope"] if s["engine_rpo"] == engine_rpo]
    scope = "qualifiers_missing" if engine_rpo is None else "source_scope_contradicted"
    if year == rule["year"] and scopes:
        clause = scopes[0]
        equipment = {"hybrid": hybrid, "cng": cng}
        if any(equipment[k] is not None and equipment[k] != clause[k] for k in equipment if k in clause):
            scope = "source_scope_contradicted"
        elif any(equipment[k] is None for k in equipment if k in clause):
            scope = "qualifiers_missing"
        else:
            scope = "source_scope_matches_supplied_claims"
    elif year != rule["year"]:
        scope = "source_scope_contradicted"
    def at_least(value, threshold):
        return value >= threshold if value is not None else None
    held = enable_held_seconds_before_window > rule["enable"]["conditions_held_seconds_strictly_greater_than"] if enable_held_seconds_before_window is not None else None
    checks = []
    for sample in samples:
        enabled = [at_least(sample.get("engine_runtime_seconds"), rule["enable"]["engine_runtime_seconds_min_inclusive"]),
                   at_least(sample.get("engine_rpm"), rule["enable"]["engine_rpm_min_inclusive"]),
                   at_least(sample.get("system_voltage_V"), rule["enable"]["system_voltage_V_min_inclusive"]), held]
        gate = False if False in enabled else None if None in enabled else True
        frequency = sample.get("frequency_Hz")
        criterion = (frequency <= rule["threshold"] if rule["operator"] == "<=" else frequency >= rule["threshold"]) if frequency is not None else None
        checks.append({"supplied": sample, "enable_gates": enabled, "snapshot_enabled": gate,
                       "frequency_threshold_comparison": criterion if scope == "source_scope_matches_supplied_claims" else None})
    cadence = (all(b["time_ms"] - a["time_ms"] == rule["sample_period_ms"] for a, b in zip(samples, samples[1:]))
               if len(samples) > 1 else None)
    full = len(samples) == rule["sample_window"]
    comparable = (scope == "source_scope_matches_supplied_claims" and full and cadence and
                  all(c["snapshot_enabled"] is True and c["frequency_threshold_comparison"] is not None for c in checks))
    count = sum(c["frequency_threshold_comparison"] is True for c in checks)
    return {"source": row, "source_scope_assessment": scope, "samples": checks,
            "full_source_window_length": full, "supplied_cadence_matches_source_period": cadence,
            "threshold_comparison_true_count": count if scope == "source_scope_matches_supplied_claims" else None,
            "source_count_threshold_comparison": count >= rule["threshold_sample_count"] if comparable else None,
            "enable_held_seconds_before_window_claim": enable_held_seconds_before_window,
            "between_sample_enable_continuity_verified": False,
            "ECU_fault_state_reproduced": False, "vehicle_engine_ECU_binding_verified": False,
            "healthy_assessment": None, "live_vehicle_connection": False, "limits": rule["limits"]}


def fetch(root):
    """Reproduce pinned public evidence; refuse changed publisher bytes."""
    pins = json.loads(PINS.read_text())
    items = [pins["root"], *pins["indexes"], *pins["documents"]]
    def one(item):
        target = root / FOLDER / item["file"]
        if not target.exists() or hashlib.sha256(target.read_bytes()).hexdigest() != item["sha256"]:
            payload = catalog.download(item["url"])
            if hashlib.sha256(payload).hexdigest() != item["sha256"]:
                raise ValueError("Publisher GM evidence changed; review before replacing pins")
            catalog.save(target, payload)
        _checked(root, item)
        if "text_file" in item:
            text_path = root / FOLDER / item["text_file"]
            if not text_path.exists() or hashlib.sha256(text_path.read_bytes()).hexdigest() != item["text_sha256"]:
                result = subprocess.run(["pdftotext", "-layout", str(target), "-"], capture_output=True, check=True)
                if hashlib.sha256(result.stdout).hexdigest() != item["text_sha256"]:
                    raise ValueError("GM PDF text export differs from pins; inspect extraction/version")
                catalog.save(text_path, result.stdout)
            _checked(root, item, text=True)
        return item["file"]
    with ThreadPoolExecutor(max_workers=6) as pool:
        return {"checked_files": len(list(pool.map(one, items)))}


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("command", choices=["fetch"])
    args = parser.parse_args()
    print(json.dumps(fetch(args.root), indent=2))
