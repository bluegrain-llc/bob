//! Local VIN-pattern candidates with explicit source graph and identity limits.
use super::*;
use rusqlite::{Connection, params};
use serde::Serialize;
use serde_json::{Value, json};
use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

const REVIEW: &[u8] = include_bytes!("../../diagnostics/toyota-vin-reviews.json");
const VEHICLE: &[u8] = include_bytes!("../../diagnostics/toyota-vehicle-reviews.json");
const ALPHABET: &[u8] = b"0123456789ABCDEFGHJKLMNPRSTUVWXYZ";

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    region: String,
    vin: String,
    category_id: Option<u16>,
    route_selector: Option<u8>,
    offset: u32,
}

#[derive(Deserialize, Serialize, Clone)]
#[serde(deny_unknown_fields)]
struct Pattern {
    category_id: u16,
    route_selector: u8,
    vehicle_type: u16,
    flags: u16,
    vin_prefix_hex: String,
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "toyota_source_unavailable",
        "Локальные источники Toyota недоступны или не прошли проверку. Подключение к автомобилю не выполнялось",
    )
}

fn digest(data: &[u8]) -> String {
    format!("{:x}", Sha256::digest(data))
}

fn validated(args: &Value) -> Result<Query, ApiError> {
    let object = args.as_object().ok_or_else(ApiError::invalid)?;
    if object.len() != 5
        || ["region", "vin", "category_id", "route_selector", "offset"]
            .iter()
            .any(|k| !object.contains_key(*k))
    {
        return Err(ApiError::invalid());
    }
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if !["NA", "EU", "JP"].contains(&q.region.as_str())
        || q.vin.len() != 17
        || !q.vin.bytes().all(|b| ALPHABET.contains(&b))
        || q.vin == "0".repeat(17)
        || q.category_id.is_some() != q.route_selector.is_some()
        || q.category_id == Some(0)
        || q.offset > 100000
    {
        return Err(ApiError::invalid());
    }
    Ok(q)
}

struct Snapshot {
    db: Connection,
    review: Value,
    provenance: Value,
    patterns: BTreeMap<String, Vec<(Pattern, [u8; 11])>>,
    links: BTreeMap<(String, u16, u16, u8), Value>,
}

impl Snapshot {
    fn open(root: &Path) -> Result<Self, ApiError> {
        let (db, provenance) = toyota_did::checked_vehicle_catalog(root, VEHICLE)?;
        Self::from_checked(root, db, provenance, VEHICLE, REVIEW)
    }

    fn from_checked(
        root: &Path,
        db: Connection,
        mut provenance: Value,
        vehicle_bytes: &[u8],
        review_bytes: &[u8],
    ) -> Result<Self, ApiError> {
        let review: Value = serde_json::from_slice(review_bytes).map_err(|_| unavailable())?;
        let vehicle: Value = serde_json::from_slice(vehicle_bytes).map_err(|_| unavailable())?;
        if review["schema_version"] != 1
            || review["kind"] != "vin11-wildcard-source-candidates-v1"
            || review["vehicle_review_sha256"] != digest(vehicle_bytes)
            || review["prefix_bytes"] != 11
            || review["wildcard_rule"] != "bit_i_set_ignores_prefix_position_i"
            || ["source_id", "repository", "commit", "folder"]
                .iter()
                .any(|k| review[k] != vehicle[k])
        {
            return Err(unavailable());
        }
        let folder = review["folder"].as_str().ok_or_else(unavailable)?;
        let name = review["decision_file"].as_str().ok_or_else(unavailable)?;
        let data = toyota_did::pinned(
            &root
                .join(toyota_did::safe_relative(folder)?)
                .join(toyota_did::safe_relative(name)?),
            review["decision_sha256"].as_str().ok_or_else(unavailable)?,
            2 * 1024 * 1024,
        )?;
        let document: Value = serde_json::from_slice(&data).map_err(|_| unavailable())?;
        // checked base provenance carries the pinned database digest.
        if document["schema_version"] != 1
            || document["source_part_sha256"] != review["source_part_sha256"]
            || document["source_db_sha256"] != provenance["database_sha256"]
        {
            return Err(unavailable());
        }
        let regions = document["regions"].as_object().ok_or_else(unavailable)?;
        if regions.len() != 3 || ["NA", "EU", "JP"].iter().any(|r| !regions.contains_key(*r)) {
            return Err(unavailable());
        }
        let mut patterns = BTreeMap::new();
        for region in ["NA", "EU", "JP"] {
            let rows: Vec<Pattern> = serde_json::from_value(document["regions"][region].clone())
                .map_err(|_| unavailable())?;
            if review["region_row_counts"][region].as_u64() != Some(rows.len() as u64) {
                return Err(unavailable());
            }
            let mut entries = Vec::new();
            for row in rows {
                if row.category_id == 0
                    || row.vin_prefix_hex.len() != 22
                    || !row.vin_prefix_hex.bytes().all(|b| b.is_ascii_hexdigit())
                {
                    return Err(unavailable());
                }
                let mut prefix = [0; 11];
                for (i, byte) in prefix.iter_mut().enumerate() {
                    *byte = u8::from_str_radix(&row.vin_prefix_hex[i * 2..i * 2 + 2], 16)
                        .map_err(|_| unavailable())?;
                }
                entries.push((row, prefix));
            }
            patterns.insert(region.into(), entries);
        }
        provenance["vin_review_sha256"] = json!(digest(review_bytes));
        provenance["vin_decisions_sha256"] = review["decision_sha256"].clone();
        Ok(Self {
            db,
            review,
            provenance,
            patterns,
            links: BTreeMap::new(),
        })
    }

    fn link(&mut self, region: &str, pattern: &Pattern) -> Result<Value, ApiError> {
        let key = (
            region.into(),
            pattern.vehicle_type,
            pattern.category_id,
            pattern.route_selector,
        );
        if let Some(value) = self.links.get(&key) {
            return Ok(value.clone());
        }
        if pattern.vehicle_type == 0 {
            let result = json!({"status":"source_vehicle_target_missing","vehicle":null,"matching_connection_count":0});
            self.links.insert(key, result.clone());
            return Ok(result);
        }
        let rid: i64 = self
            .db
            .query_row(
                "SELECT id FROM search_regions WHERE name=?",
                [region],
                |r| r.get(0),
            )
            .map_err(|_| unavailable())?;
        let rows = self.db.prepare("SELECT v.id,n.value,v.install_count FROM vehicle_definitions v JOIN text_values n ON n.id=v.name_id WHERE v.region_id=? AND v.vehicle_type=?")
            .map_err(|_| unavailable())?.query_map(params![rid, pattern.vehicle_type], |r| Ok((r.get::<_,i64>(0)?,r.get::<_,String>(1)?,r.get::<_,i64>(2)?)))
            .map_err(|_| unavailable())?.collect::<Result<Vec<_>,_>>().map_err(|_| unavailable())?;
        if rows.len() > 1 {
            return Err(unavailable());
        }
        let mut result = json!({"status":"source_vehicle_target_missing","vehicle":null,"matching_connection_count":0});
        if let Some((id, name, count)) = rows.first() {
            let vehicle = toyota_vehicle::vehicle(pattern.vehicle_type.into(), name, *count)?;
            let connections = toyota_vehicle::connections(&self.db, rid, region, *id, *count)?;
            let linked = connections
                .iter()
                .filter(|e| {
                    let c = &e["connection"];
                    c["category_id"] == pattern.category_id
                        && c["route_selector"] == pattern.route_selector
                        && c["has_route"] == true
                        && c["category_status"] == "source_category"
                        && c["route_status"] == "source_route_descriptor"
                })
                .count();
            result = json!({"status":if linked > 0 {"source_chain_present"} else {"source_category_route_chain_missing"},
                "vehicle":vehicle,"matching_connection_count":linked});
        }
        self.links.insert(key, result.clone());
        Ok(result)
    }

    fn lookup(&mut self, q: &Query) -> Result<Value, ApiError> {
        let matches: Vec<(usize, Pattern)> = self
            .patterns
            .get(&q.region)
            .ok_or_else(unavailable)?
            .iter()
            .enumerate()
            .filter(|(_, (p, prefix))| {
                (q.category_id.is_none()
                    || (q.category_id == Some(p.category_id)
                        && q.route_selector == Some(p.route_selector)))
                    && prefix.iter().zip(q.vin.bytes()).enumerate().all(
                        |(i, (expected, actual))| p.flags & (1 << i) != 0 || *expected == actual,
                    )
            })
            .map(|(index, (pattern, _))| (index, pattern.clone()))
            .collect();
        let mut targets = BTreeSet::new();
        let mut unresolved = 0;
        let mut results = Vec::new();
        for (position, (index, p)) in matches.iter().enumerate() {
            let link = self.link(&q.region, p)?;
            if !link["vehicle"].is_null() {
                targets.insert(p.vehicle_type);
            }
            if link["status"] != "source_chain_present" {
                unresolved += 1;
            }
            if position >= q.offset as usize && position < q.offset as usize + 20 {
                let mut value = serde_json::to_value(p).map_err(|_| unavailable())?;
                value["source_row"] = json!(index);
                value["wildcard_positions_zero_based"] = json!(
                    (0..11)
                        .filter(|i| p.flags & (1 << i) != 0)
                        .collect::<Vec<_>>()
                );
                value["unknown_flag_bits"] = json!(p.flags & !2047);
                value["link"] = link;
                results.push(value);
            }
        }
        let status = if matches.is_empty() {
            "no_source_pattern_match"
        } else if unresolved > 0 {
            "unresolved_source_links"
        } else if targets.len() != 1 {
            "multiple_source_vehicle_candidates"
        } else {
            "unique_source_vehicle_candidate"
        };
        let next = q.offset as usize + results.len();
        Ok(
            json!({"region":q.region,"category_id":q.category_id,"route_selector":q.route_selector,
            "vin_context":{"syntax_only":true,"check_digit_validated":false,"prefix_bytes_used":11,"serial_suffix_used":false,"observed_identity":false},
            "source":self.provenance,"limits":self.review["limits"],"offset":q.offset,"total_entries":matches.len(),
            "distinct_known_source_vehicle_types":targets.len(),"unresolved_matched_rows":unresolved,"candidate_status":status,
            "candidate_vehicle_type":if status=="unique_source_vehicle_candidate" {json!(targets.first())} else {Value::Null},
            "candidate_gate":"our_exact_region_vehicle_category_route_chain_check_separate_from_source_pattern_match",
            "results":results,"next_offset":if next < matches.len() {json!(next)} else {Value::Null},
            "installed_ECU_binding":null,"live_vehicle_connection":false,"auto_execute":false}),
        )
    }
}

pub(super) fn query(root: Option<&Path>, args: &Value) -> Result<Value, ApiError> {
    let q = validated(args)?;
    let Some(root) = root else {
        return Ok(
            json!({"available":false,"reason":"diagnostic_catalog_not_configured","live_vehicle_connection":false}),
        );
    };
    Snapshot::open(root)?.lookup(&q)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn open(path: &Path) -> Result<Snapshot, ApiError> {
        let vehicle = std::fs::read(path.join("vehicle-review.json")).unwrap();
        let (db, provenance) = toyota_did::checked_vehicle_catalog_reviews(
            path,
            &std::fs::read(path.join("review.json")).unwrap(),
            &std::fs::read(path.join("did-review.json")).unwrap(),
            &vehicle,
        )?;
        Snapshot::from_checked(
            path,
            db,
            provenance,
            &vehicle,
            &std::fs::read(path.join("vin-review.json")).unwrap(),
        )
    }

    fn fixture() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        let script = r#"
import json,shutil,sys,sqlite3
from diagnostics import toyota_vin,catalog
from diagnostics.test_toyota_vin import fixture,row,args,VIN
with fixture() as (root,folder,review,doc,repin):
    with sqlite3.connect(folder/'catalog.sqlite') as db:
        db.execute('INSERT INTO vehicle_definitions VALUES(100,1,102,1000,1)')
        db.execute('INSERT INTO vehicle_install_references VALUES(100,0,10)')
    doc['regions']['NA']=[row()]*21+[row(vehicle_type=0),row(vehicle_type=102),row(category_id=1),row(flags=2048)]
    doc['regions']['NA'] += [row(prefix=VIN[:i]+'Z'+VIN[i+1:11],flags=1<<i) for i in range(11)]
    repin()
    cases=[args(),args(offset=20),args(offset=40),args(region='EU'),args(region='JP'),
           args(vin=VIN[:11]+'ZZZZZZ'),args(vin='Z'*17),args(category_id=372,route_selector=17),
           args(category_id=1,route_selector=17)]
    cases += [args(vin=VIN[:i]+'Z'+VIN[i+1:]) for i in range(11)]
    catalog.save(root/'cases.json',[dict(args=q,expected=toyota_vin.inspect(root,**q)) for q in cases])
    shutil.copytree(root,sys.argv[1],dirs_exist_ok=True)
"#;
        let result = std::process::Command::new("python3")
            .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
            .args(["-c", script, dir.path().to_str().unwrap()])
            .output()
            .unwrap();
        assert!(
            result.status.success(),
            "{}",
            String::from_utf8_lossy(&result.stderr)
        );
        dir
    }

    #[test]
    fn native_vin_patterns_links_and_pagination_match_independent_python() {
        let dir = fixture();
        let mut source = open(dir.path()).unwrap();
        let cases: Vec<Value> =
            serde_json::from_slice(&std::fs::read(dir.path().join("cases.json")).unwrap()).unwrap();
        assert_eq!(cases.len(), 20);
        for case in cases {
            assert_eq!(
                source.lookup(&validated(&case["args"]).unwrap()).unwrap(),
                case["expected"],
                "{}",
                case["args"]
            );
        }
        assert!(
            source
                .db
                .execute("DELETE FROM vehicle_definitions", [])
                .is_err()
        );
    }

    #[test]
    fn native_vin_requires_all_fields_syntax_and_paired_exact_selectors() {
        let good = json!({"region":"NA","vin":"123456789ABCDEFGH","category_id":null,"route_selector":null,"offset":0});
        assert!(validated(&good).is_ok());
        for (key, value) in [
            ("vin", json!("0".repeat(17))),
            ("vin", json!("i".repeat(17))),
            ("vin", json!("I".repeat(17))),
            ("vin", json!("é".repeat(17))),
            ("vin", json!("A".repeat(16))),
            ("vin", json!("A".repeat(18))),
            ("category_id", json!(1)),
            ("route_selector", json!(0)),
            ("offset", json!(true)),
            ("offset", json!(100001)),
            ("owner", json!("other")),
            ("execute", json!(true)),
            ("region", json!("US")),
        ] {
            let mut bad = good.clone();
            bad[key] = value;
            assert!(validated(&bad).is_err(), "{bad}");
        }
        for key in ["region", "vin", "category_id", "route_selector", "offset"] {
            let mut bad = good.clone();
            bad.as_object_mut().unwrap().remove(key);
            assert!(validated(&bad).is_err());
        }
        assert!(query(None, &good).unwrap()["available"] == false);
    }

    #[test]
    fn vin_artifact_and_review_changes_fail_closed() {
        let dir = fixture();
        let path = dir.path().join("source/vin-decisions.json");
        let raw = std::fs::read(&path).unwrap();
        std::fs::write(&path, [raw.as_slice(), b"changed"].concat()).unwrap();
        assert!(open(dir.path()).is_err());
        std::fs::write(&path, &raw).unwrap();
        let review_path = dir.path().join("vin-review.json");
        let review: Value = serde_json::from_slice(&std::fs::read(&review_path).unwrap()).unwrap();
        for (key, value) in [
            ("vehicle_review_sha256", json!("changed")),
            ("commit", json!("changed")),
            ("decision_file", json!("../escape.json")),
            ("prefix_bytes", json!(17)),
        ] {
            let mut changed = review.clone();
            changed[key] = value;
            std::fs::write(&review_path, serde_json::to_vec(&changed).unwrap()).unwrap();
            assert!(open(dir.path()).is_err());
        }
        std::fs::write(&review_path, serde_json::to_vec(&review).unwrap()).unwrap();
        std::fs::rename(&path, dir.path().join("original-vin.json")).unwrap();
        std::os::unix::fs::symlink(dir.path().join("original-vin.json"), &path).unwrap();
        assert!(open(dir.path()).is_err());
    }

    #[test]
    #[ignore = "requires prepared source and separately generated Python VIN oracle"]
    fn vin_prepared_source_witnesses_and_mutations_match_python() {
        use std::io::{BufRead, BufReader};
        let root = Path::new(env!("CARGO_MANIFEST_DIR"))
            .parent()
            .unwrap()
            .join("artifacts/obd-catalog");
        let manifest: Value = serde_json::from_slice(
            &std::fs::read(root.join("toyota-vin-oracle-build.json")).unwrap(),
        )
        .unwrap();
        assert_eq!(manifest["review_sha256"], digest(REVIEW));
        assert_eq!(
            manifest["python_sha256"],
            digest(
                &std::fs::read(
                    root.parent()
                        .unwrap()
                        .parent()
                        .unwrap()
                        .join("diagnostics/toyota_vin.py")
                )
                .unwrap()
            )
        );
        let raw = std::fs::read(root.join("toyota-vin-oracle.jsonl")).unwrap();
        assert_eq!(manifest["sha256"], digest(&raw));
        let mut source = Snapshot::open(&root).unwrap();
        let mut count = 0;
        for line in BufReader::new(raw.as_slice()).lines() {
            let case: Value = serde_json::from_str(&line.unwrap()).unwrap();
            let result = source.lookup(&validated(&case["args"]).unwrap()).unwrap();
            assert_eq!(
                digest(&serde_json::to_vec(&result).unwrap()),
                case["expected_sha256"],
                "{}",
                case["args"]
            );
            count += 1;
        }
        assert_eq!(manifest["cases"], count);
    }
}
