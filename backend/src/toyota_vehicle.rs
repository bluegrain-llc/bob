//! Source-checked vehicle/install/category/route lookup; never opens an adapter.
use super::*;
use rusqlite::{Connection, OptionalExtension, params};
use serde_json::{Value, json};
use std::path::Path;

const REVIEW: &[u8] = include_bytes!("../../diagnostics/toyota-vehicle-reviews.json");
const PAGE: usize = 20;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    operation: String,
    region: String,
    query: String,
    vehicle_type: Option<u16>,
    offset: u32,
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "toyota_source_unavailable",
        "Локальные источники Toyota недоступны или не прошли проверку. Подключение к автомобилю не выполнялось",
    )
}

fn validated(args: &Value) -> Result<Query, ApiError> {
    let fields = args.as_object().ok_or_else(ApiError::invalid)?;
    if fields.len() != 5
        || ["operation", "region", "query", "vehicle_type", "offset"]
            .iter()
            .any(|k| !fields.contains_key(*k))
    {
        return Err(ApiError::invalid());
    }
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if !["vehicles", "connections"].contains(&q.operation.as_str())
        || !["NA", "EU", "JP"].contains(&q.region.as_str())
        || q.query.len() > 128
        || q.query.split_whitespace().count() > 8
        || q.offset > 100000
        || q.vehicle_type == Some(0)
        || (q.operation == "vehicles" && q.vehicle_type.is_some())
        || (q.operation == "connections" && (q.vehicle_type.is_none() || !q.query.is_empty()))
    {
        return Err(ApiError::invalid());
    }
    Ok(q)
}

fn label(value: &str) -> Result<(), ApiError> {
    if value.len() > 256 {
        Err(unavailable())
    } else {
        Ok(())
    }
}

pub(super) fn vehicle(vehicle_type: i64, name: &str, count: i64) -> Result<Value, ApiError> {
    label(name)?;
    if !(0..=16).contains(&count) {
        return Err(unavailable());
    }
    Ok(
        json!({"vehicle_type":vehicle_type,"source_name":name,"source_install_set_count":count,
        "model_year":null,"engine":null,"metric_configuration_binding":"not_established"}),
    )
}

fn route(
    db: &Connection,
    region: i64,
    category: i64,
    selector: i64,
) -> Result<(String, Value), ApiError> {
    let mut statement = db.prepare("SELECT d.id,d.address_extension,d.change_comm_if_case,d.functional_address,d.functional_address_field,
        d.legislated_request_address,d.protocol_info_id,d.request_address,d.request_address_field,d.request_mask,d.response_mask,d.route_selector,
        d.functional_request_address,d.physical_request_address,d.physical_response_address,c.value,s.value,t.value
        FROM vehicle_route_owners o LEFT JOIN vehicle_route_definitions d ON d.id=o.definition_id
        LEFT JOIN text_values c ON c.id=d.controller_id LEFT JOIN text_values s ON s.id=d.request_address_field_semantics_id
        LEFT JOIN text_values t ON t.id=d.transport_kind_id WHERE o.region_id=? AND o.category_id=? AND o.route_selector=?")
        .map_err(|_| unavailable())?;
    let mut rows = statement
        .query(params![region, category, selector])
        .map_err(|_| unavailable())?;
    let Some(row) = rows.next().map_err(|_| unavailable())? else {
        return Ok(("route_owner_missing".into(), Value::Null));
    };
    let mut value = json!({});
    for (index, key) in [
        "definition_id",
        "address_extension",
        "change_comm_if_case",
        "functional_address",
        "functional_address_field",
        "legislated_request_address",
        "protocol_info_id",
        "request_address",
        "request_address_field",
        "request_mask",
        "response_mask",
        "route_selector",
    ]
    .iter()
    .enumerate()
    {
        value[*key] = json!(row.get::<_, i64>(index).map_err(|_| unavailable())?);
    }
    for (index, key) in [
        "functional_request_address",
        "physical_request_address",
        "physical_response_address",
    ]
    .iter()
    .enumerate()
    {
        value[*key] = json!(
            row.get::<_, Option<i64>>(12 + index)
                .map_err(|_| unavailable())?
        );
    }
    let controller: Option<String> = row.get(15).map_err(|_| unavailable())?;
    if let Some(c) = &controller {
        label(c)?;
    }
    let semantics: String = row.get(16).map_err(|_| unavailable())?;
    let transport: String = row.get(17).map_err(|_| unavailable())?;
    label(&semantics)?;
    label(&transport)?;
    value["controller"] = json!(controller);
    value["request_address_field_semantics"] = json!(semantics);
    value["transport_kind"] = json!(transport);
    if value["route_selector"] != selector || rows.next().map_err(|_| unavailable())?.is_some() {
        return Err(unavailable());
    }
    Ok(("source_route_descriptor".into(), value))
}

pub(super) fn connections(
    db: &Connection,
    region_id: i64,
    region: &str,
    vehicle_id: i64,
    count: i64,
) -> Result<Vec<Value>, ApiError> {
    let refs = db.prepare("SELECT position,install_set_id FROM vehicle_install_references WHERE vehicle_id=? ORDER BY position")
        .map_err(|_| unavailable())?.query_map([vehicle_id], |r| Ok((r.get::<_, i64>(0)?,r.get::<_, i64>(1)?)))
        .map_err(|_| unavailable())?.collect::<Result<Vec<_>,_>>().map_err(|_| unavailable())?;
    if refs.len() as i64 != count {
        return Err(unavailable());
    }
    let mut entries = vec![];
    for (index, (ref_position, install_id)) in refs.iter().enumerate() {
        if *ref_position != index as i64 {
            return Err(unavailable());
        }
        let owners = db.prepare("SELECT o.definition_id,d.member_count FROM install_set_owners o LEFT JOIN install_set_definitions d ON d.id=o.definition_id WHERE o.region_id=? AND o.install_set_id=?")
            .map_err(|_| unavailable())?.query_map(params![region_id,install_id], |r| Ok((r.get::<_, i64>(0)?,r.get::<_, Option<i64>>(1)?)))
            .map_err(|_| unavailable())?.collect::<Result<Vec<_>,_>>().map_err(|_| unavailable())?;
        if owners.is_empty() {
            entries.push(json!({"install_reference_position":ref_position,"install_set_id":install_id,"status":"install_set_owner_missing","connection":null}));
            continue;
        }
        if owners.len() != 1 {
            return Err(unavailable());
        }
        let (definition, member_count) = owners[0];
        let expected = member_count
            .filter(|n| (0..=128).contains(n))
            .ok_or_else(unavailable)?;
        let members = db.prepare("SELECT m.position,c.id,c.category_id,c.comm_set_id,c.frame_id,c.route_selector,c.has_route FROM install_set_members m LEFT JOIN vehicle_connections c ON c.id=m.connection_id WHERE m.definition_id=? ORDER BY m.position")
            .map_err(|_| unavailable())?.query_map([definition], |r| Ok((r.get::<_,i64>(0)?,r.get::<_,i64>(1)?,r.get::<_,i64>(2)?,r.get::<_,i64>(3)?,r.get::<_,i64>(4)?,r.get::<_,i64>(5)?,r.get::<_,i64>(6)?)))
            .map_err(|_| unavailable())?.collect::<Result<Vec<_>,_>>().map_err(|_| unavailable())?;
        if members.len() as i64 != expected {
            return Err(unavailable());
        }
        for (index, (position, cid, category, comm, frame, selector, has_route)) in
            members.iter().enumerate()
        {
            if *position != index as i64 || ![0, 1].contains(has_route) {
                return Err(unavailable());
            }
            let categories = db.prepare("SELECT key,name,database_name,generation FROM ecus WHERE region=? AND category_id=?")
                .map_err(|_| unavailable())?.query_map(params![region,category], |r| Ok((r.get::<_,String>(0)?,r.get::<_,String>(1)?,r.get::<_,String>(2)?,r.get::<_,Option<i64>>(3)?)))
                .map_err(|_| unavailable())?.collect::<Result<Vec<_>,_>>().map_err(|_| unavailable())?;
            if categories.len() > 1 {
                return Err(unavailable());
            }
            let category_data = if let Some((key, name, database, generation)) = categories.first()
            {
                label(key)?;
                label(name)?;
                label(database)?;
                json!({"key":key,"source_name":name,"source_database":database,"source_generation":generation})
            } else {
                Value::Null
            };
            let (status, route) = if *has_route == 1 {
                route(db, region_id, *category, *selector)?
            } else {
                ("connection_has_no_route".into(), Value::Null)
            };
            entries.push(json!({"install_reference_position":ref_position,"install_set_id":install_id,
                "install_definition_id":definition,"member_position":position,"status":"source_connection",
                "connection":{"connection_id":cid,"category_id":category,"comm_set_id":comm,"frame_id":frame,"route_selector":selector,
                    "has_route":*has_route==1,"category_status":if category_data.is_null(){"category_missing"}else{"source_category"},
                    "category":category_data,"route_status":status,"route":route,"phone_route_binding_implemented":false,"installed_ECU_binding":null}}));
        }
    }
    Ok(entries)
}

fn lookup(
    db: &Connection,
    review: &Value,
    provenance: Value,
    q: &Query,
) -> Result<Value, ApiError> {
    let region: i64 = db
        .query_row(
            "SELECT id FROM search_regions WHERE name=?",
            [&q.region],
            |r| r.get(0),
        )
        .map_err(|_| unavailable())?;
    let mut result = json!({"operation":q.operation,"region":q.region,"source":provenance,"limits":review["limits"],
        "live_vehicle_connection":false,"auto_execute":false,"offset":q.offset});
    let (total, results) = if q.operation == "vehicles" {
        let term = format!(
            "%{}%",
            q.query
                .replace('\\', "\\\\")
                .replace('%', "\\%")
                .replace('_', "\\_")
        );
        let total: u32 = db.query_row("SELECT COUNT(*) FROM vehicle_definitions v JOIN text_values n ON n.id=v.name_id WHERE v.region_id=? AND n.value LIKE ? ESCAPE '\\'",params![region,term],|r|r.get(0))
            .map_err(|_| unavailable())?;
        let rows = db.prepare("SELECT v.vehicle_type,n.value,v.install_count FROM vehicle_definitions v JOIN text_values n ON n.id=v.name_id WHERE v.region_id=? AND n.value LIKE ? ESCAPE '\\' ORDER BY v.vehicle_type LIMIT 20 OFFSET ?")
            .map_err(|_| unavailable())?.query_map(params![region,term,q.offset],|r|Ok((r.get::<_,i64>(0)?,r.get::<_,String>(1)?,r.get::<_,i64>(2)?)))
            .map_err(|_| unavailable())?.collect::<Result<Vec<_>,_>>().map_err(|_| unavailable())?;
        result["query"] = json!(q.query);
        (
            total,
            rows.into_iter()
                .map(|(id, name, count)| vehicle(id, &name, count))
                .collect::<Result<Vec<_>, _>>()?,
        )
    } else {
        let row = db.query_row("SELECT v.id,v.vehicle_type,n.value,v.install_count FROM vehicle_definitions v JOIN text_values n ON n.id=v.name_id WHERE v.region_id=? AND v.vehicle_type=?",params![region,q.vehicle_type],
            |r|Ok((r.get::<_,i64>(0)?,r.get::<_,i64>(1)?,r.get::<_,String>(2)?,r.get::<_,i64>(3)?))).optional().map_err(|_|unavailable())?.ok_or_else(ApiError::invalid)?;
        result["vehicle"] = vehicle(row.1, &row.2, row.3)?;
        let entries = connections(db, region, &q.region, row.0, row.3)?;
        let total = entries.len() as u32;
        result["association"] =
            json!("source_vehicle_install_connection_only_no_model_year_or_engine_binding");
        (
            total,
            entries
                .into_iter()
                .skip(q.offset as usize)
                .take(PAGE)
                .collect(),
        )
    };
    let next = q.offset + results.len() as u32;
    result["next_offset"] = if next < total {
        json!(next)
    } else {
        Value::Null
    };
    result["total_entries"] = json!(total);
    result["results"] = json!(results);
    if serde_json::to_vec(&result)
        .map_err(|_| unavailable())?
        .len()
        > 512 * 1024
    {
        return Err(unavailable());
    }
    Ok(result)
}

pub(super) fn query(root: Option<&Path>, args: &Value) -> Result<Value, ApiError> {
    let q = validated(args)?;
    let Some(root) = root else {
        return Ok(
            json!({"available":false,"reason":"diagnostic_catalog_not_configured","live_vehicle_connection":false}),
        );
    };
    let (db, provenance) = toyota_did::checked_vehicle_catalog(root, REVIEW)?;
    let review: Value = serde_json::from_slice(REVIEW).map_err(|_| unavailable())?;
    lookup(&db, &review, provenance, &q)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::process::Command;

    fn fixture() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        let script = r#"
import sys,json,shutil,sqlite3
from diagnostics import toyota_vehicle,catalog
from diagnostics.test_toyota_vehicle import fixture,args
with fixture() as (root,folder,review,repin):
    with sqlite3.connect(folder/'catalog.sqlite') as db:
        db.execute('UPDATE install_set_definitions SET member_count=28 WHERE id=1')
        db.executemany('INSERT INTO install_set_members VALUES(1,?,1)', [(n,) for n in range(3,28)])
    repin()
    queries=[args(operation='vehicles',vehicle_type=None,query=q,offset=o,region=r) for q,o,r in
        [('Camry',0,'NA'),('Camry',20,'NA'),('Camry',40,'NA'),('%_',0,'NA'),('Camry',0,'EU'),('',0,'JP')]]
    queries += [args(offset=o) for o in (0,20,40,60)]
    queries += [args(region='EU'),args(vehicle_type=101)]
    catalog.save(root/'cases.json',[{'args':q,'expected':toyota_vehicle.inspect(root,**q)} for q in queries])
    shutil.copytree(root,sys.argv[1],dirs_exist_ok=True)
"#;
        let run = Command::new("python3")
            .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
            .args(["-c", script, dir.path().to_str().unwrap()])
            .output()
            .unwrap();
        assert!(
            run.status.success(),
            "{}",
            String::from_utf8_lossy(&run.stderr)
        );
        dir
    }

    fn open(path: &Path) -> Result<(Connection, Value), ApiError> {
        toyota_did::checked_vehicle_catalog_reviews(
            path,
            &std::fs::read(path.join("review.json")).unwrap(),
            &std::fs::read(path.join("did-review.json")).unwrap(),
            &std::fs::read(path.join("vehicle-review.json")).unwrap(),
        )
    }

    #[test]
    fn vehicle_lookup_matches_python_for_regions_duplicates_paging_and_nullable_routes() {
        let dir = fixture();
        let (db, source) = open(dir.path()).unwrap();
        let review: Value =
            serde_json::from_slice(&std::fs::read(dir.path().join("vehicle-review.json")).unwrap())
                .unwrap();
        let cases: Vec<Value> =
            serde_json::from_slice(&std::fs::read(dir.path().join("cases.json")).unwrap()).unwrap();
        assert_eq!(cases.len(), 12);
        for case in cases {
            let q = validated(&case["args"]).unwrap();
            assert_eq!(
                lookup(&db, &review, source.clone(), &q).unwrap(),
                case["expected"],
                "{}",
                case["args"]
            );
        }
        assert!(db.execute("DELETE FROM vehicle_definitions", []).is_err());
    }

    #[test]
    fn vehicle_lookup_requires_exact_bounded_selector_schema() {
        let good = json!({"operation":"vehicles","region":"NA","query":"Camry","vehicle_type":null,"offset":0});
        assert!(validated(&good).is_ok());
        for (key, value) in [
            ("operation", json!("scan")),
            ("region", json!("US")),
            ("offset", json!(true)),
            ("offset", json!(100001)),
            ("offset", json!(-1)),
            ("vehicle_type", json!(true)),
            ("vehicle_type", json!(0)),
            ("vehicle_type", json!(65536)),
            ("vehicle_type", json!(100)),
            ("query", json!("é".repeat(65))),
            ("execute", json!(true)),
            ("owner", json!("other")),
        ] {
            let mut bad = good.clone();
            bad[key] = value;
            assert!(validated(&bad).is_err(), "{bad}");
        }
        for key in ["operation", "region", "query", "vehicle_type", "offset"] {
            let mut bad = good.clone();
            bad.as_object_mut().unwrap().remove(key);
            assert!(validated(&bad).is_err());
        }
    }

    #[test]
    fn vehicle_evidence_or_review_changes_are_rejected() {
        let dir = fixture();
        for name in [
            "source/vehicle-facts.txt",
            "source/catalog.sqlite",
            "source/metadata.json",
            "source/did-memberships.json",
        ] {
            let path = dir.path().join(name);
            let bytes = std::fs::read(&path).unwrap();
            std::fs::write(&path, [bytes.as_slice(), b"changed"].concat()).unwrap();
            assert!(open(dir.path()).is_err(), "{name}");
            std::fs::write(&path, bytes).unwrap();
        }
        let path = dir.path().join("vehicle-review.json");
        let review: Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
        for (key, value) in [
            ("kind", json!("guess")),
            ("commit", json!("changed")),
            ("base_review_sha256", json!("changed")),
            ("did_review_sha256", json!("changed")),
        ] {
            let mut bad = review.clone();
            bad[key] = value;
            std::fs::write(&path, serde_json::to_vec(&bad).unwrap()).unwrap();
            assert!(open(dir.path()).is_err());
        }
        std::fs::write(&path, serde_json::to_vec(&review).unwrap()).unwrap();
        let source = dir.path().join("source/vehicle-facts.txt");
        std::fs::rename(&source, dir.path().join("original")).unwrap();
        std::os::unix::fs::symlink(dir.path().join("original"), &source).unwrap();
        assert!(open(dir.path()).is_err());
    }

    #[test]
    #[ignore = "requires separately prepared ignored source catalog and digest oracle"]
    fn vehicle_prepared_source_pages_match_python_across_all_source_regions() {
        use std::io::{BufRead, BufReader};
        let root = Path::new(env!("CARGO_MANIFEST_DIR"))
            .parent()
            .unwrap()
            .join("artifacts/obd-catalog");
        let manifest: Value = serde_json::from_slice(
            &std::fs::read(root.join("toyota-vehicle-oracle-build.json")).unwrap(),
        )
        .unwrap();
        let digest = |data: &[u8]| format!("{:x}", Sha256::digest(data));
        assert_eq!(manifest["review_sha256"], digest(REVIEW));
        assert_eq!(
            manifest["python_sha256"],
            digest(
                &std::fs::read(
                    root.parent()
                        .unwrap()
                        .parent()
                        .unwrap()
                        .join("diagnostics/toyota_vehicle.py")
                )
                .unwrap()
            )
        );
        let oracle = std::fs::read(root.join("toyota-vehicle-oracle.jsonl")).unwrap();
        assert_eq!(manifest["sha256"], digest(&oracle));
        let (db, source) = toyota_did::checked_vehicle_catalog(&root, REVIEW).unwrap();
        let review: Value = serde_json::from_slice(REVIEW).unwrap();
        let mut count = 0;
        for line in BufReader::new(oracle.as_slice()).lines() {
            let case: Value = serde_json::from_str(&line.unwrap()).unwrap();
            let q = validated(&case["args"]).unwrap();
            let result = lookup(&db, &review, source.clone(), &q).unwrap();
            assert_eq!(
                digest(&serde_json::to_vec(&result).unwrap()),
                case["expected_sha256"],
                "{}",
                case["args"]
            );
            count += 1;
        }
        assert_eq!(manifest["cases"], count);
        eprintln!(
            "Toyota vehicle source audit: {} vehicles, {count} pages agree",
            manifest["source_vehicle_records"]
        );
    }
}
