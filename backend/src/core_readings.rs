//! Selected source-pinned Service01 arithmetic, preserving reviewed source policies.
//! No upstream code, Python process, vehicle query or applicability inference.
use super::*;
use rusqlite::{Connection, OpenFlags};
use serde_json::{Value, json};
use std::{
    collections::BTreeMap,
    io::Read,
    path::{Component, Path},
};

const REVIEW: &[u8] = include_bytes!("../../diagnostics/standard-core-reviews.json");
const LIMITS: &str = "Selected standard Service01 formula preparation only. A standard formula is not a source-replayed vehicle-year candidate or evidence that an ECU implements the PID. Use the selected ECU support bitmap and actual reply at runtime; retain unknown and unsupported outcomes. Encoding ranges and source-null rules are not healthy limits. No physical test is required for preparation. No connection or vehicle write.";

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "standard_source_unavailable",
        "Standard OBD sources are unavailable or failed verification. The original capture is saved",
    )
}
fn sha(data: &[u8]) -> String {
    format!("{:x}", Sha256::digest(data))
}
pub(super) fn read(path: &Path, expected: Option<&str>, limit: u64) -> Result<Vec<u8>, ApiError> {
    for p in path.ancestors().filter(|p| !p.as_os_str().is_empty()) {
        if std::fs::symlink_metadata(p)
            .map_err(|_| unavailable())?
            .is_symlink()
        {
            return Err(unavailable());
        }
    }
    let file = std::fs::File::open(path).map_err(|_| unavailable())?;
    let metadata = file.metadata().map_err(|_| unavailable())?;
    if !metadata.is_file() || metadata.len() > limit {
        return Err(unavailable());
    }
    let mut data = vec![];
    file.take(limit + 1)
        .read_to_end(&mut data)
        .map_err(|_| unavailable())?;
    if data.len() as u64 > limit || expected.is_some_and(|digest| sha(&data) != digest) {
        return Err(unavailable());
    }
    Ok(data)
}

struct Reading {
    review: Value,
    signal: Value,
    maximum: usize,
    source: Value,
}
pub(super) struct Snapshot {
    readings: BTreeMap<String, Reading>,
    issues: Value,
}

impl Snapshot {
    #[cfg(test)]
    pub(super) fn fixture() -> (tempfile::TempDir, Self) {
        let dir = tempfile::tempdir().unwrap();
        let script = r#"
from pathlib import Path
import json,sys
from diagnostics import standard_core,elm
from diagnostics.test_coverage_cards import standard_fixture
root=Path(sys.argv[1])
with standard_fixture(root) as review:
    cases=[]
    for row in review['metrics']:
        width=row['byte_width'];last=(1<<(width*8))-1
        for raw in sorted({0,1,127,128,254,255,last//2,last-1,last}):
            payload='41'+row['id'][2:]+raw.to_bytes(width,'big').hex()
            expected=standard_core.inspect(root,row['id'],payload)
            expected['source']['review_file']='standard-core-reviews.json'
            cases.append(dict(request=row['id'],payload=payload,expected=expected))
    for request,payload in [('0108','410880FF'),('0109','410980FF'),('010C','7F0111'),('010C','7F0178')]:
        expected=standard_core.inspect(root,request,payload);expected['source']['review_file']='standard-core-reviews.json'
        cases.append(dict(request=request,payload=payload,expected=expected))
    (root/'cases.json').write_text(json.dumps(cases))
    transport=[]
    def add(text,protocol,request):
        try:expected=elm.parse_response(text,protocol,request);error=False
        except ValueError:expected=None;error=True
        transport.append(dict(text=text,protocol=protocol,request=request,expected=expected,error=error))
    for protocol in range(1,10):
        header='486B10' if protocol<6 else '7E8' if protocol in (6,8) else '18DAF110'
        for payload in ['410C1AF8','7F0178','410D00','7F011100']:
            text=header+payload+'00' if protocol<6 else header+f'{len(bytes.fromhex(payload)):02X}'+payload
            add(text+'\r',protocol,'010C')
        for text in ['NO DATA\r','CAN ERROR\r','010C\rSEARCHING...\rNO DATA\r>','410C1AF8\r']:
            add(text,protocol,'010C')
    for protocol,header in [(6,'7E8'),(7,'18DAF110'),(8,'7E8'),(9,'18DAF110')]:
        payload=b'\x49\x02'+bytes(range(118))
        lines=[header+' '+bytes([0x10,len(payload)]).hex()+' '+payload[:6].hex()]
        for i,start in enumerate(range(6,len(payload),7),1):
            lines.append(header+' '+bytes([0x20|(i%16)]).hex()+' '+payload[start:start+7].hex())
        add('\r'.join(lines)+'\r',protocol,'0902')
        add(lines[0]+'\r',protocol,'0902')
        add(lines[0]+'\r'+header+' 22 00 00 00 00 00 00 00\r',protocol,'0902')
        add(header+' 30\r',protocol,'0902')
    add('7E8 04 7F 02 31 00\r',6,'020500')
    (root/'transports.json').write_text(json.dumps(transport))
"#;
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let output = runtime.block_on(async {
            tokio::time::timeout(
                std::time::Duration::from_secs(30),
                tokio::process::Command::new("python3")
                    .kill_on_drop(true)
                    .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
                    .args(["-c", script, dir.path().to_str().unwrap()])
                    .output(),
            )
            .await
            .expect("core source fixture exceeded 30 seconds")
            .unwrap()
        });
        assert!(
            output.status.success(),
            "{}",
            String::from_utf8_lossy(&output.stderr)
        );
        let review = std::fs::read(dir.path().join("test-review.json")).unwrap();
        let source = Self::reviewed(dir.path(), &review).unwrap();
        (dir, source)
    }
    pub(super) fn open(root: &Path) -> Result<Self, ApiError> {
        Self::reviewed(root, REVIEW)
    }
    fn reviewed(root: &Path, review_bytes: &[u8]) -> Result<Self, ApiError> {
        let review: Value = serde_json::from_slice(review_bytes).map_err(|_| unavailable())?;
        let mut source = Value::Null;
        for (name, folder) in [
            ("obdb", "sources/SAEJ1979"),
            ("python_obd", "references/brendan-w--python-OBD"),
        ] {
            for (file, digest) in review["sources"][name]["hashes"]
                .as_object()
                .ok_or_else(unavailable)?
            {
                if !Path::new(file)
                    .components()
                    .all(|c| matches!(c, Component::Normal(_)))
                {
                    return Err(unavailable());
                }
                let bytes = read(
                    &root.join(folder).join(file),
                    Some(digest.as_str().ok_or_else(unavailable)?),
                    32 * 1024 * 1024,
                )?;
                if name == "obdb" && file == "default.json" {
                    source = serde_json::from_slice(&bytes).map_err(|_| unavailable())?;
                }
            }
        }
        let meta: Value = serde_json::from_slice(&read(
            &root.join("sources/SAEJ1979/provenance.json"),
            None,
            1024 * 1024,
        )?)
        .map_err(|_| unavailable())?;
        let pin = &review["sources"]["obdb"];
        if meta["id"] != "obdb:SAEJ1979"
            || meta["dataset"] != "SAEJ1979"
            || meta["commit"] != pin["commit"]
            || meta["license"] != pin["license"]
            || meta["hashes"] != pin["hashes"]
        {
            return Err(unavailable());
        }
        let database = root.join("catalog.sqlite3");
        if std::fs::symlink_metadata(&database)
            .map_err(|_| unavailable())?
            .is_symlink()
        {
            return Err(unavailable());
        }
        let db = Connection::open_with_flags(
            database,
            OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
        )
        .map_err(|_| unavailable())?;
        db.execute_batch("PRAGMA trusted_schema=OFF; PRAGMA query_only=ON;")
            .map_err(|_| unavailable())?;
        let rows = review["metrics"]
            .as_array()
            .filter(|rows| rows.len() == 24)
            .ok_or_else(unavailable)?;
        let mut readings = BTreeMap::new();
        for row in rows {
            let request = row["id"].as_str().ok_or_else(unavailable)?;
            if request.len() != 4
                || !request.starts_with("01")
                || !request.bytes().all(|b| b.is_ascii_hexdigit())
            {
                return Err(unavailable());
            }
            let pointer = row["pointer"].as_str().ok_or_else(unavailable)?;
            let signal = source.pointer(pointer).ok_or_else(unavailable)?.clone();
            let parts: Vec<_> = pointer.split('/').collect();
            if parts.len() != 5 || parts[1] != "commands" || parts[3] != "signals" {
                return Err(unavailable());
            }
            let ci: usize = parts[2].parse().map_err(|_| unavailable())?;
            let command = &source["commands"][ci];
            let fmt = &signal["fmt"];
            let width = row["byte_width"]
                .as_u64()
                .filter(|n| (1..=2).contains(n))
                .ok_or_else(unavailable)?;
            if command["cmd"] != json!({"01":&request[2..]})
                || signal["id"] != row["signal_id"]
                || fmt["len"].as_u64() != Some(width * 8)
                || fmt.get("bix").is_some_and(|v| v != 0)
                || fmt["unit"] != row["expected_source_unit"]
                || row["python_command"]["response_bytes"].as_u64() != Some(width + 2)
                || fmt.as_object().ok_or_else(unavailable)?.keys().any(|k| {
                    ![
                        "len", "bix", "mul", "div", "add", "min", "max", "nullmin", "nullmax",
                        "unit",
                    ]
                    .contains(&k.as_str())
                })
            {
                return Err(unavailable());
            }
            for (key, reference, default) in [
                ("mul", "mul", 1.0),
                ("div", "div", 1.0),
                ("add", "add", 0.0),
            ] {
                let actual = fmt
                    .get(key)
                    .map_or(Some(default), Value::as_f64)
                    .ok_or_else(unavailable)?;
                if !actual.is_finite()
                    || (key == "div" && actual == 0.0)
                    || Some(actual) != row["reference_arithmetic"][reference].as_f64()
                {
                    return Err(unavailable());
                }
            }
            for key in ["min", "max", "nullmin", "nullmax"] {
                if fmt
                    .get(key)
                    .is_some_and(|n| n.as_f64().is_none_or(|n| !n.is_finite()))
                {
                    return Err(unavailable());
                }
            }
            let mut maximum = 0;
            for s in command["signals"].as_array().ok_or_else(unavailable)? {
                let bits = s["fmt"]["len"].as_u64().ok_or_else(unavailable)?;
                let start = s["fmt"]
                    .get("bix")
                    .map_or(Some(0), Value::as_u64)
                    .ok_or_else(unavailable)?;
                if bits > 65536 || start > 65536 {
                    return Err(unavailable());
                }
                maximum = maximum.max((start + bits).div_ceil(8) as usize);
            }
            let mut request_data = command.as_object().ok_or_else(unavailable)?.clone();
            request_data.remove("signals");
            let ecu: Vec<_> = source
                .get("ecu")
                .and_then(Value::as_array)
                .map_or(vec![], |rows| {
                    rows.iter()
                        .filter(|e| e["hdr"] == command["hdr"])
                        .cloned()
                        .collect()
                });
            let provenance = json!({"id":meta["id"],"url":meta["url"],"commit":meta["commit"],"license":meta["license"],"license_url":meta["license_url"]});
            let expected = json!({"dataset":"SAEJ1979","signal":signal,"request":request_data,"ecu_candidates":ecu,
                "provenance":provenance,"source_sha256":meta["hashes"]["default.json"],"pointer":pointer,
                "support_status":"source_definition_unverified","healthy_reference":null,"decoder_issue":null});
            let mut stmt=db.prepare("SELECT definition FROM definitions WHERE dataset='SAEJ1979' AND json_extract(definition,'$.pointer')=?").map_err(|_|unavailable())?;
            let compiled: Vec<String> = stmt
                .query_map([pointer], |r| r.get(0))
                .map_err(|_| unavailable())?
                .collect::<Result<_, _>>()
                .map_err(|_| unavailable())?;
            if compiled.len() != 1
                || serde_json::from_str::<Value>(&compiled[0]).map_err(|_| unavailable())?
                    != expected
            {
                return Err(unavailable());
            }
            let mut obdb = provenance;
            obdb["pointer"] = json!(pointer);
            obdb["source_sha256"] = meta["hashes"]["default.json"].clone();
            let source = json!({"obdb":obdb,"python_obd":{"repository":review["sources"]["python_obd"]["repository"],
                "commit":review["sources"]["python_obd"]["commit"],"license":"GPL-2.0-or-later","hashes":review["sources"]["python_obd"]["hashes"],
                "url":format!("https://github.com/brendan-w/python-OBD/blob/{}/obd/commands.py#L{}",review["sources"]["python_obd"]["commit"].as_str().ok_or_else(unavailable)?,row["python_command"]["line"])},
                "review_file":"standard-core-reviews.json","review_sha256":sha(review_bytes)});
            if readings
                .insert(
                    request.into(),
                    Reading {
                        review: row.clone(),
                        signal,
                        maximum,
                        source,
                    },
                )
                .is_some()
            {
                return Err(unavailable());
            }
        }
        Ok(Self {
            readings,
            issues: review["issues"].clone(),
        })
    }

    pub(super) fn selected(request: &str) -> bool {
        serde_json::from_slice::<Value>(REVIEW)
            .ok()
            .and_then(|r| {
                r["metrics"]
                    .as_array()
                    .map(|rows| rows.iter().any(|v| v["id"] == request))
            })
            .unwrap_or(false)
    }

    pub(super) fn interpret(&self, request: &str, payload: &[u8]) -> Result<Value, String> {
        let reading = self
            .readings
            .get(request)
            .ok_or("outside_selected_core_scope")?;
        let row = &reading.review;
        let pid = u8::from_str_radix(&request[2..], 16).map_err(|_| "invalid_PID")?;
        let mut result = json!({"request":request,"source_issue_ids":row["source_issue_ids"],"application_response_hex":elm_capture::hex(payload),
            "value":null,"unit":row["expected_source_unit"],"source":reading.source,"vehicle_support_status":"unknown_supplied_reply_only",
            "vehicle_verified":false,"healthy_assessment":null,"live_vehicle_connection":false,"limits":LIMITS});
        if payload.first() == Some(&0x7F) {
            if payload.len() != 3 || payload[1] != 1 {
                return Err("malformed_or_mismatched_standard_negative_response".into());
            }
            result["status"] = json!("negative_response");
            result["negative_response_code"] = json!(elm_capture::hex(&payload[2..]));
            return Ok(result);
        }
        if !payload.starts_with(&[0x41, pid]) {
            return Err("service_PID_echo_mismatch".into());
        }
        self.quantity(request, &payload[2..], result)
    }

    // Apply the pinned arithmetic directly to Service02 data, preserving its wire context.
    pub(super) fn freeze_quantity(
        &self,
        request: &str,
        data: &[u8],
        mut result: Value,
    ) -> Result<Value, String> {
        let reading = self
            .readings
            .get(request)
            .ok_or("outside_selected_core_scope")?;
        result["unit"] = reading.review["expected_source_unit"].clone();
        result["source_issue_ids"] = reading.review["source_issue_ids"].clone();
        result["source"] = reading.source.clone();
        result["quantity_interpretation"] =
            json!("selected_core_formula_with_original_Service02_context");
        result["validity_note"] = json!(
            "Stored frame and cause must be established separately from the same ECU/frame/route; no current-value substitution or cross-event joining is performed."
        );
        self.quantity(request, data, result)
    }

    fn quantity(&self, request: &str, data: &[u8], mut result: Value) -> Result<Value, String> {
        let reading = self
            .readings
            .get(request)
            .ok_or("outside_selected_core_scope")?;
        let row = &reading.review;
        let width = row["byte_width"].as_u64().ok_or("invalid_width")? as usize;
        if data.len() < width || data.len() > reading.maximum {
            return Err("truncated_or_excess_quantity_bytes".into());
        }
        let raw = data[..width]
            .iter()
            .fold(0_u32, |n, b| n * 256 + u32::from(*b));
        let fmt = &reading.signal["fmt"];
        let value = f64::from(raw) * fmt["mul"].as_f64().unwrap_or(1.0)
            / fmt["div"].as_f64().unwrap_or(1.0)
            + fmt["add"].as_f64().unwrap_or(0.0);
        let null = fmt["nullmin"].as_f64().is_some_and(|min| value <= min)
            || fmt["nullmax"].as_f64().is_some_and(|max| value >= max);
        let outside = fmt["min"].as_f64().is_some_and(|min| value < min)
            || fmt["max"].as_f64().is_some_and(|max| value > max);
        result["raw"] = json!(raw);
        result["value"] = if null { Value::Null } else { json!(value) };
        result["status"] = json!(if null {
            "source_null"
        } else if outside {
            "outside_source_encoding_range"
        } else {
            "decoded"
        });
        result["remaining_data_hex"] = json!(elm_capture::hex(&data[width..]));
        if row["source_issue_ids"]
            .as_array()
            .is_some_and(|issues| !issues.is_empty())
        {
            result["source_review_required"] = json!(true);
            result["source_issues"] = json!(
                self.issues
                    .as_array()
                    .ok_or("invalid_source_issues")?
                    .iter()
                    .filter(|i| row["source_issue_ids"]
                        .as_array()
                        .unwrap()
                        .contains(&i["id"]))
                    .collect::<Vec<_>>()
            );
            let rule = &row["reference_arithmetic"];
            result["reference_arithmetic_alternative"] = json!(
                f64::from(raw) * rule["mul"].as_f64().ok_or("invalid_reference")?
                    / rule["div"].as_f64().ok_or("invalid_reference")?
                    + rule["add"].as_f64().ok_or("invalid_reference")?
            );
            result["alternative_is_selected_value"] = json!(false);
        }
        Ok(result)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn native_core_and_transport_match_independent_python_generated_results() {
        let (dir, source) = Snapshot::fixture();
        let cases: Vec<Value> =
            serde_json::from_slice(&std::fs::read(dir.path().join("cases.json")).unwrap()).unwrap();
        assert!(cases.len() >= 160);
        for case in cases {
            let payload = elm_capture::bytes(case["payload"].as_str().unwrap()).unwrap();
            let actual = source
                .interpret(case["request"].as_str().unwrap(), &payload)
                .unwrap();
            assert_eq!(
                actual, case["expected"],
                "{}:{}",
                case["request"], case["payload"]
            );
        }
        let cases: Vec<Value> =
            serde_json::from_slice(&std::fs::read(dir.path().join("transports.json")).unwrap())
                .unwrap();
        assert_eq!(cases.len(), 89);
        for case in cases {
            let actual = elm_capture::parse(
                case["text"].as_str().unwrap(),
                case["protocol"].as_u64().unwrap() as u8,
                case["request"].as_str().unwrap(),
            );
            if case["error"] == true {
                assert!(actual.is_err(), "{case}");
            } else {
                assert_eq!(actual.unwrap(), case["expected"], "{case}");
            }
        }
        for payload in ["410C1A", "410C1AF800", "420C1AF8", "7F011100"] {
            assert!(
                source
                    .interpret("010C", &elm_capture::bytes(payload).unwrap())
                    .is_err()
            );
        }
    }
    #[test]
    fn native_core_changed_source_license_metadata_and_compiled_definitions_are_rejected() {
        let (dir, _) = Snapshot::fixture();
        let root = dir.path();
        let review = std::fs::read(root.join("test-review.json")).unwrap();
        for name in [
            "sources/SAEJ1979/default.json",
            "sources/SAEJ1979/LICENSE",
            "sources/SAEJ1979/provenance.json",
            "references/brendan-w--python-OBD/obd/commands.py",
            "references/brendan-w--python-OBD/LICENSE",
        ] {
            let path = root.join(name);
            let data = std::fs::read(&path).unwrap();
            std::fs::write(&path, [data.as_slice(), b"changed"].concat()).unwrap();
            assert!(Snapshot::reviewed(root, &review).is_err(), "{name}");
            std::fs::write(path, data).unwrap();
        }
        let db = Connection::open(root.join("catalog.sqlite3")).unwrap();
        db.execute(
            "UPDATE definitions SET definition='{}' WHERE signal_id='RPM'",
            [],
        )
        .unwrap();
        drop(db);
        assert!(Snapshot::reviewed(root, &review).is_err());
    }
    #[test]
    fn native_core_review_cannot_invent_pointer_layout_or_conversion() {
        let (dir, _) = Snapshot::fixture();
        let original: Value =
            serde_json::from_slice(&std::fs::read(dir.path().join("test-review.json")).unwrap())
                .unwrap();
        for (field, value) in [
            ("byte_width", json!(1)),
            ("pointer", json!("/commands/1/signals/0")),
            ("signal_id", json!("invented")),
            ("reference_arithmetic", json!({"mul":100,"div":1,"add":0})),
        ] {
            let mut review = original.clone();
            review["metrics"][0][field] = value;
            assert!(
                Snapshot::reviewed(dir.path(), &serde_json::to_vec(&review).unwrap()).is_err(),
                "{field}"
            );
        }
    }
    #[test]
    #[ignore = "Requires ignored prepared core sources/catalog and freshly generated phone-core-oracle.json"]
    fn native_phone_core_prepared_sources_match_python() {
        let repo = Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap();
        let root = repo.join("artifacts/obd-catalog");
        let source = Snapshot::open(&root).unwrap();
        let oracle: Value =
            serde_json::from_slice(&std::fs::read(root.join("phone-core-oracle.json")).unwrap())
                .unwrap();
        assert_eq!(oracle["review_sha256"], sha(REVIEW));
        assert_eq!(oracle["formula_count"], 24);
        for (name, expected) in oracle["python_implementation_sha256"].as_object().unwrap() {
            assert_eq!(
                expected,
                &json!(sha(
                    &std::fs::read(repo.join("diagnostics").join(name)).unwrap()
                ))
            );
        }
        let mut count = 0;
        for case in oracle["cases"].as_array().unwrap() {
            let payload = elm_capture::bytes(case["payload"].as_str().unwrap()).unwrap();
            let actual = source
                .interpret(case["request"].as_str().unwrap(), &payload)
                .unwrap();
            assert_eq!(
                actual, case["expected"],
                "{}:{}",
                case["request"], case["payload"]
            );
            count += 1;
        }
        assert_eq!(count, 169);
        println!("native phone core audit: 24 formulas, {count} synthetic cases agree");
    }
}
