use garageaid_backoffice::{
    Scope,
    procedure::{
        ApplicabilityMatch, Delivery, GapKind, Provenance, ProviderProcedure, RegisteredSource,
        ReviewCandidate, VehicleApplicability, VehicleVariant, intake,
    },
};
use serde::Deserialize;
use serde_json::{Value, json};

const FIXTURE: &str = include_str!("fixtures/nissan-techinfo.json");
const CONFIRMED_ENGINE: &str = "TECHINFO-FIXTURE-ENGINE-A";

#[derive(Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "snake_case")]
enum PublicationType {
    ServiceManual,
    TechnicalServiceBulletin,
    ConversationalSearchResult,
}

#[derive(Deserialize)]
struct TechInfoItem {
    publication_type: PublicationType,
    item_id: Option<String>,
    edition: Option<String>,
    item_url: Option<String>,
    original_manufacturer: Option<String>,
    vehicle_coverage: Option<VehicleCoverage>,
    manual_reference: Option<ManualReference>,
    content: Value,
}

#[derive(Deserialize)]
struct VehicleCoverage {
    make: Option<String>,
    model: Option<String>,
    model_year: Option<u16>,
    market: Option<String>,
    vehicle_type: Option<String>,
    engine_code: Option<String>,
}

#[derive(Deserialize)]
struct ManualReference {
    document_id: String,
    citation: String,
}

enum FixtureEvidence {
    Manual(ReviewCandidate),
    Reference(TechInfoItem),
}

fn fixture_item(name: &str) -> Value {
    let mut fixture: Value = serde_json::from_str(FIXTURE).unwrap();
    fixture.as_object_mut().unwrap().remove(name).unwrap()
}

fn map_evidence(item: TechInfoItem, confirmed_engine: Option<&str>) -> FixtureEvidence {
    match item.publication_type {
        PublicationType::ServiceManual => {
            let mut procedure: ProviderProcedure = serde_json::from_value(item.content).unwrap();
            procedure.provenance = Provenance {
                document_id: item.item_id,
                revision: item.edition,
                citation: item.item_url,
                original_oem: item.original_manufacturer,
            };
            procedure.applicability = item.vehicle_coverage.map(|coverage| {
                vec![VehicleApplicability {
                    make: coverage.make,
                    model: coverage.model,
                    year: coverage.model_year,
                    market: coverage.market,
                    kind: coverage.vehicle_type,
                    variant: VehicleVariant {
                        engine: coverage.engine_code,
                        ..VehicleVariant::default()
                    },
                    ..VehicleApplicability::default()
                }]
            });

            let candidate = intake(
                Delivery::ApprovedImportFile,
                RegisteredSource {
                    source_id: "fixture-nissan-techinfo".into(),
                    source_revision: 4,
                },
                procedure,
                &Scope {
                    id: "fixture-infiniti-sedan".into(),
                    year: "2025".into(),
                    make: "INFINITI".into(),
                    model: "Fixture Sedan".into(),
                    market: "United States".into(),
                    kind: "Car".into(),
                    context: vec![],
                },
                &VehicleVariant {
                    engine: confirmed_engine.map(str::to_owned),
                    ..VehicleVariant::default()
                },
                None,
            )
            .unwrap();
            FixtureEvidence::Manual(candidate)
        }
        PublicationType::TechnicalServiceBulletin | PublicationType::ConversationalSearchResult => {
            FixtureEvidence::Reference(item)
        }
    }
}

fn manual_candidate(item: Value, confirmed_engine: Option<&str>) -> ReviewCandidate {
    let evidence = map_evidence(serde_json::from_value(item).unwrap(), confirmed_engine);
    let FixtureEvidence::Manual(candidate) = evidence else {
        panic!("Expected a service manual candidate");
    };
    candidate
}

#[test]
fn techinfo_service_manual_preserves_document_identity_and_exact_fitment() {
    let candidate = manual_candidate(fixture_item("manual"), Some(CONFIRMED_ENGINE));
    assert_eq!(
        candidate.applicability(),
        ApplicabilityMatch::Matched { index: 0 }
    );
    assert!(candidate.gaps().is_empty(), "{:?}", candidate.gaps());

    let provenance = json!({
        "document_id": "TECHINFO-FIXTURE-M17",
        "revision": "fixture-manual-r3",
        "citation": "https://example.invalid/techinfo/manuals/M17",
        "original_oem": "Nissan Motor Company",
    });
    let review = serde_json::to_value(&candidate).unwrap();
    assert_eq!(review["vehicle_id"], "fixture-infiniti-sedan");
    assert_eq!(
        review["source"],
        json!({"source_id": "fixture-nissan-techinfo", "source_revision": 4})
    );
    assert_eq!(review["procedure"]["provenance"], provenance);

    let record = candidate.complete_record().unwrap();
    assert_eq!(record.delivery, Delivery::ApprovedImportFile);
    assert_eq!(record.vehicle_id, "fixture-infiniti-sedan");
    assert_eq!(record.source.source_id, "fixture-nissan-techinfo");
    assert_eq!(record.source.source_revision, 4);
    assert_eq!(record.applicability_index, 0);
    assert_eq!(
        record.summary.citation,
        "https://example.invalid/techinfo/manuals/M17"
    );
    assert_eq!(record.summary.steps, ["Synthetic manual step."]);
    assert_eq!(
        serde_json::to_value(&record.procedure.provenance).unwrap(),
        provenance
    );

    let fitment = &record.procedure.applicability.as_ref().unwrap()[record.applicability_index];
    assert_eq!(fitment.make.as_deref(), Some("INFINITI"));
    assert_eq!(fitment.model.as_deref(), Some("Fixture Sedan"));
    assert_eq!(fitment.year, Some(2025));
    assert_eq!(fitment.market.as_deref(), Some("United States"));
    assert_eq!(fitment.kind.as_deref(), Some("Car"));
    assert_eq!(fitment.variant.engine.as_deref(), Some(CONFIRMED_ENGINE));
}

#[test]
fn techinfo_service_manual_rejects_a_different_confirmed_engine() {
    let candidate = manual_candidate(fixture_item("manual"), Some("TECHINFO-FIXTURE-ENGINE-B"));
    assert_eq!(candidate.applicability(), ApplicabilityMatch::Mismatch);
    assert!(candidate.gaps().iter().any(|gap| {
        gap.kind == GapKind::Mismatch
            && gap.field == "applicability"
            && gap.reason.contains("variant.engine")
    }));
    assert!(candidate.complete_record().is_none());
}

#[test]
fn techinfo_service_manual_reports_missing_engine_evidence() {
    let mut missing_provider_engine = fixture_item("manual");
    assert!(
        missing_provider_engine["vehicle_coverage"]
            .as_object_mut()
            .unwrap()
            .remove("engine_code")
            .is_some()
    );
    for candidate in [
        manual_candidate(fixture_item("manual"), None),
        manual_candidate(missing_provider_engine, Some(CONFIRMED_ENGINE)),
    ] {
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Unresolved);
        assert!(candidate.gaps().iter().any(|gap| {
            gap.kind == GapKind::Unresolved
                && gap.field == "applicability[0].variant.engine"
                && gap.citation.as_deref() == Some("https://example.invalid/techinfo/manuals/M17")
        }));
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn techinfo_keeps_bulletin_and_conversational_result_as_distinct_reference_evidence() {
    for (name, kind, id, revision, citation, step) in [
        (
            "bulletin",
            PublicationType::TechnicalServiceBulletin,
            "TECHINFO-FIXTURE-B82",
            "fixture-bulletin-r1",
            "https://example.invalid/techinfo/bulletins/B82",
            "Synthetic bulletin step.",
        ),
        (
            "search_result",
            PublicationType::ConversationalSearchResult,
            "TECHINFO-FIXTURE-S35",
            "fixture-answer-r1",
            "https://example.invalid/techinfo/answers/S35",
            "Synthetic answer step.",
        ),
    ] {
        let evidence = map_evidence(
            serde_json::from_value(fixture_item(name)).unwrap(),
            Some(CONFIRMED_ENGINE),
        );
        let FixtureEvidence::Reference(reference) = evidence else {
            panic!("{name} entered service manual intake");
        };
        assert_eq!(reference.publication_type, kind);
        assert_eq!(reference.item_id.as_deref(), Some(id));
        assert_eq!(reference.edition.as_deref(), Some(revision));
        assert_eq!(reference.item_url.as_deref(), Some(citation));
        assert_eq!(reference.content["steps"][0]["instruction"]["text"], step);
        let manual = reference.manual_reference.unwrap();
        assert_eq!(manual.document_id, "TECHINFO-FIXTURE-M17");
        assert_eq!(
            manual.citation,
            "https://example.invalid/techinfo/manuals/M17"
        );

        // The synthetic bodies satisfy shared intake when only their type tag changes.
        let mut retagged = fixture_item(name);
        retagged["publication_type"] = json!("service_manual");
        let candidate = manual_candidate(retagged, Some(CONFIRMED_ENGINE));
        assert!(
            candidate.complete_record().is_some(),
            "{:?}",
            candidate.gaps()
        );
    }
}

#[test]
fn techinfo_preserves_reference_content_without_a_procedure_schema() {
    let mut item = fixture_item("search_result");
    let answer = json!("Synthetic plain-language answer with a manual reference.");
    item["content"] = answer.clone();
    let evidence = map_evidence(serde_json::from_value(item).unwrap(), None);
    let FixtureEvidence::Reference(reference) = evidence else {
        panic!("A plain-language answer entered service manual intake");
    };
    assert_eq!(
        reference.publication_type,
        PublicationType::ConversationalSearchResult
    );
    assert_eq!(reference.item_id.as_deref(), Some("TECHINFO-FIXTURE-S35"));
    assert_eq!(
        reference.item_url.as_deref(),
        Some("https://example.invalid/techinfo/answers/S35")
    );
    assert_eq!(reference.content, answer);
    let manual = reference.manual_reference.unwrap();
    assert_eq!(manual.document_id, "TECHINFO-FIXTURE-M17");
    assert_eq!(
        manual.citation,
        "https://example.invalid/techinfo/manuals/M17"
    );
}
