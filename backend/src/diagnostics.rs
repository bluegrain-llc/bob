//! Read-only diagnostic knowledge queries. No adapter or Python subprocess.
use super::*;
use rusqlite::{Connection, OpenFlags, params_from_iter, types::Value as SqlValue};
use serde_json::{Value, json};
use std::path::Path;

const RESULT_LIMIT: usize = 512 * 1024;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    operation: String,
    query: String,
    dataset: String,
    year: String,
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "diagnostic_catalog_unavailable",
        "The diagnostics catalog is unavailable or has not been built. No vehicle connection was made",
    )
}

fn read_json(root: &Path, name: &str) -> Result<Value, ApiError> {
    let file = std::fs::File::open(root.join(name)).map_err(|_| unavailable())?;
    if file.metadata().map_err(|_| unavailable())?.len() > 2 * 1024 * 1024 {
        return Err(unavailable());
    }
    serde_json::from_reader(file).map_err(|_| unavailable())
}

#[cfg(test)]
fn query(root: Option<&Path>, args: &Value) -> Result<Value, ApiError> {
    query_scoped(root, args, None)
}

#[cfg(test)]
pub(super) fn query_for_owner(
    root: Option<&Path>,
    args: &Value,
    owner: &str,
) -> Result<Value, ApiError> {
    query_scoped(root, args, Some(owner))
}

pub(super) fn query_with_roots(
    catalog: Option<&Path>,
    data: &Path,
    args: &Value,
    owner: &str,
) -> Result<Value, ApiError> {
    let root = match args["operation"].as_str() {
        Some(
            "observations" | "measurements" | "phone_captures" | "problem_reports"
            | "obd_observations",
        ) => Some(data),
        _ => catalog,
    };
    query_scoped(root, args, Some(owner))
}

fn query_scoped(root: Option<&Path>, args: &Value, owner: Option<&str>) -> Result<Value, ApiError> {
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if ![
        "status",
        "sources",
        "metrics",
        "plans",
        "evidence",
        "references",
        "context",
        "observations",
        "measurements",
        "readiness",
        "coverage_card",
        "phone_captures",
        "problem_reports",
        "obd_observations",
    ]
    .contains(&q.operation.as_str())
        || q.query.len() > 256
        || q.query.split_whitespace().count() > 8
        || q.dataset.len() > 128
        || q.year.len() > 4
    {
        return Err(ApiError::invalid());
    }
    let year = if q.year.is_empty() {
        None
    } else {
        let value = q.year.parse::<i64>().map_err(|_| ApiError::invalid())?;
        if !(2000..=2099).contains(&value) {
            return Err(ApiError::invalid());
        }
        Some(value)
    };
    if ["plans", "evidence", "context", "readiness", "coverage_card"]
        .contains(&q.operation.as_str())
        && (q.dataset.is_empty() || year.is_none())
    {
        return Err(ApiError::invalid());
    }
    if q.operation == "metrics" && year.is_some() {
        // Raw definitions have no inferred year applicability. Ask for plans.
        return Err(ApiError::invalid());
    }
    if ["observations", "measurements", "phone_captures"].contains(&q.operation.as_str())
        && owner.is_none()
    {
        return Err(ApiError::invalid());
    }
    if q.operation == "obd_observations" {
        return obd_observations::query(
            root.ok_or_else(ApiError::invalid)?,
            owner.ok_or_else(ApiError::invalid)?,
            args,
        );
    }
    if q.operation == "problem_reports" {
        let owner = owner.ok_or_else(ApiError::invalid)?;
        return problem_reports::query(root.ok_or_else(ApiError::invalid)?, owner, args);
    }
    let Some(root) = root else {
        return Ok(
            json!({"available":false,"reason":"diagnostic_catalog_not_configured","live_vehicle_connection":false}),
        );
    };
    if q.operation == "phone_captures" {
        if !root.join("phone-captures.sqlite3").exists() {
            return Ok(
                json!({"available":true,"operation":q.operation,"results":[],"live_vehicle_connection":false}),
            );
        }
        if q.query.len() == 64
            && q.query
                .bytes()
                .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        {
            let item =
                phone_diagnostics::inspect(root, owner.ok_or_else(ApiError::invalid)?, &q.query)?;
            let results: Vec<_> = item
                .into_iter()
                .filter(|v| {
                    (q.dataset.is_empty() || v["capture"]["vehicle"]["dataset"] == q.dataset)
                        && year.is_none_or(|y| v["capture"]["vehicle"]["year"] == y)
                })
                .collect();
            return Ok(
                json!({"available":true,"operation":q.operation,"results":results,"live_vehicle_connection":false}),
            );
        }
    }
    if q.operation == "status" {
        let mut coverage = read_json(root, "coverage.json")?;
        if let Some(obj) = coverage.as_object_mut() {
            obj.remove("scope");
            obj.remove("datasets");
        }
        let plans = if root.join("read-plan-summary.json").is_file() {
            let mut value = read_json(root, "read-plan-summary.json")?;
            if let Some(obj) = value.as_object_mut() {
                obj.remove("years_by_nameplate");
            }
            value
        } else {
            Value::Null
        };
        return Ok(
            json!({"available":true,"coverage":coverage,"read_plans":plans,"live_vehicle_connection":false}),
        );
    }
    let results = if q.operation == "sources" {
        let sources: Value = serde_json::from_str(include_str!("../../diagnostics/sources.json"))
            .map_err(|_| unavailable())?;
        let words: Vec<_> = q
            .query
            .to_lowercase()
            .split_whitespace()
            .map(str::to_owned)
            .collect();
        sources["sources"]
            .as_array()
            .ok_or_else(unavailable)?
            .iter()
            .filter(|entry| {
                words
                    .iter()
                    .all(|word| entry.to_string().to_lowercase().contains(word))
            })
            .take(10)
            .cloned()
            .collect::<Vec<_>>()
    } else {
        let (file, table, column, order) = match q.operation.as_str() {
            "metrics" => (
                "catalog.sqlite3",
                "definitions",
                "definition",
                "dataset,signal_id",
            ),
            "plans" => (
                "read-plans.sqlite3",
                "plans",
                "plan",
                "signal_id,command_id",
            ),
            "evidence" => (
                "fixture-evidence.sqlite3",
                "evidence",
                "evidence",
                "command_id",
            ),
            "references" => ("references.sqlite3", "records", "definition", "kind,key"),
            "coverage_card" => ("coverage-cards.sqlite3", "cards", "card", "dataset,year"),
            "context" => (
                "vehicle-context.sqlite3",
                "contexts",
                "context",
                "dataset,year",
            ),
            "readiness" => ("readiness.sqlite3", "readiness", "audit", "dataset,year"),
            "observations" => ("captures.sqlite3", "captures", "summary", "capture_id"),
            "phone_captures" => (
                "phone-captures.sqlite3",
                "phone_captures",
                "summary",
                "rowid DESC",
            ),
            "measurements" => (
                "capture-metrics.sqlite3",
                "measurements",
                "result",
                "derivation_id",
            ),
            _ => return Err(ApiError::invalid()),
        };
        let db = Connection::open_with_flags(
            root.join(file),
            OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
        )
        .map_err(|_| unavailable())?;
        let mut clauses = Vec::new();
        let mut values: Vec<SqlValue> = Vec::new();
        if ["observations", "measurements", "phone_captures"].contains(&q.operation.as_str()) {
            // Authenticated application identity, never an AI/tool argument.
            clauses.push("owner=?".to_owned());
            values.push(owner.ok_or_else(ApiError::invalid)?.to_owned().into());
        }
        if !q.dataset.is_empty() {
            if q.operation == "references" {
                return Err(ApiError::invalid());
            }
            clauses.push("dataset=?".to_owned());
            values.push(q.dataset.clone().into());
        }
        if let Some(year) = year {
            if ![
                "plans",
                "evidence",
                "context",
                "readiness",
                "coverage_card",
                "observations",
                "measurements",
                "phone_captures",
            ]
            .contains(&q.operation.as_str())
            {
                return Err(ApiError::invalid());
            }
            clauses.push("year=?".to_owned());
            values.push(year.into());
        }
        for word in q.query.split_whitespace() {
            let field = if q.operation == "evidence" {
                "command_id"
            } else {
                "search_text"
            };
            clauses.push(format!("{field} LIKE ? ESCAPE '\\'"));
            values.push(
                format!(
                    "%{}%",
                    word.replace('\\', "\\\\")
                        .replace('%', "\\%")
                        .replace('_', "\\_")
                )
                .into(),
            );
        }
        let filter = if clauses.is_empty() {
            "1".into()
        } else {
            clauses.join(" AND ")
        };
        // Only fixed table/column/order identifiers enter SQL; user data binds.
        let sql = format!("SELECT {column} FROM {table} WHERE {filter} ORDER BY {order} LIMIT 10");
        let mut statement = db.prepare(&sql).map_err(|_| unavailable())?;
        let rows = statement
            .query_map(params_from_iter(values), |r| r.get::<_, String>(0))
            .map_err(|_| unavailable())?;
        let mut results = Vec::new();
        let mut bytes = 0;
        for row in rows {
            let raw = row.map_err(|_| unavailable())?;
            bytes += raw.len();
            if bytes > RESULT_LIMIT {
                return Err(unavailable());
            }
            results.push(serde_json::from_str(&raw).map_err(|_| unavailable())?);
        }
        results
    };
    Ok(
        json!({"available":true,"operation":q.operation,"results":results,"limit":10,
        "live_vehicle_connection":false,"retained_evidence_rechecked_by_native_query":false,
        "limits":"Source data, replay candidates and retained unverified observations/decoding candidates only. Native lookup reads owner-filtered compiled summaries/results; raw capture, source and derived-file integrity are not rechecked here. Stored integrity fields describe derivation-time checks. Retain origin, decoder version, debug flags and applicability limits. No healthy/fault, all-trim compatibility or flash capability is established."}),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    #[ignore = "requires python3 -m diagnostics.source_pack prepare and GARAGEAID_TEST_PUBLIC_PACK"]
    fn fresh_public_pack_serves_native_queries_and_honest_source_gates() {
        let root = crate::environment::var_os("GARAGEAID_TEST_PUBLIC_PACK")
            .map(std::path::PathBuf::from)
            .expect("set GARAGEAID_TEST_PUBLIC_PACK to the immutable prepared root");
        for operation in ["status", "sources", "metrics", "references"] {
            let result = query(
                Some(&root),
                &json!({"operation":operation,"query":"","dataset":"","year":""}),
            )
            .unwrap();
            assert_eq!(result["available"], true, "{operation}");
        }
        let metrics = query(
            Some(&root),
            &json!({"operation":"metrics","query":"engine","dataset":"SAEJ1979","year":""}),
        )
        .unwrap();
        assert!(!metrics["results"].as_array().unwrap().is_empty());
        let app_map = query(
            Some(&root),
            &json!({"operation":"references","query":"reader-map:","dataset":"","year":""}),
        )
        .unwrap();
        let app_rows = app_map["results"].as_array().unwrap();
        assert_eq!(app_rows.len(), 5);
        for row in app_rows {
            assert_eq!(row["kind"], "reader_app_capability_map");
            assert_eq!(row["vehicle_verified"], false);
            assert_eq!(row["auto_execute"], false);
            assert!(row["installed_binding"].is_null());
            assert_eq!(row["provenance"]["reviewed_at"], "2026-12-08");
        }
        for operation in ["plans", "evidence", "context", "readiness", "coverage_card"] {
            let result = query(
                Some(&root),
                &json!({"operation":operation,"query":"","dataset":"Ford-F-150","year":"2000"}),
            )
            .unwrap();
            assert_eq!(result["available"], true, "{operation}");
        }
        super::super::core_readings::Snapshot::open(&root).unwrap();
        super::super::faults_readiness::audit(&root, "0101").unwrap();
        assert!(super::super::faults_readiness::audit(&root, "03").is_err());
        assert!(super::super::faults_readiness::audit(&root, "020200").is_err());
        let vectors: Value = serde_json::from_str(include_str!(
            "../../diagnostics/standard-identity-vectors.json"
        ))
        .unwrap();
        let case = &vectors["cases"][0];
        let doc = json!({"events":case["events"],"vehicle":{}});
        let identity = super::super::standard_identity::analyze(
            &root,
            &doc,
            case["event_index"].as_u64().unwrap() as usize,
        )
        .unwrap();
        assert_eq!(identity["status"], case["expected_status"]);
    }

    #[test]
    #[ignore = "requires the explicit redistributable vehicle pack"]
    fn released_priority_pack_serves_native_queries_and_standard_analysis() {
        let root = crate::environment::var_os("GARAGEAID_TEST_VEHICLE_PACK")
            .map(std::path::PathBuf::from)
            .expect("set GARAGEAID_TEST_VEHICLE_PACK to the verified release pack");
        for (dataset, first, last) in [
            ("Mitsubishi-Montero", 2000, 2006),
            ("Chevrolet-Traverse", 2009, 2026),
        ] {
            for year in first..=last {
                let args = json!({"operation":"coverage_card","query":"","dataset":dataset,"year":year.to_string()});
                let result = query(Some(&root), &args).unwrap();
                let cards = result["results"].as_array().unwrap();
                assert_eq!(cards.len(), 1);
                assert_eq!(cards[0]["year"], year);
                assert_eq!(cards[0]["installed_engine_ECU_binding"], "not_established");
                assert!(cards[0]["configuration_count"].as_u64().unwrap() > 0);
            }
        }
        let metrics = query(Some(&root), &json!({"operation":"metrics","query":"temperature","dataset":"Chevrolet-Traverse","year":""})).unwrap();
        assert!(!metrics["results"].as_array().unwrap().is_empty());
        let plans = query(Some(&root), &json!({"operation":"plans","query":"temperature","dataset":"Chevrolet-Traverse","year":"2012"})).unwrap();
        assert!(!plans["results"].as_array().unwrap().is_empty());
        let missing = query(
            Some(&root),
            &json!({"operation":"metrics","query":"","dataset":"Mitsubishi-Montero","year":""}),
        )
        .unwrap();
        assert_eq!(missing["results"], json!([]));
        for year in 2000..=2006 {
            let references = query(
                Some(&root),
                &json!({"operation":"references",
                "query":format!("montero_checkpoint_preparation montero-checkpoint:{year}"),
                "dataset":"","year":""}),
            )
            .unwrap();
            let rows = references["results"].as_array().unwrap();
            assert_eq!(rows.len(), 1);
            assert_eq!(rows[0]["definition"]["year"], year);
            assert!(rows[0]["definition"]["installed_binding"].is_null());
            assert_eq!(
                rows[0]["definition"]["missing_modules"]["transmission"],
                "no_exact_Montero_read_definition"
            );
        }
        let mut_source = query(
            Some(&root),
            &json!({"operation":"references",
            "query":"montero_source_read_recipe libmut:rpm","dataset":"","year":""}),
        )
        .unwrap();
        assert_eq!(
            mut_source["results"][0]["definition"]["transport"]["baud"],
            15625
        );
        assert!(mut_source["results"][0]["definition"]["Montero_binding"].is_null());
        for year in 2009..=2026 {
            let references = query(
                Some(&root),
                &json!({"operation":"references",
                "query":format!("traverse_checkpoint_preparation traverse-checkpoint:{year}"),
                "dataset":"","year":""}),
            )
            .unwrap();
            let rows = references["results"].as_array().unwrap();
            assert_eq!(rows.len(), 1);
            assert_eq!(rows[0]["definition"]["year"], year);
            assert!(rows[0]["definition"]["installed_binding"].is_null());
            assert_eq!(
                rows[0]["definition"]["module_outcomes"]["SRS"],
                "missing_exact_Traverse_module_recipe"
            );
        }
        let traverse_fact = query(
            Some(&root),
            &json!({"operation":"references",
            "query":"traverse_manufacturer_fact gm-matrix:2025:LK0","dataset":"","year":""}),
        )
        .unwrap();
        assert_eq!(
            traverse_fact["results"][0]["definition"]["engine_RPO"],
            "LK0"
        );
        assert_eq!(
            traverse_fact["results"][0]["definition"]["transmission_labels"],
            json!(["MF8"])
        );
        let thermal_route = query(
            Some(&root),
            &json!({"operation":"references",
            "query":"traverse_source_read_recipe traverse-source:TRAVERSE_ATF_T_VAR_3","dataset":"","year":""}),
        )
        .unwrap();
        assert_eq!(
            thermal_route["results"][0]["definition"]["transmit_id"],
            "7E1"
        );
        assert_eq!(
            thermal_route["results"][0]["definition"]["response_ecu"],
            "7E9"
        );
        assert!(thermal_route["results"][0]["definition"]["installed_binding"].is_null());
        // The same distributed pins must also open the native phone interpreter.
        super::super::core_readings::Snapshot::open(&root).unwrap();
    }

    #[test]
    fn candidate_audit_preserves_unknown_readiness_and_exact_year() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("readiness.sqlite3");
        let db = Connection::open(&path).unwrap();
        db.execute_batch(
            "CREATE TABLE readiness(dataset TEXT,year INTEGER,search_text TEXT,audit TEXT)",
        )
        .unwrap();
        let audit = json!({"dataset":"Honda-Civic","year":2000,"catalog_ready":null,
            "gate_counts":{"source_integrity":{"pass":1},"configuration_metric_binding":{"unknown":1}}});
        db.execute(
            "INSERT INTO readiness VALUES('Honda-Civic',2000,'candidate audit',?1)",
            [audit.to_string()],
        )
        .unwrap();
        drop(db);
        let args =
            json!({"operation":"readiness","query":"","dataset":"Honda-Civic","year":"2000"});
        let before = std::fs::read(&path).unwrap();
        let result = query(Some(dir.path()), &args).unwrap();
        assert_eq!(result["results"], json!([audit]));
        assert!(result["results"][0]["catalog_ready"].is_null());
        let mut missing_year = args.clone();
        missing_year["year"] = json!("");
        assert!(query(Some(dir.path()), &missing_year).is_err());
        let mut other_year = args;
        other_year["year"] = json!("2001");
        assert_eq!(
            query(Some(dir.path()), &other_year).unwrap()["results"],
            json!([])
        );
        assert_eq!(before, std::fs::read(&path).unwrap());
    }

    #[test]
    fn reads_only_existing_indexes_and_keeps_years_and_literals_separate() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("read-plans.sqlite3");
        let db = Connection::open(&path).unwrap();
        db.execute_batch("CREATE TABLE plans(dataset TEXT,year INTEGER,signal_id TEXT,command_id TEXT,search_text TEXT,plan TEXT)").unwrap();
        for year in [2000, 2018] {
            db.execute("INSERT INTO plans VALUES('Honda-Civic',?1,'TEMP','7E0.7E8.221234','Test temperature',?2)",
                rusqlite::params![year, json!({"year":year,"auto_execute":false,"healthy_reference":null}).to_string()]).unwrap();
        }
        drop(db);
        let args = json!({"operation":"plans","query":"temperature","dataset":"Honda-Civic","year":"2000"});
        let result = query(Some(dir.path()), &args).unwrap();
        assert_eq!(result["results"].as_array().unwrap().len(), 1);
        assert_eq!(result["results"][0]["year"], 2000);
        assert_eq!(result["live_vehicle_connection"], false);
        let mut literal = args.clone();
        literal["query"] = json!("% OR 1=1");
        assert_eq!(
            query(Some(dir.path()), &literal).unwrap()["results"],
            json!([])
        );
        let before = std::fs::read(&path).unwrap();
        query(Some(dir.path()), &args).unwrap();
        assert_eq!(before, std::fs::read(&path).unwrap());
        let missing = json!({"operation":"metrics","query":"","dataset":"","year":""});
        assert!(query(Some(dir.path()), &missing).is_err());
        assert!(!dir.path().join("catalog.sqlite3").exists());
    }

    #[test]
    fn disabled_catalog_and_bad_arguments_never_claim_vehicle_access() {
        let status = json!({"operation":"status","query":"","dataset":"","year":""});
        assert_eq!(query(None, &status).unwrap()["available"], false);
        for bad in [
            json!({"operation":"flash","query":"","dataset":"","year":""}),
            json!({"operation":"plans","query":"","dataset":"Honda-Civic","year":"1999"}),
            json!({"operation":"context","query":"","dataset":"Ford-F-150","year":""}),
            json!({"operation":"context","query":"","dataset":"","year":"2004"}),
            json!({"operation":"metrics","query":"","dataset":"Honda-Civic","year":"2018"}),
            json!({"operation":"coverage_card","query":"","dataset":"Ford-F-150","year":""}),
            json!({"operation":"coverage_card","query":"","dataset":"","year":"2000"}),
            json!({"operation":"status","query":"","dataset":"","year":"","path":"/etc/passwd"}),
        ] {
            assert!(query(None, &bad).is_err());
        }
    }

    #[test]
    fn retained_observations_require_server_owner_and_remain_read_only() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("captures.sqlite3");
        let db = Connection::open(&path).unwrap();
        db.execute_batch("CREATE TABLE captures(capture_id TEXT,owner TEXT,dataset TEXT,year INTEGER,search_text TEXT,summary TEXT)").unwrap();
        for (id, owner, year) in [
            ("a", "owner-a", 2012),
            ("b", "owner-b", 2012),
            ("c", "owner-a", 2013),
            ("d", "local", 2012),
        ] {
            db.execute("INSERT INTO captures VALUES(?1,?2,'Toyota-Camry',?3,'car_100%',?4)",
                rusqlite::params![id, owner, year, json!({"capture_id":id,"origin":"simulator","vehicle_verified":false,"metric_configuration_binding":"not_established"}).to_string()]).unwrap();
        }
        drop(db);
        let before = std::fs::read(&path).unwrap();
        let args = json!({"operation":"observations","query":"car_100%","dataset":"Toyota-Camry","year":"2012"});
        assert!(query(Some(dir.path()), &args).is_err());
        let result = query_for_owner(Some(dir.path()), &args, "owner-a").unwrap();
        assert_eq!(result["results"].as_array().unwrap().len(), 1);
        assert_eq!(result["results"][0]["capture_id"], "a");
        assert_eq!(result["results"][0]["vehicle_verified"], false);
        assert_eq!(
            query_for_owner(Some(dir.path()), &args, "owner-b").unwrap()["results"][0]["capture_id"],
            "b"
        );
        let mut malicious = args.clone();
        malicious["owner"] = json!("owner-b");
        assert!(query_for_owner(Some(dir.path()), &malicious, "owner-a").is_err());
        assert_eq!(before, std::fs::read(&path).unwrap());
    }

    #[test]
    fn context_keeps_primary_conflicts_and_engine_binding_limits() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("vehicle-context.sqlite3");
        let db = Connection::open(&path).unwrap();
        db.execute_batch(
            "CREATE TABLE contexts(dataset TEXT,year INTEGER,search_text TEXT,context TEXT)",
        )
        .unwrap();
        for year in [2024, 2025] {
            let item = json!({"dataset":"Toyota-Camry","year":year,"metric_configuration_binding":"not_established","catalog_ready":false,
                "warnings":if year == 2025 {vec!["generation_claim_contradicted_by_primary_source"]} else {vec![]}});
            db.execute(
                "INSERT INTO contexts VALUES('Toyota-Camry',?1,?2,?2)",
                rusqlite::params![year, item.to_string()],
            )
            .unwrap();
        }
        drop(db);
        let before = std::fs::read(&path).unwrap();
        let args = json!({"operation":"context","query":"","dataset":"Toyota-Camry","year":"2025"});
        let result = query(Some(dir.path()), &args).unwrap();
        assert_eq!(result["results"].as_array().unwrap().len(), 1);
        assert_eq!(result["results"][0]["year"], 2025);
        assert_eq!(
            result["results"][0]["warnings"][0],
            "generation_claim_contradicted_by_primary_source"
        );
        assert_eq!(result["results"][0]["catalog_ready"], false);
        assert_eq!(
            result["results"][0]["metric_configuration_binding"],
            "not_established"
        );
        assert_eq!(before, std::fs::read(&path).unwrap());
    }

    #[test]
    fn attributed_measurements_keep_values_blocked_results_and_owner_scope() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("capture-metrics.sqlite3");
        let db = Connection::open(&path).unwrap();
        db.execute_batch("CREATE TABLE measurements(derivation_id TEXT,owner TEXT,dataset TEXT,year INTEGER,search_text TEXT,result TEXT)").unwrap();
        for (id, owner, decoded) in [
            ("a", "owner-a", json!({"value":1726.0,"unit":"rpm"})),
            ("b", "owner-b", json!({"value":1000.0,"unit":"rpm"})),
            ("c", "owner-a", Value::Null),
        ] {
            db.execute("INSERT INTO measurements VALUES(?1,?2,'Toyota-Camry',2012,'RPM',?3)",
                rusqlite::params![id, owner, json!({"derivation_id":id,"decoded":decoded,"vehicle_verified":false,"metric_configuration_binding":"not_established"}).to_string()]).unwrap();
        }
        drop(db);
        let before = std::fs::read(&path).unwrap();
        let args = json!({"operation":"measurements","query":"RPM","dataset":"Toyota-Camry","year":"2012"});
        assert!(query(Some(dir.path()), &args).is_err());
        let results = query_for_owner(Some(dir.path()), &args, "owner-a").unwrap();
        assert_eq!(results["results"].as_array().unwrap().len(), 2);
        assert_eq!(
            results["results"][0]["decoded"]["value"].as_f64(),
            Some(1726.0)
        );
        assert!(results["results"][1]["decoded"].is_null());
        assert_eq!(
            query_for_owner(Some(dir.path()), &args, "owner-b").unwrap()["results"]
                .as_array()
                .unwrap()
                .len(),
            1
        );
        assert_eq!(before, std::fs::read(&path).unwrap());
    }
}
