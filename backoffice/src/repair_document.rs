use crate::{
    EvidenceSummary, Scope, http_url,
    procedure::{
        self, ApplicabilityMatch, CoverageGap, Provenance, TighteningSequence,
        VehicleApplicability, VehicleVariant,
    },
};
use base64::{Engine, engine::general_purpose::STANDARD};
use serde::{Deserialize, Serialize};

pub const MAX_DOCUMENT_JSON_BYTES: usize = 12 * 1024 * 1024;
const MAX_ASSET_BYTES: usize = 8 * 1024 * 1024;

pub fn supports_stage(stage: &str) -> bool {
    matches!(
        stage,
        "procedures"
            | "service-manuals"
            | "wiring"
            | "diagnostics"
            | "torque"
            | "schedule"
            | "fluids"
            | "parts"
            | "tires"
            | "bulletins"
            | "owner"
            | "labor"
    )
}

#[derive(Debug, Clone, Copy, Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Kind {
    ServiceManual,
    WiringDiagram,
    ConnectorView,
    Pinout,
    GroundLocation,
    SpliceLocation,
    FuseLocation,
    RelayLocation,
    ComponentLocation,
    Diagnostic,
    TighteningSpecification,
    MaintenanceSchedule,
    FluidSpecification,
    PartFitment,
    TireWheelSpecification,
    ServiceBulletin,
    OwnerManual,
    LaborTime,
    PartsPricing,
}

impl Kind {
    pub fn stage(self) -> &'static str {
        match self {
            Self::ServiceManual => "service-manuals",
            Self::WiringDiagram
            | Self::ConnectorView
            | Self::Pinout
            | Self::GroundLocation
            | Self::SpliceLocation
            | Self::FuseLocation
            | Self::RelayLocation
            | Self::ComponentLocation => "wiring",
            Self::Diagnostic => "diagnostics",
            Self::TighteningSpecification => "torque",
            Self::MaintenanceSchedule => "schedule",
            Self::FluidSpecification => "fluids",
            Self::PartFitment => "parts",
            Self::TireWheelSpecification => "tires",
            Self::ServiceBulletin => "bulletins",
            Self::OwnerManual => "owner",
            Self::LaborTime | Self::PartsPricing => "labor",
        }
    }
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Document {
    pub schema_version: u16,
    pub kind: Kind,
    pub operation: String,
    pub provenance: Provenance,
    pub applicability: Vec<VehicleApplicability>,
    pub title: String,
    pub text: String,
    #[serde(default)]
    pub sections: Vec<Section>,
    #[serde(default)]
    pub pins: Vec<Pin>,
    #[serde(default)]
    pub diagnostic_tests: Vec<DiagnosticTest>,
    #[serde(default)]
    pub tightening: Vec<TighteningSequence>,
    #[serde(default)]
    pub assets: Vec<Asset>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Section {
    pub title: String,
    pub text: String,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Pin {
    pub connector: String,
    pub terminal: String,
    pub function: String,
    pub wire_color: Option<String>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct DiagnosticTest {
    pub instruction: String,
    pub conditions: String,
    pub expected_result: String,
}

#[derive(Debug, Clone, Copy, Deserialize, Serialize)]
pub enum Media {
    #[serde(rename = "application/pdf")]
    Pdf,
    #[serde(rename = "image/png")]
    Png,
    #[serde(rename = "image/jpeg")]
    Jpeg,
}

impl Media {
    pub fn content_type(self) -> &'static str {
        match self {
            Self::Pdf => "application/pdf",
            Self::Png => "image/png",
            Self::Jpeg => "image/jpeg",
        }
    }

    pub fn extension(self) -> &'static str {
        match self {
            Self::Pdf => "pdf",
            Self::Png => "png",
            Self::Jpeg => "jpg",
        }
    }

    fn signature(self) -> &'static [u8] {
        match self {
            Self::Pdf => b"%PDF-",
            Self::Png => b"\x89PNG\r\n\x1a\n",
            Self::Jpeg => b"\xff\xd8\xff",
        }
    }
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Asset {
    pub title: String,
    pub media_type: Media,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub url: Option<String>,
    // Content stays in the permission-gated original, outside normalized JSON and search.
    #[serde(default, skip_serializing)]
    pub content_base64: Option<String>,
}

impl Asset {
    pub fn decode(&self) -> Option<Vec<u8>> {
        let encoded = self.content_base64.as_deref()?;
        if encoded.len() > MAX_ASSET_BYTES.div_ceil(3) * 4 {
            return None;
        }
        let data = STANDARD.decode(encoded).ok()?;
        (data.len() > self.media_type.signature().len()
            && data.len() <= MAX_ASSET_BYTES
            && data.starts_with(self.media_type.signature()))
        .then_some(data)
    }
}

impl Document {
    pub fn decode(input: &[u8]) -> serde_json::Result<Self> {
        if input.len() > MAX_DOCUMENT_JSON_BYTES {
            return Err(serde::de::Error::custom(
                "Repair document exceeds the import size limit",
            ));
        }
        if input.iter().find(|byte| !byte.is_ascii_whitespace()) != Some(&b'{') {
            return Err(serde::de::Error::custom(
                "Expected a repair document object",
            ));
        }
        let document: Self = serde_json::from_slice(input)?;
        if document.schema_version != 1 {
            return Err(serde::de::Error::custom(
                "Unsupported repair document schema",
            ));
        }
        if input.windows(6).any(|window| window == br"\u0000")
            && procedure::has_nul(&serde_json::to_value(&document)?)
        {
            return Err(serde::de::Error::custom(
                "Repair document contains a null character",
            ));
        }
        Ok(document)
    }

    pub fn validate(
        &self,
        scope: &Scope,
        variant: &VehicleVariant,
        build_date: Option<&str>,
        allow_archive: bool,
    ) -> (ApplicabilityMatch, Vec<CoverageGap>) {
        let citation = self.provenance.citation.as_deref();
        let (applicability, mut validation) = procedure::validate_applicability(
            &self.applicability,
            scope,
            variant,
            build_date,
            citation,
        );
        let mut gap = |field: &str, reason: &str| {
            validation.add(
                field,
                procedure::GapKind::Invalid,
                reason,
                "Check the provider document and import a corrected copy.",
                citation,
            );
        };
        let bounded = |value: &str, limit: usize| !value.trim().is_empty() && value.len() <= limit;
        if !EvidenceSummary::valid_fields(
            &self.title,
            &self.text,
            citation.unwrap_or_default(),
            &[],
            false,
        ) {
            gap(
                "summary",
                "The document needs a valid title, text and source citation.",
            );
        }
        if self.sections.len() > 64
            || self
                .sections
                .iter()
                .any(|section| !bounded(&section.title, 160) || !bounded(&section.text, 16_000))
        {
            gap(
                "sections",
                "Use up to 64 sections with a title and text for each.",
            );
        }
        if matches!(self.kind, Kind::Pinout) && self.pins.is_empty()
            || self.pins.len() > 256
            || self.pins.iter().any(|pin| {
                !bounded(&pin.connector, 160)
                    || !bounded(&pin.terminal, 80)
                    || !bounded(&pin.function, 500)
                    || pin
                        .wire_color
                        .as_deref()
                        .is_some_and(|value| !bounded(value, 80))
            })
        {
            gap(
                "pins",
                "A pinout needs each connector, terminal and sourced function.",
            );
        }
        if matches!(self.kind, Kind::Diagnostic) && self.diagnostic_tests.is_empty()
            || self.diagnostic_tests.len() > 32
            || self.diagnostic_tests.iter().any(|test| {
                ![&test.instruction, &test.conditions, &test.expected_result]
                    .into_iter()
                    .all(|value| bounded(value, 2000))
            })
        {
            gap(
                "diagnostic_tests",
                "Diagnostics need the test instructions, conditions and expected results.",
            );
        }
        if matches!(self.kind, Kind::WiringDiagram | Kind::ConnectorView) && self.assets.is_empty()
        {
            gap(
                "assets",
                "A diagram or connector view needs the actual image, PDF or source asset link.",
            );
        }
        if matches!(self.kind, Kind::ServiceManual | Kind::OwnerManual)
            && self.assets.is_empty()
            && self.sections.is_empty()
        {
            gap(
                "content",
                "A manual needs its sections or a document asset.",
            );
        }
        let mut total = 0;
        let assets_valid = self.assets.len() <= 16
            && self.assets.iter().all(|asset| {
                bounded(&asset.title, 160)
                    && match (&asset.url, &asset.content_base64) {
                        (Some(url), None) => http_url(url) && url.starts_with("https://"),
                        (None, Some(_)) => asset.decode().is_some_and(|bytes| {
                            total += bytes.len();
                            total <= MAX_ASSET_BYTES
                        }),
                        _ => false,
                    }
            });
        if !assets_valid {
            gap(
                "assets",
                "Supply up to 16 HTTPS links or PDF, PNG or JPEG files, with up to 8 MiB of files in total.",
            );
        }
        if self
            .assets
            .iter()
            .any(|asset| asset.content_base64.is_some())
            && !allow_archive
        {
            gap(
                "assets",
                "Storing these files requires raw retention permission for the document’s entire scope.",
            );
        }
        if self.tightening.len() > 32
            || matches!(self.kind, Kind::TighteningSpecification) && self.tightening.is_empty()
        {
            gap(
                "tightening",
                "A torque specification needs up to 32 complete tightening sequences.",
            );
        } else {
            for (index, sequence) in self.tightening.iter().enumerate() {
                validation.torque(&format!("tightening[{index}]"), sequence, citation);
            }
        }
        (applicability, validation.gaps)
    }
}
