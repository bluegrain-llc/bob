use serde::{Deserialize, Serialize};
use std::ops::RangeInclusive;

pub(crate) const MODEL_YEARS: RangeInclusive<u16> = 1885..=2100;
pub(crate) const VEHICLE_TYPES: [&str; 3] = ["Car", "Motorcycle", "Light truck"];
pub(crate) const MAX_SUMMARY_STEPS: usize = 32;
pub(crate) const MAX_SUMMARY_TITLE_BYTES: usize = 160;
pub(crate) const MAX_SUMMARY_BODY_BYTES: usize = 16_000;
pub(crate) const MAX_SOURCED_TEXT_BYTES: usize = 2000;
pub(crate) const MAX_CITATION_BYTES: usize = 2048;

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
    pub fn valid(&self) -> bool {
        self.year
            .parse::<u16>()
            .is_ok_and(|y| MODEL_YEARS.contains(&y))
            && VEHICLE_TYPES.contains(&self.kind.as_str())
            && [&self.market, &self.make, &self.model]
                .into_iter()
                .all(|name| valid_catalog_name(name))
            && self.context.len() <= 8
            && self
                .context
                .iter()
                .all(|s| !s.trim().is_empty() && s.len() <= 100)
    }
}

pub(crate) fn valid_catalog_name(name: &str) -> bool {
    name.trim() == name && !name.is_empty() && name.len() <= 80
}

#[derive(Debug, Clone, Deserialize, Serialize)]
pub struct EvidenceSummary {
    pub title: String,
    pub text: String,
    pub citation: String,
    #[serde(default)]
    pub steps: Vec<String>,
}

impl EvidenceSummary {
    pub fn valid(&self, require_steps: bool) -> bool {
        Self::valid_fields(
            &self.title,
            &self.text,
            &self.citation,
            &self.steps,
            require_steps,
        )
    }

    pub fn valid_fields(
        title: &str,
        text: &str,
        citation: &str,
        steps: &[String],
        require_steps: bool,
    ) -> bool {
        valid_text(Some(title), MAX_SUMMARY_TITLE_BYTES)
            && valid_text(Some(text), MAX_SUMMARY_BODY_BYTES)
            && http_url(citation)
            && steps.len() <= MAX_SUMMARY_STEPS
            && steps
                .iter()
                .all(|step| valid_text(Some(step), MAX_SOURCED_TEXT_BYTES))
            && (!require_steps || !steps.is_empty())
    }
}

pub(crate) fn valid_text(value: Option<&str>, limit: usize) -> bool {
    value.is_some_and(|value| !value.trim().is_empty() && value.len() <= limit)
}

pub fn http_url(url: &str) -> bool {
    url.len() <= MAX_CITATION_BYTES
        && reqwest::Url::parse(url).is_ok_and(|value| {
            matches!(value.scheme(), "https" | "http")
                && value.has_host()
                && value.username().is_empty()
                && value.password().is_none()
        })
}
