use crate::web::{Error, WebResult};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{collections::BTreeMap, sync::LazyLock};
use tokio_postgres::{Client, GenericClient};

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Scope {
    pub id: String,
    pub year: String,
    pub make: String,
    pub model: String,
    #[serde(rename = "type")]
    pub kind: String,
    pub market: String,
    pub context: Vec<String>,
}
impl Scope {
    pub fn check(&self) -> WebResult<()> {
        let valid_year = self
            .year
            .parse::<u16>()
            .is_ok_and(|y| (1885..=2100).contains(&y));
        if !valid_year
            || !["Car", "Motorcycle", "Light truck"].contains(&self.kind.as_str())
            || ![&self.market, &self.make, &self.model]
                .into_iter()
                .all(|s| s.trim() == s && !s.is_empty() && s.len() <= 80)
            || self.context.len() > 8
            || self
                .context
                .iter()
                .any(|s| s.trim().is_empty() || s.len() > 100)
        {
            return Err(Error::bad(
                "Enter a valid year, make, model, market and vehicle type.",
            ));
        }
        Ok(())
    }
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct Stage {
    pub id: String,
    pub name: String,
    pub icon: String,
    pub detail: String,
    pub access: String,
    pub priority: String,
    pub sources: Vec<String>,
    pub gaps: Vec<String>,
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
        Ok(())
    }
    pub fn permits_record(&self) -> bool {
        self.status == "active"
            && self.retain_derived
            && matches!(self.mode.as_str(), "Import" | "Manual entry")
    }
}

pub fn http_url(url: &str) -> bool {
    url.len() <= 2048
        && reqwest::Url::parse(url).is_ok_and(|value| {
            matches!(value.scheme(), "https" | "http")
                && value.has_host()
                && value.username().is_empty()
                && value.password().is_none()
        })
}
#[derive(Deserialize)]
pub struct Seed {
    pub stages: Vec<Stage>,
    pub sources: BTreeMap<String, Source>,
    pub vehicles: Vec<Scope>,
}
pub static SEED: LazyLock<Seed> = LazyLock::new(|| {
    serde_json::from_str(include_str!("catalog.json")).expect("checked-in vehicle stage registry")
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
    Ok(())
}
pub async fn scope(db: &impl GenericClient, id: &str) -> WebResult<Scope> {
    let row = db
        .query_opt("SELECT scope FROM vehicles WHERE id=$1", &[&id])
        .await?
        .ok_or_else(|| Error::not_found("Vehicle not found"))?;
    serde_json::from_value(row.get(0)).map_err(Error::data)
}
pub async fn source(db: &impl GenericClient, id: &str) -> WebResult<(Source, i32)> {
    let row = db
        .query_opt("SELECT details,revision FROM sources WHERE id=$1", &[&id])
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
