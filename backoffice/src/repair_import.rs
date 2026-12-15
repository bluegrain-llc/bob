use crate::{
    Shared, auth,
    catalog::{self, RegisteredVehicle, Source},
    source_api, storage,
    web::{self, Error, WebResult},
};
use axum::{
    Json,
    body::Bytes,
    extract::{Query, State},
    http::HeaderMap,
};
use garageaid_backoffice::procedure::{
    self, ApplicabilityMatch, Delivery, MAX_PROCEDURE_JSON_BYTES, ProviderProcedure,
    RegisteredSource, VehicleVariant,
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::time::Duration;
use tokio_postgres::{GenericClient, Transaction};
use uuid::Uuid;

pub const STAGE: &str = "procedures";

#[derive(Deserialize)]
pub struct Start {
    id: String,
    vehicle: String,
    source_id: String,
    operation: String,
    delivery: Delivery,
}

#[derive(Deserialize, Serialize)]
struct Import {
    operation: String,
    delivery: Delivery,
    file_sha256: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    normalized: Option<ProviderProcedure>,
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    raw_file: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    projected: Option<Value>,
}

pub fn routes(s: &Shared, source_id: &str, source: &Source) -> [bool; 2] {
    if source.mode != "Import" || !source.permits_record() {
        return [false, false];
    }
    [
        source.procedure_file,
        source.procedure_api
            && source.procedure_connector.as_ref().is_some_and(|approved| {
                source_api::repair_connector_key(s, source_id, source).as_ref() == Some(approved)
            }),
    ]
}

fn route_granted(s: &Shared, source_id: &str, source: &Source, delivery: Delivery) -> bool {
    let [file, api] = routes(s, source_id, source);
    match delivery {
        Delivery::ApprovedImportFile => file,
        Delivery::AuthorizedApiResponse => api,
    }
}

pub fn raw_ready(s: &Shared, source: &Source) -> bool {
    !source.retain_raw || storage::raw_bucket(s).is_ok()
}

pub fn route_open(s: &Shared, source_id: &str, source: &Source, delivery: Delivery) -> bool {
    route_granted(s, source_id, source, delivery) && raw_ready(s, source)
}

fn policy(
    s: &Shared,
    selected: &RegisteredVehicle,
    source_id: &str,
    source: &Source,
    delivery: Delivery,
) -> WebResult<()> {
    if !route_granted(s, source_id, source, delivery)
        || !catalog::applies(
            source,
            source_id,
            catalog::stage(STAGE).expect("repair procedures stage"),
            &selected.scope,
        )
    {
        return Err(Error::forbidden(
            "Choose a source with current import permission for this vehicle and delivery method.",
        ));
    }
    if source.retain_raw {
        storage::raw_bucket(s)?;
    }
    Ok(())
}

pub async fn start(
    State(s): State<Shared>,
    headers: HeaderMap,
    Query(mut request): Query<Start>,
    bytes: Bytes,
) -> WebResult<Json<Value>> {
    let actor = web::write_access(&s, &headers, "operator").await?;
    request.operation = operation_code(&request.operation).ok_or_else(|| {
        Error::bad("Enter an operation code using letters, numbers, spaces or hyphens.")
    })?;
    let file = request.delivery == Delivery::ApprovedImportFile;
    if file == bytes.is_empty() {
        return Err(Error::bad(if file {
            "Select the approved procedure JSON file."
        } else {
            "Use the approved file method to upload a file."
        }));
    }
    let hash = file.then(|| auth::hash(&bytes));
    let id = Uuid::parse_str(&request.id)
        .map_err(|_| Error::bad("Use a valid repair import run identifier."))?
        .to_string();
    let mut db = s.repair_write_db.lock().await;
    let tx = db.transaction().await?;
    let selected = catalog::registered_vehicle(&tx, &request.vehicle).await?;
    if selected
        .repair_variant
        .as_ref()
        .and_then(|variant| variant.engine.as_deref())
        .is_none()
    {
        return Err(Error::bad(
            "Register an exact vehicle with its confirmed engine before importing.",
        ));
    }
    let (source, revision) = catalog::lock_source(&tx, &request.source_id).await?;
    policy(&s, &selected, &request.source_id, &source, request.delivery)?;
    if tx.execute(
        "INSERT INTO runs (id,vehicle_id,actor,method) VALUES ($1,$2,$3,'Manual') ON CONFLICT DO NOTHING",
        &[&id, &request.vehicle, &actor.subject],
    ).await? == 0 {
        let prior = tx.query_opt(
            "SELECT j.input,j.status,j.result FROM runs r JOIN stage_jobs j ON j.run_id=r.id
             WHERE r.id=$1 AND r.vehicle_id=$2 AND r.actor=$3 AND j.stage=$4",
            &[&id, &request.vehicle, &actor.subject, &STAGE],
        ).await?.ok_or_else(|| Error::conflict("That run identifier is already in use."))?;
        let input: Value = prior.get(0);
        if input["source_id"] != request.source_id || input["source_revision"] != revision
            || input["repair_import"]["operation"] != request.operation
            || input["repair_import"]["delivery"] != json!(request.delivery)
        {
            return Err(Error::conflict("That run identifier is already in use."));
        }
        if input["repair_import"]["file_sha256"] != json!(hash) {
            return Err(Error::conflict(if input["repair_import"]["raw_file"] == true {
                "Select the same original file used for this import."
            } else {
                "That run identifier is already in use."
            }));
        }
        let status: String = prior.get(1);
        let result: Option<Value> = prior.get(2);
        let restore = input["repair_import"]["raw_file"] == true
            && file_upload(&status, result.as_ref()).is_some();
        tx.commit().await?;
        drop(db);
        if restore {
            let context = Context::read(&request.vehicle, &input)?;
            return upload_file(&s, &context, &id, &actor.subject, bytes).await;
        }
        return Ok(Json(json!({"id": id, "status": status})));
    }
    let mut context = Context {
        vehicle: &request.vehicle,
        source: &request.source_id,
        revision,
        import: Import {
            operation: request.operation,
            delivery: request.delivery,
            file_sha256: hash,
            raw_file: false,
            normalized: None,
            projected: None,
        },
    };
    let prepared = if file {
        let (review, archive) = project(&context, &selected, &source, decode(&bytes)?)?;
        if archive {
            context.import.raw_file = true;
            Some(review)
        } else {
            context.import.projected = Some(review);
            None
        }
    } else {
        None
    };
    let payload = json!({"source_id":context.source,"source_revision":revision,"repair_import":context.import});
    if tx.execute(
        "INSERT INTO stage_jobs (run_id,vehicle_id,stage,status,input,lease,leased_at)
         VALUES ($1,$2,$3,'queued',$4,CASE WHEN $5 THEN 'file-upload' END,CASE WHEN $5 THEN now() END)
         ON CONFLICT DO NOTHING",
        &[&id, &selected.scope.id, &STAGE, &payload, &context.import.raw_file],
    ).await? != 1 {
        return Err(Error::conflict("This vehicle already has an open repair procedure run."));
    }
    let mut upload = false;
    let mut status = "queued";
    if let Some(review) = prepared {
        if let Some(duplicate) = reserve_candidate(&tx, &context, &id, &review).await? {
            upload = duplicate["restore_archive"] == true;
            tx.execute(
                "UPDATE stage_jobs SET status='failed',result=$3,lease=NULL,leased_at=NULL WHERE run_id=$1 AND stage=$2",
                &[&id, &STAGE, &duplicate],
            ).await?;
            status = "failed";
        } else {
            upload = true;
        }
        if upload {
            let checksum = context
                .import
                .file_sha256
                .as_deref()
                .expect("file checksum");
            let bucket = storage::raw_bucket(&s)?;
            storage::record_repair_raw(
                &tx,
                &id,
                context.source,
                bucket,
                &context.archive_key(),
                checksum,
            )
            .await?;
        }
    }
    web::audit(&tx, &actor.subject, "start_repair_import", &id).await?;
    tx.commit().await?;
    drop(db);
    if upload {
        return upload_file(&s, &context, &id, &actor.subject, bytes).await;
    }
    Ok(Json(json!({"id": id, "status": status})))
}

fn file_upload<'a>(status: &'a str, result: Option<&Value>) -> Option<(&'a str, bool)> {
    let needs_original = result.is_some_and(|value| value["original_required"] == true);
    let restore = result.is_some_and(|value| value["restore_archive"] == true);
    if matches!(status, "queued" | "review" | "published") || needs_original || restore {
        let next = if status == "queued" || needs_original {
            "queued"
        } else {
            status
        };
        Some((next, restore || status == "published"))
    } else {
        None
    }
}

async fn upload_file(
    s: &Shared,
    context: &Context<'_>,
    run: &str,
    actor: &str,
    bytes: Bytes,
) -> WebResult<Json<Value>> {
    let mut db = s.repair_write_db.lock().await;
    let bucket = storage::raw_bucket(s)?;
    let hash = context
        .import
        .file_sha256
        .as_deref()
        .ok_or_else(Error::provider_result)?;
    let archive = context.archive_key();

    // Commit the upload target before sending bytes. Do not hold the stage lock
    // while waiting on the connection that the worker uses for dispatch.
    let checkpoint = db.transaction().await?;
    let selected = catalog::registered_vehicle(&checkpoint, context.vehicle).await?;
    let (source, revision) = catalog::lock_source(&checkpoint, context.source).await?;
    context.check(s, &selected, &source, revision)?;
    storage::record_repair_raw(&checkpoint, run, context.source, bucket, &archive, hash).await?;
    checkpoint.commit().await?;

    let tx = db.transaction().await?;
    tx.query_one("SELECT id FROM runs WHERE id=$1 FOR KEY SHARE", &[&run])
        .await?;
    let row = tx
        .query_one(
            "SELECT status,result FROM stage_jobs WHERE run_id=$1 AND stage=$2 FOR UPDATE",
            &[&run, &STAGE],
        )
        .await?;
    let status: String = row.get(0);
    let result: Option<Value> = row.get(1);
    let Some((next, restored)) = file_upload(&status, result.as_ref()) else {
        return Ok(Json(json!({"id":run,"status":status})));
    };
    let (source, revision) = catalog::lock_source(&tx, context.source).await?;
    let selected = catalog::registered_vehicle(&tx, context.vehicle).await?;
    context.check(s, &selected, &source, revision)?;
    if next == "queued" {
        tx.execute(
            "UPDATE stage_jobs SET status='queued',result=NULL,lease=NULL,leased_at=NULL WHERE run_id=$1 AND stage=$2",
            &[&run,&STAGE],
        ).await?;
    }
    if storage::archive_original(s, &tx, actor, context.source, bucket, hash, bytes)
        .await
        .is_err()
    {
        // A lost reply can leave the object in storage. Preserve the leased job and intent for recovery.
        return Err(Error::conflict(
            "Could not confirm the approved file was archived. Check the private bucket and resubmit this original file.",
        ));
    }
    storage::finish_repair_raw(&tx, run, bucket, &archive, hash).await?;
    tx.commit().await?;
    Ok(Json(
        json!({"id":run,"status":next,"archive_restored":restored}),
    ))
}

fn document_identity(document: &ProviderProcedure) -> (Option<&str>, Option<&str>) {
    fn valid(value: &Option<String>) -> Option<&str> {
        value.as_deref().filter(|text| {
            !text.trim().is_empty() && text.len() <= 200 && !text.chars().any(char::is_control)
        })
    }
    (
        valid(&document.provenance.document_id),
        valid(&document.provenance.revision),
    )
}

fn duplicate_result(document_id: &str, revision: &str) -> Value {
    json!({
        "error":"This document revision already has an import for this vehicle and operation. Use the original run.",
        "duplicate":true,
        "repair":{"document_id":document_id,"revision":revision}
    })
}

fn operation_code(operation: &str) -> Option<String> {
    let separator = |c: char| c.is_ascii_whitespace() || matches!(c, '-' | '_');
    if operation.len() > 100
        || !operation
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || separator(c))
    {
        return None;
    }
    let code = operation
        .split(separator)
        .filter(|part| !part.is_empty())
        .collect::<Vec<_>>()
        .join("-")
        .to_ascii_lowercase();
    (!code.is_empty()).then_some(code)
}

fn decode(bytes: &[u8]) -> WebResult<ProviderProcedure> {
    let document = procedure::decode_json(bytes).map_err(|_| {
        Error::bad(
            "Use a valid repair procedure JSON file or API response within the allowed size.",
        )
    })?;
    // PostgreSQL JSONB cannot represent NUL in strings or field names.
    if bytes.windows(6).any(|window| window == br"\u0000")
        && has_nul(&serde_json::to_value(&document).map_err(Error::data)?)
    {
        return Err(Error::bad(
            "The repair document contains a null character. Request a corrected file or response.",
        ));
    }
    Ok(document)
}

fn has_nul(value: &Value) -> bool {
    match value {
        Value::String(text) => text.contains('\0'),
        Value::Array(list) => list.iter().any(has_nul),
        Value::Object(map) => map
            .iter()
            .any(|(key, value)| key.contains('\0') || has_nul(value)),
        _ => false,
    }
}

struct Context<'a> {
    vehicle: &'a str,
    source: &'a str,
    revision: i32,
    import: Import,
}

impl<'a> Context<'a> {
    fn read(vehicle: &'a str, input: &'a Value) -> WebResult<Self> {
        Ok(Self {
            vehicle,
            source: input["source_id"]
                .as_str()
                .ok_or_else(Error::provider_result)?,
            revision: input["source_revision"]
                .as_i64()
                .and_then(|revision| i32::try_from(revision).ok())
                .ok_or_else(Error::provider_result)?,
            import: Import::deserialize(&input["repair_import"]).map_err(Error::data)?,
        })
    }

    fn archive_key(&self) -> String {
        let scope = (
            self.source,
            self.revision,
            self.import.delivery,
            &self.import.operation,
            self.vehicle,
            &self.import.file_sha256,
        );
        auth::hash(&serde_json::to_vec(&scope).expect("archive request is serializable"))
    }

    fn check(
        &self,
        s: &Shared,
        selected: &RegisteredVehicle,
        source: &Source,
        revision: i32,
    ) -> WebResult<()> {
        if revision != self.revision {
            return Err(Error::forbidden(
                "Source permissions changed. Start a new import with the current approval.",
            ));
        }
        policy(s, selected, self.source, source, self.import.delivery)
    }
}

async fn open_file(
    s: &Shared,
    db: &impl GenericClient,
    source_id: &str,
    hash: &str,
) -> WebResult<reqwest::Response> {
    let row = db
        .query_opt(
            "SELECT generation,object_name,bucket FROM raw_artifacts
         WHERE source_id=$1 AND sha256=$2 AND bucket<>''
         ORDER BY (bucket=$3) DESC,bucket LIMIT 1",
            &[&source_id, &hash, &storage::raw_bucket(s)?],
        )
        .await?
        .ok_or_else(original_required)?;
    let generation: String = row.get(0);
    let object: String = row.get(1);
    let bucket: String = row.get(2);
    storage::get(s, &bucket, &object, &generation)
        .await
        .map_err(|_| original_required())
}

fn original_required() -> Error {
    Error::conflict(
        "The approved original is unavailable. Re-upload the original file to continue.",
    )
}

struct Acquisition {
    response: reqwest::Response,
    checksum: Option<String>,
    // A pending object still needs its database archive entry committed.
    pending_location: Option<storage::ArchiveLocation>,
}

struct RawEvidence {
    bytes: Bytes,
    pending_location: Option<storage::ArchiveLocation>,
}
struct Outcome {
    review: Value,
    raw: Option<RawEvidence>,
}

async fn collect(
    s: &Shared,
    run: &str,
    lease: &str,
    context: &mut Context<'_>,
) -> WebResult<Outcome> {
    let (selected, source, acquisition) = {
        let mut db = s.repair_dispatch_db.lock().await;
        let tx = db.transaction().await?;
        if tx.query_opt(
            "SELECT 1 FROM stage_jobs WHERE run_id=$1 AND stage=$2 AND lease=$3 AND status='running' FOR SHARE",
            &[&run, &STAGE, &lease],
        ).await?.is_none() {
            return Err(Error::conflict("This import attempt is no longer running."));
        }
        let selected = catalog::registered_vehicle(&tx, context.vehicle).await?;
        let (source, revision) = catalog::lock_source(&tx, context.source).await?;
        context.check(s, &selected, &source, revision)?;
        let acquisition = tokio::time::timeout(Duration::from_secs(8), async {
            open_evidence(s, &tx, run, context, &selected, &source).await
        })
        .await
        .map_err(|_| {
            Error::conflict("The repair source took too long to respond. Retry the import.")
        })??;
        tx.commit().await?;
        (selected, source, acquisition)
    };
    if let Some(review) = context.import.projected.take() {
        return Ok(Outcome { review, raw: None });
    }
    let (procedure, raw) = if let Some(acquisition) = acquisition {
        let bytes = storage::read_bounded(acquisition.response, MAX_PROCEDURE_JSON_BYTES).await
            .map_err(|_| Error::conflict("Could not read the repair response within the allowed size. Verify the source and retry."))?;
        if acquisition
            .checksum
            .as_ref()
            .is_some_and(|hash| auth::hash(&bytes) != *hash)
        {
            return Err(match context.import.delivery {
                Delivery::ApprovedImportFile => original_required(),
                Delivery::AuthorizedApiResponse => Error::conflict(
                    "The response differs from the pending archive. Verify the private bucket and retry for the original, or start a new import to review the changed response.",
                ),
            });
        }
        let archive = context.import.delivery == Delivery::AuthorizedApiResponse
            || acquisition.pending_location.is_some();
        (
            decode(&bytes)?,
            archive.then_some(RawEvidence {
                bytes,
                pending_location: acquisition.pending_location,
            }),
        )
    } else {
        (
            context
                .import
                .normalized
                .take()
                .ok_or_else(Error::provider_result)?,
            None,
        )
    };
    let (review, archive) = project(context, &selected, &source, procedure)?;
    Ok(Outcome {
        review,
        raw: raw.filter(|_| archive),
    })
}

async fn open_evidence(
    s: &Shared,
    db: &impl GenericClient,
    run: &str,
    context: &Context<'_>,
    selected: &RegisteredVehicle,
    source: &Source,
) -> WebResult<Option<Acquisition>> {
    if context.import.projected.is_some() || context.import.normalized.is_some() {
        return Ok(None);
    }
    let pending = if source.retain_raw {
        storage::open_pending_repair(s, db, run, context.source, &context.archive_key()).await?
    } else {
        None
    };
    let expected = match pending {
        Some(storage::PendingRepair {
            object: Some((response, location)),
            hash,
        }) => {
            return Ok(Some(Acquisition {
                response,
                checksum: Some(hash),
                pending_location: Some(location),
            }));
        }
        Some(storage::PendingRepair { object: None, hash }) => Some(hash),
        None => None,
    };
    let (response, checksum) = match context.import.delivery {
        Delivery::AuthorizedApiResponse => {
            let response =
                source_api::open_repair(s, context.source, selected, &context.import.operation)
                    .await?;
            (response, expected)
        }
        Delivery::ApprovedImportFile => {
            let hash = context
                .import
                .file_sha256
                .as_deref()
                .ok_or_else(Error::provider_result)?;
            let response = open_file(s, db, context.source, hash).await?;
            (response, Some(hash.to_owned()))
        }
    };
    Ok(Some(Acquisition {
        response,
        checksum,
        pending_location: None,
    }))
}

fn project(
    context: &Context<'_>,
    selected: &RegisteredVehicle,
    source: &Source,
    procedure: ProviderProcedure,
) -> WebResult<(Value, bool)> {
    let unknown = VehicleVariant::default();
    let candidate = procedure::intake(
        context.import.delivery,
        RegisteredSource {
            source_id: context.source.into(),
            source_revision: context.revision,
        },
        procedure,
        &selected.scope,
        selected.repair_variant.as_ref().unwrap_or(&unknown),
        selected.build_date.as_deref(),
    )
    .map_err(|_| Error::bad("Use a supported repair procedure schema version."))?;
    let scope_limited = source.vehicle.is_some();
    let matched = match candidate.applicability() {
        ApplicabilityMatch::Matched { index } => Some(index),
        _ => None,
    };
    let (document_id, revision) = document_identity(candidate.procedure());
    let operation = candidate
        .procedure()
        .operation
        .as_deref()
        .and_then(operation_code);
    let operation_matches = operation.as_deref() == Some(context.import.operation.as_str());
    let records = match (
        candidate.complete_record(),
        document_id,
        revision,
        operation_matches,
    ) {
        (Some(complete), Some(_), Some(_), true) => {
            let mut record = serde_json::to_value(complete).map_err(Error::data)?;
            record["stage"] = json!(STAGE);
            record["attribution"] = json!(source.name);
            record["operation"] = json!(context.import.operation);
            if scope_limited {
                let index = matched.expect("complete evidence has matched applicability");
                let applicability = record["procedure"]["applicability"][index].take();
                record["procedure"]["applicability"] = json!([applicability]);
                record["applicability_index"] = json!(0);
            }
            vec![record]
        }
        _ => Vec::new(),
    };
    let mut gaps = candidate
        .gaps()
        .iter()
        .map(serde_json::to_value)
        .collect::<Result<Vec<_>, _>>()
        .map_err(Error::data)?;
    if gaps.is_empty() && (document_id.is_none() || revision.is_none()) {
        gaps.push(json!({
            "reason":"The document identifier or revision contains invalid characters.",
            "next_action":"Ask the provider for a valid document identifier and revision."
        }));
    }
    if !operation_matches {
        gaps.insert(0, json!({
            "field":"operation",
            "kind":if operation.is_some() { "mismatch" } else { "unresolved" },
            "reason":if operation.is_some() {
                "The document operation differs from the selected operation."
            } else {
                "The document has no usable operation code."
            },
            "next_action":"Confirm the operation with the source and import the matching document.",
            "citation":candidate.procedure().provenance.citation.as_deref().filter(|url| catalog::http_url(url))
        }));
    }
    let in_scope = !scope_limited || matched.is_some() && operation_matches;
    if !in_scope {
        gaps.retain(|gap| gap["field"] == "operation");
        for gap in &mut gaps {
            gap.as_object_mut().expect("gap object").remove("citation");
        }
        if matched.is_none() {
            gaps.push(json!({
                "field":"applicability",
                "kind":if candidate.applicability() == ApplicabilityMatch::Mismatch { "mismatch" } else { "unresolved" },
                "reason":"The document does not confirm applicability to the vehicle registered for this source.",
                "next_action":"Ask the source for a document covering the confirmed vehicle conditions.",
            }));
        }
    } else if scope_limited && let Some(index) = matched {
        let prefix = format!("applicability[{index}]");
        let previous = gaps.len();
        gaps.retain(|gap| {
            !gap["field"].as_str().is_some_and(|field| {
                field.starts_with("applicability[") && !field.starts_with(&prefix)
            })
        });
        if gaps.is_empty() && previous > 0 {
            gaps.push(json!({
                "field":"applicability",
                "kind":"unresolved",
                "reason":"The document contains additional applicability entries that require correction.",
                "next_action":"Ask the source for a document covering only the approved vehicle.",
            }));
        }
    }
    let archive = source.retain_raw
        && !records.is_empty()
        && (!scope_limited
            || candidate
                .procedure()
                .applicability
                .as_ref()
                .is_some_and(|list| list.len() == 1));
    let applicability = if scope_limited && matched.is_some() {
        ApplicabilityMatch::Matched { index: 0 }
    } else {
        candidate.applicability()
    };
    Ok((
        json!({
            "records": records, "gaps": [],
            "repair": {
                "document_id": document_id.filter(|_| in_scope), "revision": revision.filter(|_| in_scope),
                "applicability": applicability, "gaps": gaps
            }
        }),
        archive,
    ))
}

async fn reserve_candidate(
    db: &impl GenericClient,
    context: &Context<'_>,
    run: &str,
    review: &Value,
) -> WebResult<Option<Value>> {
    if review["records"] == json!([]) {
        // A coverage-only run has no candidate to reserve.
        return Ok(None);
    }
    let (Some(document), Some(revision)) = (
        review["repair"]["document_id"].as_str(),
        review["repair"]["revision"].as_str(),
    ) else {
        return Err(Error::provider_result());
    };
    let own = db
        .execute(
            "INSERT INTO repair_import_candidates
          (source_id,source_revision,vehicle_id,operation,document_id,document_revision,run_id)
         VALUES ($1,$2,$3,$4,$5,$6,$7)
         ON CONFLICT (source_id,vehicle_id,operation,document_id,document_revision)
         DO UPDATE SET run_id=excluded.run_id,source_revision=excluded.source_revision
         WHERE repair_import_candidates.run_id=excluded.run_id
            OR repair_import_candidates.source_revision<>excluded.source_revision",
            &[
                &context.source,
                &context.revision,
                &context.vehicle,
                &context.import.operation,
                &document,
                &revision,
                &run,
            ],
        )
        .await?
        == 1;
    if own {
        return Ok(None);
    }
    let mut duplicate = duplicate_result(document, revision);
    if context.import.raw_file {
        duplicate["restore_archive"] = json!(db.query_opt(
            "SELECT 1 FROM repair_import_candidates c JOIN stage_jobs j ON j.run_id=c.run_id AND j.stage=$7
             WHERE c.source_id=$1 AND c.source_revision=$2 AND c.vehicle_id=$3 AND c.operation=$4
             AND c.document_id=$5 AND c.document_revision=$6 AND j.status='published'
             AND j.input#>'{repair_import,raw_file}'='true'::jsonb AND j.input#>>'{repair_import,file_sha256}'=$8",
            &[&context.source,&context.revision,&context.vehicle,&context.import.operation,&document,&revision,&STAGE,&context.import.file_sha256],
        ).await?.is_some());
    }
    Ok(Some(duplicate))
}

async fn save_candidate(
    s: &Shared,
    tx: &mut Transaction<'_>,
    context: &Context<'_>,
    run: &str,
    actor: &str,
    outcome: Outcome,
) -> WebResult<(&'static str, Value)> {
    let reserve = tx.transaction().await?;
    if let Some(duplicate) = reserve_candidate(&reserve, context, run, &outcome.review).await? {
        reserve.rollback().await?;
        return Ok(("failed", duplicate));
    }
    if let Some(raw) = outcome.raw {
        let archive = context.archive_key();
        let hash = auth::hash(&raw.bytes);
        let bucket;
        let archived = if let Some(location) = raw.pending_location {
            bucket = location.bucket.clone();
            storage::index_original(&reserve, actor, context.source, &hash, &location).await
        } else {
            bucket = storage::raw_bucket(s)?.to_owned();
            storage::record_repair_raw(
                &*s.repair_dispatch_db.lock().await,
                run,
                context.source,
                &bucket,
                &archive,
                &hash,
            )
            .await?;
            storage::archive_original(
                s,
                &reserve,
                actor,
                context.source,
                &bucket,
                &hash,
                raw.bytes,
            )
            .await
        };
        if archived.is_err() {
            reserve.rollback().await?;
            return Ok((
                "failed",
                json!({
                    "error":"Could not archive the approved original. Verify the private bucket, then retry.",
                    "repair":{"document_id":outcome.review["repair"]["document_id"],"revision":outcome.review["repair"]["revision"]},
                }),
            ));
        }
        storage::finish_repair_raw(&reserve, run, &bucket, &archive, &hash).await?;
    }
    reserve.commit().await?;
    Ok(("review", outcome.review))
}

pub async fn run_job(
    s: &Shared,
    run: &str,
    lease: &str,
    vehicle: &str,
    input: &Value,
) -> WebResult<()> {
    let mut context = Context::read(vehicle, input)?;
    let outcome = collect(s, run, lease, &mut context).await;
    let mut db = s.repair_write_db.lock().await;
    let mut tx = db.transaction().await?;
    // Publication locks the run before its stage jobs.
    let row = tx
        .query_one("SELECT actor FROM runs WHERE id=$1 FOR KEY SHARE", &[&run])
        .await?;
    let actor: String = row.get(0);
    if tx.query_opt(
        "SELECT 1 FROM stage_jobs WHERE run_id=$1 AND stage=$2 AND lease=$3 AND status='running' FOR UPDATE",
        &[&run,&STAGE,&lease],
    ).await?.is_none() {
        return Ok(());
    }
    let (source, revision) = catalog::lock_source(&tx, context.source).await?;
    let selected = catalog::registered_vehicle(&tx, vehicle).await?;
    // Recheck immediately before durable writes. The lock orders them with revocation.
    let current = context.check(s, &selected, &source, revision);
    let permitted = current.is_ok();
    let (status, result) = match current.and(outcome) {
        Err(error)
            if permitted
                && context.import.raw_file
                && error.message == original_required().message =>
        {
            (
                "failed",
                json!({"error":error.message,"original_required":true}),
            )
        }
        Err(error) => ("failed", json!({"error":error.message})),
        Ok(outcome) => save_candidate(s, &mut tx, &context, run, &actor, outcome).await?,
    };
    if status == "failed" {
        tx.execute(
            "DELETE FROM repair_import_candidates WHERE run_id=$1",
            &[&run],
        )
        .await?;
    }
    let keep_input = permitted && result["duplicate"] != true;
    tx.execute(
        "UPDATE stage_jobs SET status=$3,result=$4,lease=NULL,
         input=CASE WHEN $5 THEN input ELSE input #- '{repair_import,normalized}' #- '{repair_import,projected}' END
         WHERE run_id=$1 AND stage=$2",
        &[&run, &STAGE, &status, &result, &keep_input],
    )
    .await?;
    tx.commit().await?;
    Ok(())
}

pub fn same_record(previous: &Value, accepted: &Value) -> bool {
    if previous["stage"] != accepted["stage"] || previous["source_id"] != accepted["source_id"] {
        return false;
    }
    match (
        previous["operation"].as_str(),
        accepted["operation"].as_str(),
    ) {
        (None, None) => previous["title"] == accepted["title"],
        (Some(previous_operation), Some(operation)) => {
            previous_operation == operation
                && previous.pointer("/procedure/provenance/document_id")
                    == accepted.pointer("/procedure/provenance/document_id")
        }
        _ => false,
    }
}
