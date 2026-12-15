use crate::{
    Shared, auth,
    catalog::{self, Scope, Source},
    storage,
    web::{self, Error, WebResult},
};
use axum::{
    Json,
    body::Bytes,
    extract::{Path, State},
    http::{HeaderMap, StatusCode, header},
};
use reqwest::Url;
use serde::Deserialize;
use serde_json::{Value, json};
use std::{collections::BTreeMap, env, time::Duration};
use tokio_postgres::GenericClient;
use uuid::Uuid;

const RESPONSE_LIMIT: usize = 1024 * 1024;

#[derive(Deserialize)]
pub struct Connector {
    url: String,
    bearer_token: Option<String>,
    #[serde(default)]
    result_pointer: String,
}

pub fn connectors(dev: bool) -> anyhow::Result<BTreeMap<String, Connector>> {
    let connectors: BTreeMap<String, Connector> = serde_json::from_str(
        &env::var("BACKOFFICE_API_CONNECTORS").unwrap_or_else(|_| "{}".into()),
    )
    .map_err(|_| anyhow::anyhow!("BACKOFFICE_API_CONNECTORS must map source IDs to connectors"))?;
    for (id, connector) in &connectors {
        let url = Url::parse(&connector.url)
            .map_err(|_| anyhow::anyhow!("Invalid URL for backoffice API connector {id}"))?;
        anyhow::ensure!(
            (url.scheme() == "https"
                || dev && url.scheme() == "http" && url.host_str() == Some("127.0.0.1"))
                && url.has_host()
                && url.username().is_empty()
                && url.password().is_none()
                && url.fragment().is_none()
                && (connector.result_pointer.is_empty()
                    || connector.result_pointer.starts_with('/'))
                && connector.bearer_token.as_ref().is_none_or(|value| {
                    !value.is_empty() && value.bytes().all(|b| b.is_ascii_graphic())
                }),
            "Invalid settings for backoffice API connector {id}"
        );
    }
    Ok(connectors)
}

fn connector_key(s: &Shared, connector: &Connector, source: &Source) -> String {
    let bucket = (source.cache_hours > 0)
        .then_some(s.settings.cache_bucket.as_deref())
        .flatten();
    auth::hash(
        &serde_json::to_vec(&(
            &connector.url,
            &connector.bearer_token,
            &connector.result_pointer,
            bucket,
        ))
        .expect("connector inputs are serializable"),
    )
}

const REPAIR_VARIANT_PARAMETERS: [&str; 5] =
    ["generation", "transmission", "drivetrain", "body", "ecu"];

fn is_repair_parameter(name: &str) -> bool {
    [
        "make",
        "model",
        "modelYear",
        "market",
        "type",
        "engine",
        "operation",
        "buildDate",
        "production",
    ]
    .into_iter()
    .chain(REPAIR_VARIANT_PARAMETERS)
    .any(|key| key.eq_ignore_ascii_case(name))
}

pub fn repair_connector_key(s: &Shared, source_id: &str, source: &Source) -> Option<String> {
    s.settings
        .api_connectors
        .get(source_id)
        .filter(|connector| {
            connector.result_pointer.is_empty()
                && Url::parse(&connector.url).is_ok_and(|url| {
                    !url.query_pairs().any(|(key, _)| {
                        is_repair_parameter(&key)
                            || source.stage.as_deref() != Some(crate::repair_import::STAGE)
                                && key.eq_ignore_ascii_case("stage")
                    })
                })
        })
        .map(|connector| connector_key(s, connector, source))
}

pub async fn open_repair(
    s: &Shared,
    source_id: &str,
    vehicle: &catalog::RegisteredVehicle,
    stage: &str,
    operation: &str,
) -> WebResult<reqwest::Response> {
    let connector = s.settings.api_connectors.get(source_id).ok_or_else(|| {
        Error::conflict("Install an approved API connector for this repair source.")
    })?;
    let scope = &vehicle.scope;
    let engine = vehicle
        .repair_variant
        .as_ref()
        .and_then(|variant| variant.engine.as_deref())
        .ok_or_else(|| Error::bad("Register the vehicle’s confirmed engine before importing."))?;
    let upstream = connector.request(s).query(&[
        ("make", scope.make.as_str()),
        ("model", scope.model.as_str()),
        ("modelYear", scope.year.as_str()),
        ("market", scope.market.as_str()),
        ("type", scope.kind.as_str()),
        ("engine", engine),
        ("operation", operation),
    ]);
    let upstream = if stage == crate::repair_import::STAGE {
        upstream
    } else {
        upstream.query(&[("stage", stage)])
    };
    let upstream = match &vehicle.build_date {
        Some(date) => upstream.query(&[("buildDate", date)]),
        None => upstream,
    };
    let variant = vehicle.confirmed_variant();
    let mut upstream = upstream;
    for field in REPAIR_VARIANT_PARAMETERS {
        if let Some(value) = variant[field].as_str() {
            upstream = upstream.query(&[(field, value)]);
        }
    }
    if let Some(production) = variant["production"].as_object() {
        upstream = upstream.query(&[("production", json!(production).to_string())]);
    }
    let response = upstream.send().await.map_err(|_| {
        Error::new(
            StatusCode::BAD_GATEWAY,
            "Could not reach the repair API. Retry the import.",
        )
    })?;
    if !response.status().is_success() {
        return Err(Error::new(
            StatusCode::BAD_GATEWAY,
            "The repair API rejected the request. Check its credentials, vehicle and operation.",
        ));
    }
    if response
        .headers()
        .get_all(header::CACHE_CONTROL)
        .iter()
        .any(|header| {
            header.to_str().map_or(true, |value| {
                value.split(',').any(|directive| {
                    let name = directive
                        .split_once('=')
                        .map_or(directive, |pair| pair.0)
                        .trim();
                    ["no-store", "no-cache", "private"]
                        .iter()
                        .any(|directive| name.eq_ignore_ascii_case(directive))
                })
            })
        })
    {
        return Err(Error::forbidden(
            "The API response disallows retention. Use an approved live lookup for this data.",
        ));
    }
    Ok(response)
}

impl Connector {
    fn request(&self, s: &Shared) -> reqwest::RequestBuilder {
        let request = s.http.get(&self.url);
        match &self.bearer_token {
            Some(token) => request.bearer_auth(token),
            None => request,
        }
    }
}

fn applies(source: &Source, id: &str, scope: &Scope) -> bool {
    source
        .vehicle
        .as_ref()
        .is_none_or(|vehicle| vehicle == &scope.id)
        && source.stage.as_ref().is_none_or(|stage| {
            catalog::stage(stage).is_some_and(|stage| catalog::applies(source, id, stage, scope))
        })
}

pub async fn readiness(
    s: &Shared,
    db: &impl GenericClient,
    registry: &[(String, Source, i32)],
) -> WebResult<BTreeMap<String, Value>> {
    let tests = db.query(
        "SELECT source_id, revision, connector_key, test_id, vehicle_id, tested_at::text, error,
                confirmed_at::text FROM source_api_tests",
        &[],
    ).await?;
    let tests: BTreeMap<String, _> = tests.into_iter().map(|row| (row.get(0), row)).collect();
    let mut result = BTreeMap::new();
    for (id, source, revision) in registry
        .iter()
        .filter(|(_, source, _)| source.mode == "API only")
    {
        let connector = s.settings.api_connectors.get(id);
        let blocked = source.cache_hours > 0 && s.settings.cache_bucket.is_none();
        let test = tests.get(id).filter(|test| {
            test.get::<_, i32>(1) == *revision
                && connector.is_some_and(|connector| {
                    test.get::<_, String>(2) == connector_key(s, connector, source)
                })
        });
        let status = match (connector, source.status.as_str(), blocked, test) {
            (None, _, _, _) => "no_connector",
            (_, "inactive", _, _) => "inactive",
            (_, _, true, _) => "no_cache_bucket",
            (_, _, _, None) => "untested",
            (_, _, _, Some(test)) if test.get::<_, Option<String>>(6).is_some() => "failed",
            (_, _, _, Some(test)) if test.get::<_, Option<String>>(7).is_some() => "ready",
            _ => "awaiting_confirmation",
        };
        result.insert(
            id.clone(),
            json!({
                "status": status,
                "test_id": test.map(|test| test.get::<_, String>(3)),
                "vehicle_id": test.map(|test| test.get::<_, String>(4)),
                "tested_at": test.map(|test| test.get::<_, String>(5)),
                "error": test.and_then(|test| test.get::<_, Option<String>>(6)),
                "confirmed_at": test.and_then(|test| test.get::<_, Option<String>>(7)),
            }),
        );
    }
    let collected = db.query(
        "SELECT DISTINCT ON (s.id) s.id, j.status, j.vehicle_id, r.created_at::text FROM sources s
         JOIN stage_jobs j ON j.input->>'source_id'=s.id AND j.input->'source_revision'=to_jsonb(s.revision)
         JOIN runs r ON r.id=j.run_id
         WHERE s.details->>'status'='active' AND s.details->>'mode' IN ('Import','Manual entry')
           AND (j.status='failed' OR (j.status='review' AND j.result->'records'<>'[]'::jsonb)
             OR (j.status='published' AND j.result->'accepted'<>'[]'::jsonb))
         ORDER BY s.id, (j.status='published') DESC, r.created_at DESC, r.id",
        &[],
    ).await?;
    for row in collected {
        let source: String = row.get(0);
        let status: String = row.get(1);
        let status = match status.as_str() {
            "published" => "published",
            "review" => "collected",
            _ => "collection_failed",
        };
        result.insert(
            source,
            json!({
                "status": status,
                "vehicle_id": row.get::<_, String>(2),
                "tested_at": row.get::<_, String>(3),
            }),
        );
    }
    for (id, source, _) in registry {
        if source.status == "active" && matches!(id.as_str(), "vpic" | "recalls") {
            result
                .entry(id.clone())
                .or_insert_with(|| json!({"status":"scheduled"}));
        }
    }
    Ok(result)
}

#[derive(Deserialize)]
pub struct Lookup {
    vehicle: String,
}

#[derive(Deserialize)]
pub struct Confirm {
    test_id: String,
}

pub async fn confirm(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
    Json(input): Json<Confirm>,
) -> WebResult<StatusCode> {
    let actor = web::write_access(&s, &headers, "admin").await?;
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    let (source, revision) = catalog::source(&tx, &id).await?;
    let connector = available(&s, &source, &id)?;
    let key = connector_key(&s, connector, &source);
    let changed = tx
        .execute(
            "UPDATE source_api_tests SET confirmed_at=COALESCE(confirmed_at,now())
         WHERE source_id=$1 AND revision=$2 AND connector_key=$3 AND test_id=$4 AND error IS NULL",
            &[&id, &revision, &key, &input.test_id],
        )
        .await?;
    if changed == 0 {
        return Err(Error::conflict(
            "Run a successful source test before confirming it.",
        ));
    }
    web::audit(&tx, &actor.subject, "confirm_source_test", &id).await?;
    tx.commit().await?;
    Ok(StatusCode::NO_CONTENT)
}

pub async fn test(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
    Json(input): Json<Lookup>,
) -> WebResult<Json<Value>> {
    let actor = web::write_access(&s, &headers, "admin").await?;
    run(&s, &id, &input.vehicle, Some(&actor.subject)).await
}

pub async fn lookup(
    State(s): State<Shared>,
    headers: HeaderMap,
    Path(id): Path<String>,
    Json(input): Json<Lookup>,
) -> WebResult<Json<Value>> {
    web::write_access(&s, &headers, "operator").await?;
    run(&s, &id, &input.vehicle, None).await
}

fn available<'a>(s: &'a Shared, source: &Source, id: &str) -> WebResult<&'a Connector> {
    if source.mode != "API only" || source.status != "active" {
        return Err(Error::forbidden(
            "Activate this API-only source before using it.",
        ));
    }
    if source.cache_hours > 0 && s.settings.cache_bucket.is_none() {
        return Err(Error::conflict(
            "The private API cache bucket is not configured.",
        ));
    }
    s.settings
        .api_connectors
        .get(id)
        .ok_or_else(|| Error::conflict("Install a connector for this API-only source."))
}

struct Request<'a> {
    id: &'a str,
    revision: i32,
    key: String,
    bucket: Option<&'a str>,
    cache_hours: u16,
}

async fn run(s: &Shared, id: &str, vehicle: &str, tester: Option<&str>) -> WebResult<Json<Value>> {
    // Keep tests and cache fills for the same source in order on the backoffice VM.
    let stripe = usize::from(auth::hash(id.as_bytes()).as_bytes()[0]) % s.cache_locks.len();
    let _guard = s.cache_locks[stripe].lock().await;
    let (source, revision, scope, connector, connector_key) = {
        let db = s.db.lock().await;
        let (source, revision) = catalog::source(&*db, id).await?;
        let scope = catalog::scope(&*db, vehicle).await?;
        let connector = available(s, &source, id)?;
        if !applies(&source, id, &scope) {
            return Err(Error::forbidden(
                "This source does not cover the selected vehicle.",
            ));
        }
        let key = connector_key(s, connector, &source);
        if tester.is_none()
            && db
                .query_opt(
                    "SELECT 1 FROM source_api_tests WHERE source_id=$1 AND revision=$2
             AND connector_key=$3 AND confirmed_at IS NOT NULL AND error IS NULL",
                    &[&id, &revision, &key],
                )
                .await?
                .is_none()
        {
            return Err(Error::conflict(
                "Test and confirm this source before serving lookups.",
            ));
        }
        (source, revision, scope, connector, key)
    };
    let request = Request {
        id,
        revision,
        key: auth::hash(&serde_json::to_vec(&(&connector_key, &scope)).map_err(Error::data)?),
        bucket: (source.cache_hours > 0)
            .then_some(s.settings.cache_bucket.as_deref())
            .flatten(),
        cache_hours: source.cache_hours,
    };
    let outcome = fetch(s, connector, &scope, &request, tester.is_some()).await;
    let mut db = s.db.lock().await;
    let tx = db.transaction().await?;
    if catalog::source(&tx, id).await?.1 != revision {
        return Err(Error::conflict(
            "Source permissions changed during the lookup. Try again.",
        ));
    }
    let test_id = if let Some(actor) = tester {
        let test_id = Uuid::new_v4().simple().to_string();
        let error = outcome.as_ref().err().map(|error| error.message);
        tx.execute(
            "INSERT INTO source_api_tests (source_id, revision, connector_key, test_id, vehicle_id, error)
             VALUES ($1,$2,$3,$4,$5,$6) ON CONFLICT (source_id) DO UPDATE SET
             revision=excluded.revision, connector_key=excluded.connector_key,
             test_id=excluded.test_id, vehicle_id=excluded.vehicle_id, error=excluded.error,
             tested_at=now(), confirmed_at=NULL",
            &[&id, &revision, &connector_key, &test_id, &vehicle, &error],
        ).await?;
        web::audit(&tx, actor, "test_source_api", id).await?;
        Some(test_id)
    } else {
        None
    };
    tx.commit().await?;
    let (data, served_from, cache_status) = outcome?;
    Ok(Json(
        json!({"data": data, "served_from": served_from, "cache_status": cache_status, "test_id": test_id}),
    ))
}

async fn fetch(
    s: &Shared,
    connector: &Connector,
    scope: &Scope,
    request: &Request<'_>,
    test: bool,
) -> WebResult<(Value, &'static str, &'static str)> {
    if let Some(bucket) = request.bucket.filter(|_| !test)
        && let Some(data) = read_cache(s, request, bucket).await?
    {
        return Ok((data, "cache", "hit"));
    }
    let upstream = connector.request(s).query(&[
        ("make", scope.make.as_str()),
        ("model", scope.model.as_str()),
        ("modelYear", scope.year.as_str()),
        ("market", scope.market.as_str()),
        ("configuration", &scope.context.join(", ")),
    ]);
    let response = upstream.send().await.map_err(Error::upstream)?;
    if !response.status().is_success() {
        return Err(Error::provider_result());
    }
    let ttl = cache_seconds(response.headers(), request.cache_hours);
    let bytes = bounded(response).await?;
    let payload: Value = serde_json::from_slice(&bytes).map_err(|_| Error::provider_result())?;
    let data = payload
        .pointer(&connector.result_pointer)
        .filter(|value| value.is_array() || value.is_object())
        .ok_or_else(Error::provider_result)?
        .clone();
    let cache_status =
        if let Some(bucket) = request.bucket {
            // A live result replaces previous responses for this request, even if
            // the provider now disallows storage.
            s.db.lock().await.execute(
            "UPDATE source_api_cache SET expires_at=now() WHERE source_id=$1 AND revision=$2
             AND request_key=$3 AND bucket=$4 AND expires_at>now()",
            &[&request.id, &request.revision, &request.key, &bucket],
        ).await?;
            if let Some(ttl) = ttl {
                match write_cache(s, request, bucket, ttl, &data, test).await {
                    Ok(()) => "stored",
                    Err(_) if test => {
                        return Err(Error::new(
                            StatusCode::BAD_GATEWAY,
                            "The private API cache could not be verified.",
                        ));
                    }
                    Err(_) => {
                        eprintln!("Could not store an API source response in the cache");
                        "unavailable"
                    }
                }
            } else {
                "provider_policy"
            }
        } else {
            "off"
        };
    Ok((data, "provider", cache_status))
}

fn cache_seconds(headers: &HeaderMap, hours: u16) -> Option<i32> {
    let mut ttl = i32::from(hours) * 3600;
    for header in headers.get_all(header::CACHE_CONTROL) {
        for directive in header.to_str().ok()?.split(',').map(str::trim) {
            let (name, value) = directive.split_once('=').unwrap_or((directive, ""));
            match name.to_ascii_lowercase().as_str() {
                "no-store" | "no-cache" | "private" => return None,
                "s-maxage" | "max-age" => ttl = ttl.min(value.trim_matches('"').parse().ok()?),
                _ => (),
            }
        }
    }
    let age = headers
        .get(header::AGE)
        .and_then(|value| value.to_str().ok()?.parse::<i32>().ok())
        .unwrap_or(0)
        .max(0);
    (ttl > age).then(|| ttl - age)
}

async fn bounded(response: reqwest::Response) -> WebResult<Bytes> {
    storage::read_bounded(response, RESPONSE_LIMIT).await
}

fn object_name(id: &str) -> String {
    format!("api-cache/{id}")
}

async fn read_cache(s: &Shared, request: &Request<'_>, bucket: &str) -> WebResult<Option<Value>> {
    let row =
        s.db.lock()
            .await
            .query_opt(
                "SELECT object_id, generation, sha256 FROM source_api_cache WHERE source_id=$1
         AND revision=$2 AND request_key=$3 AND bucket=$4 AND expires_at>now()
         AND generation IS NOT NULL ORDER BY expires_at DESC, object_id LIMIT 1",
                &[&request.id, &request.revision, &request.key, &bucket],
            )
            .await?;
    let Some(row) = row else { return Ok(None) };
    let id: String = row.get(0);
    let generation: String = row.get(1);
    let hash: String = row.get(2);
    let data = match storage::get(s, bucket, &object_name(&id), &generation).await {
        Ok(response) => bounded(response)
            .await
            .ok()
            .filter(|bytes| auth::hash(bytes) == hash)
            .and_then(|bytes| serde_json::from_slice(&bytes).ok()),
        Err(_) => None,
    };
    if data.is_none() {
        s.db.lock()
            .await
            .execute(
                "UPDATE source_api_cache SET expires_at=now() WHERE object_id=$1",
                &[&id],
            )
            .await?;
    }
    Ok(data)
}

async fn write_cache(
    s: &Shared,
    request: &Request<'_>,
    bucket: &str,
    ttl: i32,
    data: &Value,
    verify: bool,
) -> WebResult<()> {
    let id = Uuid::new_v4().simple().to_string();
    let bytes: Bytes = serde_json::to_vec(data).map_err(Error::data)?.into();
    let hash = auth::hash(&bytes);
    s.db.lock().await.execute(
        "INSERT INTO source_api_cache (object_id, source_id, revision, request_key, bucket, expires_at)
         VALUES ($1,$2,$3,$4,$5,now()+make_interval(secs => $6::integer))",
        &[&id, &request.id, &request.revision, &request.key, &bucket, &ttl],
    ).await?;
    let name = object_name(&id);
    let generation = storage::put(s, bucket, &name, bytes).await?;
    if verify {
        let downloaded = bounded(storage::get(s, bucket, &name, &generation).await?).await?;
        if auth::hash(&downloaded) != hash {
            return Err(Error::provider_result());
        }
    }
    // Preserve the new generation for cleanup even if another request revoked the source.
    s.db.lock()
        .await
        .execute(
            "UPDATE source_api_cache SET generation=$2, sha256=$3 WHERE object_id=$1",
            &[&id, &generation, &hash],
        )
        .await?;
    Ok(())
}

pub async fn cleanup_worker(s: Shared) {
    let mut interval = tokio::time::interval(Duration::from_secs(60));
    interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);
    loop {
        interval.tick().await;
        if cleanup(&s).await.is_err() {
            eprintln!("Could not finish cleaning expired API cache objects");
        }
    }
}

async fn cleanup(s: &Shared) -> WebResult<()> {
    let rows = s.db.lock().await.query(
        "SELECT c.object_id,c.bucket,c.generation FROM source_api_cache c JOIN sources s ON s.id=c.source_id
         WHERE (c.generation IS NULL AND c.created_at<now()-interval '5 minutes')
            OR (c.generation IS NOT NULL AND (c.expires_at<=now() OR c.revision<>s.revision))
         ORDER BY c.expires_at LIMIT 50",
        &[],
    ).await?;
    for row in rows {
        let id: String = row.get(0);
        let bucket: String = row.get(1);
        let generation: Option<String> = row.get(2);
        if storage::delete(s, &bucket, &object_name(&id), generation.as_deref())
            .await
            .is_ok()
        {
            s.db.lock()
                .await
                .execute("DELETE FROM source_api_cache WHERE object_id=$1", &[&id])
                .await?;
        } else {
            eprintln!("Could not remove an expired API cache object");
        }
    }
    Ok(())
}
