use crate::web::{Error, WebResult};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::{collections::BTreeMap, sync::LazyLock};
use tokio_postgres::{Client, GenericClient};

use garageaid_backoffice::procedure::{ProductionValue, Restriction, VehicleVariant};
pub use garageaid_backoffice::{Scope, http_url};

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Stage {
    pub id: String,
    pub name: String,
    pub icon: String,
    pub detail: String,
    pub access: String,
    pub priority: String,
    pub sources: Vec<String>,
    #[serde(default)]
    pub gaps: Vec<String>,
    #[serde(default)]
    pub operation_gaps: Vec<OperationGap>,
}
#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct OperationGap {
    pub operation: String,
    pub label: String,
}
#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Source {
    pub name: String,
    pub status: String,
    pub mode: String,
    pub reason: String,
    pub url: Option<String>,
    pub stage: Option<String>,
    pub vehicle: Option<String>,
    #[serde(default)]
    pub license: String,
    #[serde(default)]
    pub retain_raw: bool,
    #[serde(default)]
    pub retain_derived: bool,
    #[serde(default)]
    pub ai: bool,
    #[serde(default)]
    pub publish: bool,
    #[serde(default)]
    pub cache_hours: u16,
    #[serde(default)]
    pub procedure_file: bool,
    #[serde(default)]
    pub procedure_api: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub procedure_connector: Option<String>,
}

impl Source {
    pub fn check(&self) -> WebResult<()> {
        if self.name.trim().is_empty()
            || self.name.len() > 90
            || self.reason.len() > 3000
            || self.license.len() > 2000
            || !["Import", "Manual entry", "Reference only", "API only"]
                .contains(&self.mode.as_str())
            || self.url.as_ref().is_some_and(|url| !http_url(url))
            || self.stage.as_ref().is_some_and(|id| stage(id).is_none())
        {
            return Err(Error::bad(
                "Check the source name, access mode, stage and HTTP link.",
            ));
        }
        if self.status == "active" && self.license.trim().is_empty() {
            return Err(Error::bad(
                "Record the source agreement or license before enabling it.",
            ));
        }
        if matches!(self.mode.as_str(), "API only" | "Reference only")
            && (self.retain_raw || self.retain_derived || self.ai || self.publish)
        {
            return Err(Error::bad(
                "Reference and API-only sources cannot grant corpus rights.",
            ));
        }
        if self.cache_hours > 168 || self.cache_hours > 0 && self.mode != "API only" {
            return Err(Error::bad(
                "API caching accepts a retention period of up to 168 hours.",
            ));
        }
        if (self.procedure_api || self.procedure_file)
            && (self.mode != "Import"
                || !self
                    .stage
                    .as_deref()
                    .is_some_and(garageaid_backoffice::repair_document::supports_stage)
                || !self.retain_derived)
        {
            return Err(Error::bad(
                "Repair imports require an Import source for a repair information stage with permission to retain normalized records.",
            ));
        }
        Ok(())
    }
    pub fn permits_record(&self) -> bool {
        self.status == "active"
            && self.retain_derived
            && matches!(self.mode.as_str(), "Import" | "Manual entry")
    }
}

#[derive(Deserialize)]
pub struct Seed {
    pub stages: Vec<Stage>,
    pub sources: BTreeMap<String, Source>,
    pub vehicles: Vec<Scope>,
}
pub static SEED: LazyLock<Seed> = LazyLock::new(|| {
    let mut seed: Seed = serde_json::from_str(include_str!("catalog.json"))
        .expect("checked-in vehicle stage registry");
    for stage in &mut seed.stages {
        stage
            .gaps
            .extend(stage.operation_gaps.iter().map(|gap| gap.label.clone()));
    }
    seed
});
pub fn stage(id: &str) -> Option<&'static Stage> {
    SEED.stages.iter().find(|stage| stage.id == id)
}
pub async fn seed(db: &Client) -> anyhow::Result<()> {
    for (id, source) in &SEED.sources {
        db.execute(
            "INSERT INTO sources (id,details) VALUES ($1,$2) ON CONFLICT DO NOTHING",
            &[&id, &serde_json::to_value(source)?],
        )
        .await?;
    }
    for scope in &SEED.vehicles {
        db.execute(
            "INSERT INTO vehicles (id,scope) VALUES ($1,$2) ON CONFLICT DO NOTHING",
            &[&scope.id, &serde_json::to_value(scope)?],
        )
        .await?;
    }
    for row in db.query(
        "SELECT id,scope FROM vehicles WHERE repair_fitment_key IS NULL AND scope ? 'repair_variant' ORDER BY created_at,id",
        &[],
    ).await? {
        let vehicle: RegisteredVehicle = serde_json::from_value(row.get(1))?;
        if vehicle.repair_variant.is_none() || !vehicle.valid() {
            continue;
        }
        let id: String = row.get(0);
        // Preserve existing records and source bindings when historical aliases exist.
        if let Err(error) = db.execute(
            "UPDATE vehicles SET repair_fitment_key=$2 WHERE id=$1 AND repair_fitment_key IS NULL",
            &[&id,&vehicle.fitment_key()],
        ).await
            && error.as_db_error().is_none_or(|error| error.constraint() != Some("exact_repair_vehicle"))
        {
            return Err(error.into());
        }
    }
    Ok(())
}
pub async fn scope(db: &impl GenericClient, id: &str) -> WebResult<Scope> {
    serde_json::from_value(vehicle_details(db, id).await?).map_err(Error::data)
}

async fn vehicle_details(db: &impl GenericClient, id: &str) -> WebResult<Value> {
    let row = db
        .query_opt("SELECT scope FROM vehicles WHERE id=$1", &[&id])
        .await?
        .ok_or_else(|| Error::not_found("Vehicle not found"))?;
    Ok(row.get(0))
}

#[derive(Deserialize, Serialize)]
pub struct RegisteredVehicle {
    #[serde(flatten)]
    pub scope: Scope,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub repair_variant: Option<VehicleVariant>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub build_date: Option<String>,
}

impl RegisteredVehicle {
    pub fn confirmed_variant(&self) -> Value {
        let Some(variant) = &self.repair_variant else {
            return json!({});
        };
        let mut confirmed = serde_json::to_value(variant).expect("vehicle variant is serializable");
        confirmed
            .as_object_mut()
            .expect("vehicle variant object")
            .retain(|_, value| {
                !value.is_null() && !value.as_object().is_some_and(serde_json::Map::is_empty)
            });
        confirmed
    }

    pub fn fitment_key(&self) -> String {
        let scope = &self.scope;
        let confirmed = json!({
            "make":scope.make.to_ascii_lowercase(),"model":scope.model.to_ascii_lowercase(),
            "year":scope.year.parse::<u16>().ok(),"market":scope.market.to_ascii_lowercase(),
            "type":scope.kind.to_ascii_lowercase(),"variant":self.confirmed_variant(),
            "build_date":self.build_date,
        });
        crate::auth::hash(&serde_json::to_vec(&confirmed).expect("vehicle fitment is serializable"))
    }

    pub fn valid(&self) -> bool {
        self.scope.valid()
            && self
                .build_date
                .as_deref()
                .is_none_or(garageaid_backoffice::procedure::valid_build_date)
            && self.repair_variant.as_ref().is_none_or(|variant| {
                variant.engine.as_deref().is_some_and(valid_vehicle_code)
                    && [
                        &variant.generation,
                        &variant.transmission,
                        &variant.drivetrain,
                        &variant.body,
                        &variant.ecu,
                    ]
                    .into_iter()
                    .all(|condition| match condition {
                        Restriction::Specified(value) => valid_vehicle_code(value),
                        _ => true,
                    })
                    && match &variant.production {
                        Restriction::Specified(conditions) => conditions.0.iter().all(|(name, value)| {
                            valid_vehicle_code(name)
                                && matches!(value, Some(ProductionValue::Exact(code)) if valid_vehicle_code(code))
                        }),
                        _ => true,
                    }
            })
    }
}

fn valid_vehicle_code(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 100
        && value.trim() == value
        && !value.chars().any(char::is_control)
}

pub async fn registered_vehicle(db: &impl GenericClient, id: &str) -> WebResult<RegisteredVehicle> {
    serde_json::from_value(vehicle_details(db, id).await?).map_err(Error::data)
}

pub async fn source(db: &impl GenericClient, id: &str) -> WebResult<(Source, i32)> {
    source_row(db, "SELECT details,revision FROM sources WHERE id=$1", id).await
}

pub async fn lock_source(db: &impl GenericClient, id: &str) -> WebResult<(Source, i32)> {
    source_row(
        db,
        "SELECT details,revision FROM sources WHERE id=$1 FOR SHARE",
        id,
    )
    .await
}

async fn source_row(db: &impl GenericClient, sql: &str, id: &str) -> WebResult<(Source, i32)> {
    let row = db
        .query_opt(sql, &[&id])
        .await?
        .ok_or_else(|| Error::not_found("Source not found"))?;
    Ok((
        serde_json::from_value(row.get(0)).map_err(Error::data)?,
        row.get(1),
    ))
}
pub fn applies(source: &Source, id: &str, metadata: &Stage, scope: &Scope) -> bool {
    if source.vehicle.as_ref().is_some_and(|v| v != &scope.id)
        || source.stage.as_ref().is_some_and(|s| s != &metadata.id)
    {
        return false;
    }
    match id {
        "author" => source.stage.as_ref().is_none_or(|s| s == &metadata.id),
        "vpic" | "recalls" => {
            scope.market == "United States" && metadata.sources.iter().any(|key| key == id)
        }
        _ => source.stage.is_some() || metadata.sources.iter().any(|key| key == id),
    }
}

pub fn record_perm(details: &Value, record: &Value) -> bool {
    details["status"] == "active"
        && details["publish"] == true
        && details["retain_derived"] == true
        && matches!(details["mode"].as_str(), Some("Import" | "Manual entry"))
        && record["source_revision"].as_i64().is_some()
}

pub fn visible_snapshot(mut snapshot: Value, registry: &[(String, Source, i32)]) -> Value {
    if let Some(records) = snapshot["records"].as_array_mut() {
        records.retain(|record| {
            registry.iter().any(|(id, source, revision)| {
                record["source_id"] == *id
                    && record["source_revision"] == *revision
                    && source.publish
                    && source.permits_record()
            })
        });
    }
    snapshot
}
