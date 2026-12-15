mod applicability;
mod decode;
mod validation;

use decode::provider_object;

pub use applicability::{
    ApplicabilityMatch, BoundRange, BuildPeriod, ProductionConditions, ProductionValue,
    Restriction, VehicleApplicability, VehicleVariant, valid_build_date,
};

use crate::{EvidenceSummary, Scope};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{error::Error, fmt};

pub const SCHEMA_VERSION: u16 = 1;
pub const MAX_PROCEDURE_JSON_BYTES: usize = 512 * 1024;

/// Decode a canonical import with the raw size limit and the typed schema.
pub fn decode_json(input: &[u8]) -> serde_json::Result<ProviderProcedure> {
    if input.len() > MAX_PROCEDURE_JSON_BYTES {
        return Err(serde::de::Error::custom(format!(
            "Repair procedure JSON exceeds the {MAX_PROCEDURE_JSON_BYTES}-byte limit"
        )));
    }
    serde_json::from_slice(input)
}

#[derive(Debug)]
pub enum StorageDecodeError {
    InvalidJson(serde_json::Error),
    Serialize(serde_json::Error),
    NullCharacter,
}

impl fmt::Display for StorageDecodeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::InvalidJson(error) | Self::Serialize(error) => error.fmt(f),
            Self::NullCharacter => f.write_str("The repair document contains a null character"),
        }
    }
}

impl Error for StorageDecodeError {}

/// Decode canonical procedure JSON and check whether PostgreSQL JSONB can store it.
pub fn decode_json_for_storage(input: &[u8]) -> Result<ProviderProcedure, StorageDecodeError> {
    let procedure = decode_json(input).map_err(StorageDecodeError::InvalidJson)?;
    if input.windows(6).any(|window| window == br"\u0000")
        && has_nul(&serde_json::to_value(&procedure).map_err(StorageDecodeError::Serialize)?)
    {
        return Err(StorageDecodeError::NullCharacter);
    }
    Ok(procedure)
}

pub(crate) fn has_nul(value: &Value) -> bool {
    match value {
        Value::String(text) => text.contains('\0'),
        Value::Array(list) => list.iter().any(has_nul),
        Value::Object(map) => map
            .iter()
            .any(|(key, value)| key.contains('\0') || has_nul(value)),
        _ => false,
    }
}

pub(crate) fn validate_applicability<'a>(
    applications: &[VehicleApplicability],
    scope: &Scope,
    confirmed_variant: &VehicleVariant,
    confirmed_build_date: Option<&str>,
    citation: Option<&'a str>,
) -> (ApplicabilityMatch, validation::Validation<'a>) {
    let mut validation = validation::Validation::new(citation);
    let matched = applicability::evaluate(
        applications,
        scope,
        confirmed_variant,
        confirmed_build_date,
        &mut validation,
    );
    (matched, validation)
}

/// The caller establishes acquisition permission before selecting a delivery route.
/// These values record the route taken and confer no further usage rights.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Delivery {
    AuthorizedApiResponse,
    ApprovedImportFile,
}

provider_object! {
    pub struct ProviderProcedure {
        pub schema_version: u16,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        pub operation: Option<String>,
        #[serde(default, deserialize_with = "decode::null_or_default")]
        pub provenance: Provenance,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub applicability: Option<Vec<VehicleApplicability>>,
        pub title: Option<String>,
        pub text: Option<String>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub prerequisites: Option<Vec<SourcedText>>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub warnings: Option<Vec<SourcedText>>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub tools: Option<Vec<SourcedText>>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub parts: Option<Vec<Part>>,
        #[serde(default, deserialize_with = "decode::optional_bounded_list::<_, _, { decode::MAX_DECODED_STEPS }>")]
        pub steps: Option<Vec<Step>>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub links: Option<Vec<SupportLink>>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub completion_checks: Option<Vec<SourcedText>>,
    }
}

provider_object! {
    #[derive(Default)]
    pub struct Provenance {
        pub document_id: Option<String>,
        pub revision: Option<String>,
        pub citation: Option<String>,
        pub original_oem: Option<String>,
    }
}

provider_object! {
    pub struct SourcedText {
        pub text: Option<String>,
        /// When omitted, use the nearest valid enclosing citation.
        pub citation: Option<String>,
    }
}

provider_object! {
    pub struct Part {
        pub description: Option<SourcedText>,
        pub part_number: Option<String>,
    }
}

provider_object! {
    pub struct Step {
        pub id: Option<String>,
        pub instruction: Option<SourcedText>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub links: Option<Vec<SupportLink>>,
        #[serde(default, deserialize_with = "decode::optional_bounded_list::<_, _, { decode::MAX_TORQUE_SEQUENCES }>")]
        pub torque: Option<Vec<TighteningSequence>>,
    }
}

provider_object! {
    pub struct SupportLink {
        pub kind: Option<LinkKind>,
        pub reference: Option<String>,
        pub citation: Option<String>,
        /// An adapter records a target only when it can establish the destination.
        pub target: Option<LinkTarget>,
    }
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum LinkKind {
    Procedure,
    Diagram,
}

provider_object! {
    pub struct LinkTarget {
        pub document_id: Option<String>,
        pub citation: Option<String>,
    }
}

provider_object! {
    pub struct TighteningSequence {
        pub fastener: Option<String>,
        pub location: Option<String>,
        pub application: Option<String>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub conditions: Option<Vec<SourcedText>>,
        pub replacement: Option<Replacement>,
        pub citation: Option<String>,
        /// Number of passes established by the source, independent of the number captured.
        pub pass_count: Option<u16>,
        #[serde(default, deserialize_with = "decode::optional_bounded_list::<_, _, { decode::MAX_TIGHTENING_PASSES }>")]
        pub passes: Option<Vec<TighteningPass>>,
    }
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Replacement {
    Required,
    ReuseAllowed,
}

provider_object! {
    pub struct TighteningPass {
        pub number: Option<u16>,
        pub value: Option<f64>,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub max_value: Restriction<f64>,
        pub unit: Option<TorqueUnit>,
        pub action: Option<TighteningAction>,
        #[serde(default, deserialize_with = "decode::optional_list")]
        pub fastener_order: Option<Vec<String>>,
        pub citation: Option<String>,
    }
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum TighteningAction {
    Tighten,
    Loosen,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum TorqueUnit {
    NewtonMetre,
    PoundFoot,
    PoundInch,
    KilogramForceMetre,
    Degree,
}

#[derive(Debug, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum GapKind {
    Missing,
    Invalid,
    Unresolved,
    Mismatch,
}

#[derive(Debug, Serialize)]
pub struct CoverageGap {
    pub field: String,
    pub kind: GapKind,
    pub reason: String,
    pub next_action: String,
    pub citation: Option<String>,
}

/// Registry identity for the delivering provider, supplied by the backoffice.
#[derive(Debug, Serialize)]
pub struct RegisteredSource {
    pub source_id: String,
    pub source_revision: i32,
}

#[derive(Debug, Serialize)]
pub struct ReviewCandidate {
    delivery: Delivery,
    source: RegisteredSource,
    vehicle_id: String,
    applicability: ApplicabilityMatch,
    procedure: ProviderProcedure,
    gaps: Vec<CoverageGap>,
}

/// The legacy review/search fields keep their existing shape. Instructions alone
/// are flattened into `steps`. The full structured evidence is retained under
/// `procedure`, including warnings, provenance and links.
#[derive(Debug, Serialize)]
pub struct CompleteRecord<'a> {
    #[serde(flatten)]
    pub summary: EvidenceSummary,
    #[serde(flatten)]
    pub source: &'a RegisteredSource,
    pub procedure: &'a ProviderProcedure,
    pub delivery: Delivery,
    pub applicability_index: usize,
    pub vehicle_id: &'a str,
}

impl ReviewCandidate {
    pub fn applicability(&self) -> ApplicabilityMatch {
        self.applicability
    }

    pub fn source(&self) -> &RegisteredSource {
        &self.source
    }

    pub fn procedure(&self) -> &ProviderProcedure {
        &self.procedure
    }

    pub fn gaps(&self) -> &[CoverageGap] {
        &self.gaps
    }

    /// Returns the complete evidence for the existing record shape. The caller
    /// is still responsible for source policy, review and publication checks.
    pub fn complete_record(&self) -> Option<CompleteRecord<'_>> {
        let ApplicabilityMatch::Matched { index } = self.applicability else {
            return None;
        };
        if !self.gaps.is_empty() {
            return None;
        }
        let procedure = &self.procedure;
        let steps = procedure
            .steps
            .as_ref()?
            .iter()
            .map(|step| step.instruction.as_ref()?.text.clone())
            .collect::<Option<Vec<_>>>()?;
        Some(CompleteRecord {
            summary: EvidenceSummary {
                title: procedure.title.clone()?,
                text: procedure.text.clone()?,
                citation: procedure.provenance.citation.clone()?,
                steps,
            },
            procedure,
            source: &self.source,
            delivery: self.delivery,
            applicability_index: index,
            vehicle_id: &self.vehicle_id,
        })
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum IntakeError {
    UnsupportedSchemaVersion(u16),
    InvalidSource,
}

impl fmt::Display for IntakeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::UnsupportedSchemaVersion(version) => {
                write!(f, "Unsupported repair procedure schema version {version}")
            }
            Self::InvalidSource => f.write_str("A registered source and its revision are required"),
        }
    }
}

impl Error for IntakeError {}

/// Evaluate normalized provider evidence from either delivery route. Adapters
/// map provider-specific data into `ProviderProcedure`; use `decode_json` for
/// canonical JSON files. The caller supplies the selected catalog
/// scope and its independently established vehicle conditions. Provider data
/// and the scope's free-text context cannot establish those conditions.
pub fn intake(
    delivery: Delivery,
    source: RegisteredSource,
    procedure: ProviderProcedure,
    scope: &Scope,
    confirmed_variant: &VehicleVariant,
    confirmed_build_date: Option<&str>,
) -> Result<ReviewCandidate, IntakeError> {
    if procedure.schema_version != SCHEMA_VERSION {
        return Err(IntakeError::UnsupportedSchemaVersion(
            procedure.schema_version,
        ));
    }
    if source.source_id.trim().is_empty() || source.source_revision < 1 {
        return Err(IntakeError::InvalidSource);
    }
    let (applicability, mut validation) = validate_applicability(
        procedure.applicability.as_deref().unwrap_or_default(),
        scope,
        confirmed_variant,
        confirmed_build_date,
        procedure.provenance.citation.as_deref(),
    );
    validation.procedure(&procedure);
    Ok(ReviewCandidate {
        delivery,
        source,
        vehicle_id: scope.id.clone(),
        applicability,
        gaps: validation.gaps,
        procedure,
    })
}
