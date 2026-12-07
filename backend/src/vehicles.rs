//! Shared model discovery and private car registrations. No vehicle I/O.
use super::*;
use axum::extract::{Extension, Path};
use rusqlite::{Connection, OpenFlags, OptionalExtension, params};
use serde_json::{Value, json};

#[derive(Deserialize, Serialize, PartialEq, Debug)]
#[serde(deny_unknown_fields)]
pub(super) struct Vehicle {
    id: String,
    name: String,
    dataset: String,
    year: u16,
}

pub(super) fn valid_dataset(dataset: &str) -> bool {
    !dataset.is_empty()
        && dataset.len() <= 128
        && dataset
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
}

fn storage(_: impl std::fmt::Display) -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "vehicle_store_unavailable",
        "Could not open the car list. Try again",
    )
}

fn row(r: &rusqlite::Row<'_>) -> rusqlite::Result<Vehicle> {
    Ok(Vehicle {
        id: r.get(0)?,
        name: r.get(1)?,
        dataset: r.get(2)?,
        year: r.get(3)?,
    })
}

fn lookup(store: &store::Store, owner: &str, id: &str) -> Result<Option<Vehicle>, ApiError> {
    let db = store.0.lock().map_err(storage)?;
    db.query_row(
        "SELECT id,name,dataset,year FROM vehicles WHERE owner=?1 AND id=?2",
        params![owner, id],
        row,
    )
    .optional()
    .map_err(storage)
}

fn register(store: &store::Store, owner: &str, v: Vehicle) -> Result<Vehicle, ApiError> {
    if Uuid::parse_str(&v.id).is_err()
        || Uuid::parse_str(&v.id).unwrap().to_string() != v.id
        || v.name.trim().is_empty()
        || v.name.len() > 128
        || v.name.chars().any(char::is_control)
        || !valid_dataset(&v.dataset)
        || !(2000..=2099).contains(&v.year)
    {
        return Err(ApiError::invalid());
    }
    let db = store.0.lock().map_err(storage)?;
    db.execute(
        "INSERT OR IGNORE INTO vehicles VALUES(?1,?2,?3,?4,?5)",
        params![owner, v.id, v.name, v.dataset, v.year],
    )
    .map_err(storage)?;
    let saved = db
        .query_row(
            "SELECT id,name,dataset,year FROM vehicles WHERE owner=?1 AND id=?2",
            params![owner, v.id],
            row,
        )
        .map_err(storage)?;
    if saved != v {
        return Err(ApiError::new(
            StatusCode::CONFLICT,
            "vehicle_conflict",
            "This ID is already registered with different car details. Refresh the list",
        ));
    }
    Ok(saved)
}

/// Free-text legacy references remain supplied claims; registered references are checked.
pub(super) fn check_capture(
    store: &store::Store,
    owner: &str,
    reference: &str,
    dataset: &str,
    year: u16,
) -> Result<(), ApiError> {
    if let Some(id) = reference.strip_prefix("vehicle:") {
        let car = lookup(store, owner, id)?.ok_or_else(|| {
            ApiError::new(
                StatusCode::NOT_FOUND,
                "vehicle_not_found",
                "The car was not found in your account",
            )
        })?;
        if car.dataset != dataset || car.year != year {
            return Err(ApiError::invalid());
        }
    }
    Ok(())
}

pub(super) async fn create(
    State(s): State<AppState>,
    Extension(identity): Extension<conversation::Identity>,
    Json(v): Json<Vehicle>,
) -> Result<Json<Value>, ApiError> {
    Ok(Json(json!(register(&s.store, &identity.0, v)?)))
}

pub(super) async fn list(
    State(s): State<AppState>,
    Extension(identity): Extension<conversation::Identity>,
) -> Result<Json<Value>, ApiError> {
    let db = s.store.0.lock().map_err(storage)?;
    let mut stmt = db
        .prepare("SELECT id,name,dataset,year FROM vehicles WHERE owner=?1 ORDER BY name,id")
        .map_err(storage)?;
    let cars = stmt
        .query_map([&identity.0], row)
        .map_err(storage)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(storage)?;
    Ok(Json(json!({"schema_version":1,"vehicles":cars})))
}

pub(super) fn query(store: &store::Store, owner: &str, args: &Value) -> Result<Value, ApiError> {
    #[derive(Deserialize)]
    #[serde(deny_unknown_fields)]
    struct Query {
        operation: String,
        query: String,
        dataset: String,
        year: String,
    }
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if q.operation != "vehicles"
        || q.query.len() > 256
        || q.dataset.len() > 128
        || (!q.year.is_empty()
            && !q
                .year
                .parse::<u16>()
                .is_ok_and(|y| (2000..=2099).contains(&y)))
    {
        return Err(ApiError::invalid());
    }
    let db = store.0.lock().map_err(storage)?;
    let mut stmt = db.prepare("SELECT id,name,dataset,year FROM vehicles WHERE owner=?1 AND (?2='' OR dataset=?2) AND (?3='' OR year=CAST(?3 AS INTEGER)) AND instr(lower(id || ' ' || name),lower(?4))>0 ORDER BY name,id LIMIT 10").map_err(storage)?;
    let cars = stmt
        .query_map(params![owner, q.dataset, q.year, q.query], row)
        .map_err(storage)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(storage)?;
    Ok(
        json!({"available":true,"operation":"vehicles","results":cars,"vehicle_identity_verified":false,"live_vehicle_connection":false}),
    )
}

pub(super) async fn captures(
    State(s): State<AppState>,
    Extension(identity): Extension<conversation::Identity>,
    Path(id): Path<String>,
) -> Result<Json<Value>, ApiError> {
    lookup(&s.store, &identity.0, &id)?.ok_or_else(|| {
        ApiError::new(
            StatusCode::NOT_FOUND,
            "vehicle_not_found",
            "The car was not found in your account",
        )
    })?;
    let root = s.config.diagnostics_data_root();
    tokio::task::spawn_blocking(move || {
        let path = root.join("phone-captures.sqlite3");
        if !path.exists() { return Ok(Json(json!({"results":[]}))); }
        let db = Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY).map_err(storage)?;
        let mut stmt = db.prepare("SELECT summary FROM phone_captures WHERE owner=?1 AND json_extract(summary,'$.vehicle_claim.reference')=?2 ORDER BY rowid DESC LIMIT 100").map_err(storage)?;
        let rows = stmt.query_map(params![identity.0,format!("vehicle:{id}")], |r| r.get::<_,String>(0)).map_err(storage)?;
        let mut results = Vec::new();
        for raw in rows { results.push(serde_json::from_str::<Value>(&raw.map_err(storage)?).map_err(storage)?); }
        Ok(Json(json!({"results":results})))
    }).await.map_err(storage)?
}

// Read on every request: a catalog data replacement needs no phone release.
fn model_catalog(root: Option<&std::path::Path>) -> Result<Value, ApiError> {
    let Some(root) = root else {
        return Ok(json!({"schema_version":1,"models":[],"catalog_available":false}));
    };
    let path = root.join("coverage-cards.sqlite3");
    if !path.exists() {
        return Ok(json!({"schema_version":1,"models":[],"catalog_available":false}));
    }
    let db =
        Connection::open_with_flags(path, OpenFlags::SQLITE_OPEN_READ_ONLY).map_err(storage)?;
    let mut stmt = db
        .prepare("SELECT DISTINCT dataset,year FROM cards ORDER BY dataset,year LIMIT 50001")
        .map_err(storage)?;
    let rows = stmt
        .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, u16>(1)?)))
        .map_err(storage)?;
    let mut models = std::collections::BTreeMap::<String, Vec<u16>>::new();
    for (index, item) in rows.enumerate() {
        if index == 50000 {
            return Err(storage("catalog too large"));
        }
        let (dataset, year) = item.map_err(storage)?;
        if !valid_dataset(&dataset) || !(2000..=2099).contains(&year) {
            return Err(storage("invalid catalog model"));
        }
        models.entry(dataset).or_default().push(year);
    }
    let models: Vec<_> = models
        .into_iter()
        .map(|(dataset, years)| json!({"dataset":dataset,"years":years}))
        .collect();
    let revision = format!(
        "{:x}",
        Sha256::digest(serde_json::to_vec(&models).map_err(storage)?)
    );
    Ok(
        json!({"schema_version":1,"models":models,"revision":revision,"catalog_available":true,"vehicle_fitment_verified":false}),
    )
}

pub(super) async fn models(State(s): State<AppState>) -> Result<Json<Value>, ApiError> {
    let root = s.config.diagnostics_root.clone();
    tokio::task::spawn_blocking(move || model_catalog(root.as_deref()).map(Json))
        .await
        .map_err(storage)?
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn registrations_persist_and_bind_owner_and_car() {
        let temp = tempfile::tempdir().unwrap();
        let path = temp.path().join("bob.db");
        let id = Uuid::new_v4().to_string();
        let payload =
            json!({"id":id,"name":"Customer A","dataset":"NewBrand-NewModel","year":2027});
        let store = store::Store::open(&path, b"token").unwrap();
        for _ in 0..2 {
            register(
                &store,
                "owner-a",
                serde_json::from_value(payload.clone()).unwrap(),
            )
            .unwrap();
        }
        assert!(lookup(&store, "owner-b", &id).unwrap().is_none());
        let reference = format!("vehicle:{id}");
        check_capture(&store, "owner-a", &reference, "NewBrand-NewModel", 2027).unwrap();
        assert!(check_capture(&store, "owner-b", &reference, "NewBrand-NewModel", 2027).is_err());
        assert!(check_capture(&store, "owner-a", &reference, "NewBrand-Other", 2027).is_err());
        let mut changed = payload.clone();
        changed["year"] = json!(2028);
        assert!(register(&store, "owner-a", serde_json::from_value(changed).unwrap()).is_err());
        drop(store);
        let reopened = store::Store::open(&path, b"token").unwrap();
        assert_eq!(
            json!(lookup(&reopened, "owner-a", &id).unwrap().unwrap()),
            payload
        );
    }
    #[test]
    fn catalog_updates_are_visible_without_restarting() {
        let root = tempfile::tempdir().unwrap();
        let db = Connection::open(root.path().join("coverage-cards.sqlite3")).unwrap();
        db.execute_batch("CREATE TABLE cards(dataset TEXT,year INTEGER); INSERT INTO cards VALUES('Brand-First',2026);").unwrap();
        let first = model_catalog(Some(root.path())).unwrap();
        db.execute_batch("INSERT INTO cards VALUES('Brand-New',2027);")
            .unwrap();
        let second = model_catalog(Some(root.path())).unwrap();
        assert_ne!(first["revision"], second["revision"]);
        assert_eq!(
            second["models"][1],
            json!({"dataset":"Brand-New","years":[2027]})
        );
        assert_eq!(second["vehicle_fitment_verified"], false);
    }
}
