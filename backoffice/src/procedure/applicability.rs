use super::{
    GapKind,
    decode::{MAX_COLLECTION_ITEMS, null_or_default, provider_object},
    validation::Validation,
};
use crate::{
    Scope,
    evidence::{MODEL_YEARS, VEHICLE_TYPES, valid_catalog_name, valid_text},
};
use serde::{
    Deserialize, Deserializer, Serialize, Serializer,
    de::{Error, MapAccess, Visitor, value::MapAccessDeserializer},
};
use std::{
    collections::{BTreeMap, BTreeSet},
    fmt,
};

const MAX_PRODUCTION_NAME_BYTES: usize = 100;
// Keep complete field paths. The longest uses a bounded production name.
const MAX_MISMATCH_FIELDS: usize = 6;

/// An omitted provider restriction is unrestricted. An explicit null leaves
/// the requirement unknown and prevents confirming applicability.
/// Both states serialize as null on their own. Use a serde default on
/// containing fields and omit the field when its value is `Unrestricted`.
#[derive(Debug, Default)]
pub enum Restriction<T> {
    #[default]
    Unrestricted,
    Unknown,
    Specified(T),
}

impl<T> Restriction<T> {
    pub(super) fn unrestricted(&self) -> bool {
        matches!(self, Self::Unrestricted)
    }

    pub(super) fn specified(&self) -> Option<&T> {
        match self {
            Self::Specified(value) => Some(value),
            _ => None,
        }
    }

    fn compare(&self, check: impl FnOnce(&T) -> FieldMatch) -> FieldMatch {
        match self {
            Self::Unrestricted => FieldMatch::Match,
            Self::Unknown => FieldMatch::UnknownProvider,
            Self::Specified(value) => check(value),
        }
    }
}

impl<'de, T: Deserialize<'de>> Deserialize<'de> for Restriction<T> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        Option::<T>::deserialize(deserializer)
            .map(|value| value.map_or(Self::Unknown, Self::Specified))
    }
}

impl<T: Serialize> Serialize for Restriction<T> {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        self.specified().serialize(serializer)
    }
}

provider_object! {
    #[derive(Default)]
    pub struct VehicleVariant {
        pub engine: Option<String>,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub generation: Restriction<String>,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub transmission: Restriction<String>,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub drivetrain: Restriction<String>,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub body: Restriction<String>,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub ecu: Restriction<String>,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub production: Restriction<ProductionConditions>,
    }
}

impl VehicleVariant {
    fn additional_conditions(&self) -> [(&'static str, &Restriction<String>); 5] {
        [
            ("variant.generation", &self.generation),
            ("variant.transmission", &self.transmission),
            ("variant.drivetrain", &self.drivetrain),
            ("variant.body", &self.body),
            ("variant.ecu", &self.ecu),
        ]
    }
}

provider_object! {
    #[derive(Default)]
    pub struct VehicleApplicability {
        pub make: Option<String>,
        pub model: Option<String>,
        pub year: Option<u16>,
        pub market: Option<String>,
        #[serde(rename = "type")]
        pub kind: Option<String>,
        #[serde(default, deserialize_with = "null_or_default")]
        pub variant: VehicleVariant,
        #[serde(default, skip_serializing_if = "Restriction::unrestricted")]
        pub build_period: Restriction<BuildPeriod>,
        pub citation: Option<String>,
    }
}

pub type BuildPeriod = BoundRange<String>;

provider_object! {
    pub struct BoundRange<T> {
        #[serde(default = "Restriction::default", skip_serializing_if = "Restriction::unrestricted")]
        pub from: Restriction<T>,
        #[serde(default = "Restriction::default", skip_serializing_if = "Restriction::unrestricted")]
        pub through: Restriction<T>,
    }
}

impl<T: Ord> BoundRange<T> {
    fn compare(&self, selected: Option<&T>, valid: impl Fn(&T) -> bool) -> FieldMatch {
        let from = self.from.specified().filter(|bound| valid(bound));
        let through = self.through.specified().filter(|bound| valid(bound));
        if from
            .zip(through)
            .is_some_and(|(from, through)| from > through)
        {
            return FieldMatch::UnknownProvider;
        }
        let provider_gap = (from.is_none() && !self.from.unrestricted())
            || (through.is_none() && !self.through.unrestricted())
            || (from.is_none() && through.is_none());
        let selected = selected.filter(|value| valid(value));
        let excludes_vehicle = selected.is_some_and(|selected| {
            from.is_some_and(|from| selected < from)
                || through.is_some_and(|through| selected > through)
        });
        match (excludes_vehicle, provider_gap, selected) {
            (true, true, _) => FieldMatch::MismatchWithProviderGap,
            (true, false, _) => FieldMatch::Mismatch,
            (false, true, _) => FieldMatch::UnknownProvider,
            (false, false, None) => FieldMatch::UnknownVehicle,
            (false, false, Some(_)) => FieldMatch::Match,
        }
    }
}

/// Reject repeated production names before the map would lose earlier evidence.
#[derive(Debug, Serialize)]
#[serde(transparent)]
pub struct ProductionConditions(pub BTreeMap<String, Option<ProductionValue>>);

impl<'de> Deserialize<'de> for ProductionConditions {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct ConditionsVisitor;
        impl<'de> Visitor<'de> for ConditionsVisitor {
            type Value = ProductionConditions;

            fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
                write!(
                    formatter,
                    "an object with at most {MAX_COLLECTION_ITEMS} unique production condition names"
                )
            }

            fn visit_map<M: MapAccess<'de>>(self, mut map: M) -> Result<Self::Value, M::Error> {
                let mut conditions = BTreeMap::new();
                while let Some(name) = map.next_key()? {
                    if conditions.contains_key(&name) {
                        return Err(M::Error::custom("duplicate production condition name"));
                    }
                    if conditions.len() == MAX_COLLECTION_ITEMS {
                        return Err(M::Error::invalid_length(MAX_COLLECTION_ITEMS + 1, &self));
                    }
                    conditions.insert(name, map.next_value()?);
                }
                Ok(ProductionConditions(conditions))
            }
        }
        deserializer.deserialize_map(ConditionsVisitor)
    }
}

/// A named production condition can be an exact code or an inclusive numeric
/// range. The caller supplies only independently confirmed exact codes.
#[derive(Debug, Serialize)]
#[serde(untagged)]
pub enum ProductionValue {
    Exact(String),
    NumericRange(BoundRange<u64>),
}

impl<'de> Deserialize<'de> for ProductionValue {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        struct ConditionVisitor;
        impl<'de> Visitor<'de> for ConditionVisitor {
            type Value = ProductionValue;

            fn expecting(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                f.write_str("a production code or a range object")
            }

            fn visit_str<E: Error>(self, code: &str) -> Result<Self::Value, E> {
                Ok(ProductionValue::Exact(code.into()))
            }

            fn visit_string<E: Error>(self, code: String) -> Result<Self::Value, E> {
                Ok(ProductionValue::Exact(code))
            }

            fn visit_map<M: MapAccess<'de>>(self, map: M) -> Result<Self::Value, M::Error> {
                BoundRange::deserialize(MapAccessDeserializer::new(map))
                    .map(ProductionValue::NumericRange)
            }
        }
        deserializer.deserialize_any(ConditionVisitor)
    }
}

impl ProductionValue {
    fn exact(&self) -> Option<&str> {
        match self {
            Self::Exact(code) => Some(code),
            Self::NumericRange(_) => None,
        }
    }

    fn compare(&self, selected: Option<&str>) -> FieldMatch {
        match self {
            Self::Exact(code) => compare_identifier(Some(code), selected),
            Self::NumericRange(range) => {
                let selected = selected
                    .filter(|value| value.bytes().all(|byte| byte.is_ascii_digit()))
                    .and_then(|value| value.parse::<u64>().ok());
                range.compare(selected.as_ref(), |_| true)
            }
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum ApplicabilityMatch {
    Matched { index: usize },
    Unresolved,
    Mismatch,
}

pub(super) fn evaluate(
    applications: &[VehicleApplicability],
    scope: &Scope,
    variant: &VehicleVariant,
    build_date: Option<&str>,
    validation: &mut Validation<'_>,
) -> ApplicabilityMatch {
    if applications.is_empty() || !scope.valid() || scope.id.trim().is_empty() {
        validation.add(
            "applicability",
            GapKind::Unresolved,
            "Exact provider and selected vehicle applicability are required.",
            "Obtain the provider vehicle conditions and confirm the selected scope.",
            None,
        );
        return ApplicabilityMatch::Unresolved;
    }

    if applications.len() > MAX_COLLECTION_ITEMS {
        validation.collection_limit("applicability", MAX_COLLECTION_ITEMS, None);
        return ApplicabilityMatch::Unresolved;
    }

    let mut matching = Vec::new();
    let mut mismatched = MismatchSummary::default();
    let mut possible = 0;
    let build_date = build_date.map(str::to_owned);
    for (index, application) in applications.iter().enumerate() {
        let check = check(application, scope, variant, build_date.as_ref());
        let citation = application.citation.as_deref();
        let ruled_out = !check.differences.is_empty();
        let has_gaps = check.has_gaps();
        let report = |validation: &mut Validation<'_>| check.report(index, citation, validation);
        if !ruled_out && has_gaps && possible == 0 {
            validation.prioritize_applicability(report);
        } else {
            report(validation);
        }
        if ruled_out {
            mismatched.record(check.differences);
        } else if has_gaps {
            possible += 1;
        } else {
            matching.push(index);
        }
    }

    match (matching.as_slice(), possible) {
        ([index], 0) => ApplicabilityMatch::Matched { index: *index },
        ([], 0) => {
            validation.applicability_summary(
                GapKind::Mismatch,
                mismatched.reason(),
                "Select the documented variant or obtain a procedure for the selected vehicle.",
            );
            ApplicabilityMatch::Mismatch
        }
        ([], 1) => ApplicabilityMatch::Unresolved,
        _ => {
            validation.applicability_summary(
                GapKind::Unresolved,
                "More than one provider variant could match the selected vehicle.",
                "Resolve the overlapping provider variants before selecting the procedure.",
            );
            ApplicabilityMatch::Unresolved
        }
    }
}

#[derive(Default)]
struct MismatchSummary {
    fields: BTreeSet<String>,
    omitted: bool,
}

impl MismatchSummary {
    fn record(&mut self, fields: Vec<String>) {
        for field in fields {
            if self.fields.len() < MAX_MISMATCH_FIELDS {
                self.fields.insert(field);
            } else if !self.fields.contains(&field) {
                self.omitted = true;
                if self.fields.last().is_some_and(|last| &field < last) {
                    self.fields.pop_last();
                    self.fields.insert(field);
                }
            }
        }
    }

    fn reason(self) -> String {
        let fields = self.fields.into_iter().collect::<Vec<_>>().join(", ");
        let omission = if self.omitted {
            " Additional mismatch fields were omitted."
        } else {
            ""
        };
        format!("The selected vehicle differs from every provider variant ({fields}).{omission}")
    }
}

enum FieldMatch {
    Match,
    Mismatch,
    MismatchWithProviderGap,
    UnknownProvider,
    UnknownVehicle,
}

#[derive(Default)]
struct Check {
    invalid_production_name: bool,
    too_many_production_conditions: bool,
    provider_gaps: Vec<String>,
    vehicle_gaps: Vec<String>,
    differences: Vec<String>,
}

impl Check {
    fn has_gaps(&self) -> bool {
        !self.vehicle_gaps.is_empty()
            || !self.provider_gaps.is_empty()
            || self.invalid_production_name
            || self.too_many_production_conditions
    }

    fn report(&self, index: usize, citation: Option<&str>, validation: &mut Validation<'_>) {
        if self.differences.is_empty() {
            for field in &self.vehicle_gaps {
                validation.add(
                    format!("applicability[{index}].{field}"),
                    GapKind::Unresolved,
                    "The selected vehicle condition is missing or invalid.",
                    "Confirm the selected vehicle condition independently of the provider document.",
                    citation,
                );
            }
        }
        if self.invalid_production_name {
            validation.add(
                format!("applicability[{index}].variant.production"),
                GapKind::Invalid,
                format!("A production condition name is blank or exceeds {MAX_PRODUCTION_NAME_BYTES} bytes."),
                "Use a nonempty, concise name for the source condition.",
                citation,
            );
        }
        if self.too_many_production_conditions {
            validation.collection_limit(
                format!("applicability[{index}].variant.production"),
                MAX_COLLECTION_ITEMS,
                citation,
            );
        }
        for field in &self.provider_gaps {
            validation.add(
                format!("applicability[{index}].{field}"),
                GapKind::Unresolved,
                "The provider condition is missing or invalid.",
                "Verify the condition against the provider document.",
                citation,
            );
        }
    }

    fn add(&mut self, field: impl Into<String>, outcome: FieldMatch) {
        match outcome {
            FieldMatch::Match => (),
            FieldMatch::Mismatch => self.differences.push(field.into()),
            FieldMatch::MismatchWithProviderGap => {
                let field = field.into();
                self.differences.push(field.clone());
                self.provider_gaps.push(field);
            }
            FieldMatch::UnknownProvider => self.provider_gaps.push(field.into()),
            FieldMatch::UnknownVehicle => self.vehicle_gaps.push(field.into()),
        }
    }
}

fn compare_text(
    offered: Option<&str>,
    selected: Option<&str>,
    same: fn(&str, &str) -> bool,
) -> FieldMatch {
    match (offered, selected) {
        (None, _) => FieldMatch::UnknownProvider,
        (_, None) => FieldMatch::UnknownVehicle,
        (Some(a), Some(b)) if !same(a, b) => FieldMatch::Mismatch,
        (Some(_), Some(_)) => FieldMatch::Match,
    }
}

fn compare_identifier(offered: Option<&str>, selected: Option<&str>) -> FieldMatch {
    let valid = |value: &&str| valid_text(Some(value), 100);
    compare_text(offered.filter(valid), selected.filter(valid), str::eq)
}

fn check(
    application: &VehicleApplicability,
    scope: &Scope,
    variant: &VehicleVariant,
    build_date: Option<&String>,
) -> Check {
    let mut result = Check::default();
    for (field, offered, selected) in [
        ("make", &application.make, &scope.make),
        ("model", &application.model, &scope.model),
        ("market", &application.market, &scope.market),
    ] {
        result.add(
            field,
            compare_text(
                offered.as_deref().filter(|name| valid_catalog_name(name)),
                Some(selected),
                str::eq_ignore_ascii_case,
            ),
        );
    }
    result.add(
        "type",
        compare_text(
            application.kind.as_deref().filter(|offered| {
                VEHICLE_TYPES
                    .iter()
                    .any(|kind| kind.eq_ignore_ascii_case(offered))
            }),
            Some(&scope.kind),
            str::eq_ignore_ascii_case,
        ),
    );
    result.add(
        "variant.engine",
        compare_identifier(
            application.variant.engine.as_deref(),
            variant.engine.as_deref(),
        ),
    );
    let year = match application.year.filter(|year| MODEL_YEARS.contains(year)) {
        None => FieldMatch::UnknownProvider,
        Some(year) if Some(year) != scope.year.parse().ok() => FieldMatch::Mismatch,
        Some(_) => FieldMatch::Match,
    };
    result.add("year", year);
    for ((field, offered), (_, selected)) in application
        .variant
        .additional_conditions()
        .into_iter()
        .zip(variant.additional_conditions())
    {
        result.add(
            field,
            offered.compare(|offered| {
                compare_identifier(Some(offered), selected.specified().map(String::as_str))
            }),
        );
    }
    result.add(
        "build_period",
        application
            .build_period
            .compare(|period| period.compare(build_date, |date| valid_build_date(date))),
    );
    match &application.variant.production {
        Restriction::Unrestricted => (),
        Restriction::Unknown => result.add("variant.production", FieldMatch::UnknownProvider),
        Restriction::Specified(conditions) if conditions.0.len() > MAX_COLLECTION_ITEMS => {
            result.too_many_production_conditions = true;
        }
        Restriction::Specified(conditions) => {
            let selected = variant.production.specified();
            for (name, condition) in &conditions.0 {
                if !valid_text(Some(name), MAX_PRODUCTION_NAME_BYTES) {
                    result.invalid_production_name = true;
                    continue;
                }
                let actual = selected
                    .and_then(|facts| facts.0.get(name))
                    .and_then(Option::as_ref)
                    .and_then(ProductionValue::exact);
                let outcome = condition
                    .as_ref()
                    .map_or(FieldMatch::UnknownProvider, |condition| {
                        condition.compare(actual)
                    });
                result.add(format!("variant.production.{name}"), outcome);
            }
        }
    }
    result
}

pub fn valid_build_date(date: &str) -> bool {
    let bytes = date.as_bytes();
    if bytes.len() != 10
        || bytes[4] != b'-'
        || bytes[7] != b'-'
        || bytes
            .iter()
            .enumerate()
            .any(|(index, byte)| index != 4 && index != 7 && !byte.is_ascii_digit())
    {
        return false;
    }
    let year = date[..4].parse::<u16>().expect("four ASCII digits");
    let month = date[5..7].parse::<u8>().expect("two ASCII digits");
    let day = date[8..].parse::<u8>().expect("two ASCII digits");
    let days = match month {
        4 | 6 | 9 | 11 => 30,
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        2 if year.is_multiple_of(4) && (!year.is_multiple_of(100) || year.is_multiple_of(400)) => {
            29
        }
        2 => 28,
        _ => 0,
    };
    year > 0 && (1..=days).contains(&day)
}
