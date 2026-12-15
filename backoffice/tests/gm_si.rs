use garageaid_backoffice::{
    Scope,
    procedure::{
        ApplicabilityMatch, Delivery, GapKind, LinkKind, LinkTarget, Provenance, ProviderProcedure,
        RegisteredSource, ReviewCandidate, SourcedText, SupportLink, VehicleApplicability,
        VehicleVariant, intake,
    },
};
use serde::Deserialize;
use serde_json::json;

const CONFIRMED_ENGINE: &str = "GM-FIXTURE-ENGINE-A";

#[derive(Deserialize)]
struct PilotCatalog {
    vehicles: Vec<Scope>,
}

#[derive(Deserialize)]
struct GmSiFixture {
    manual_id: String,
    manual_revision: String,
    manual_citation: String,
    original_manufacturer: String,
    fitment: FixtureFitment,
    prerequisite: FixturePrerequisite,
    procedure: ProviderProcedure,
}

#[derive(Deserialize)]
struct FixtureFitment {
    make: String,
    model: String,
    model_year: u16,
    market: String,
    vehicle_type: String,
    engine_code: Option<String>,
}

#[derive(Deserialize)]
struct FixturePrerequisite {
    reference: String,
    citation: String,
    verified_target: Option<FixtureTarget>,
}

#[derive(Deserialize)]
struct FixtureTarget {
    manual_id: String,
    manual_citation: String,
}

fn fixture() -> GmSiFixture {
    serde_json::from_str(include_str!("fixtures/gm-si.json")).unwrap()
}

fn candidate(fixture: GmSiFixture, confirmed_engine: Option<&str>) -> ReviewCandidate {
    let catalog: PilotCatalog = serde_json::from_str(include_str!("../src/catalog.json")).unwrap();
    let traverse = catalog
        .vehicles
        .iter()
        .find(|scope| scope.id == "traverse")
        .expect("seeded Chevrolet Traverse pilot");

    let mut procedure = fixture.procedure;
    procedure.provenance = Provenance {
        document_id: Some(fixture.manual_id),
        revision: Some(fixture.manual_revision),
        citation: Some(fixture.manual_citation),
        original_oem: Some(fixture.original_manufacturer),
    };
    procedure.applicability = Some(vec![VehicleApplicability {
        make: Some(fixture.fitment.make),
        model: Some(fixture.fitment.model),
        year: Some(fixture.fitment.model_year),
        market: Some(fixture.fitment.market),
        kind: Some(fixture.fitment.vehicle_type),
        variant: VehicleVariant {
            engine: fixture.fitment.engine_code,
            ..VehicleVariant::default()
        },
        ..VehicleApplicability::default()
    }]);
    let prerequisite = fixture.prerequisite;
    procedure.prerequisites = Some(vec![SourcedText {
        text: Some(prerequisite.reference.clone()),
        citation: Some(prerequisite.citation.clone()),
    }]);
    procedure.links = Some(vec![SupportLink {
        kind: Some(LinkKind::Procedure),
        reference: Some(prerequisite.reference),
        citation: Some(prerequisite.citation),
        target: prerequisite.verified_target.map(|target| LinkTarget {
            document_id: Some(target.manual_id),
            citation: Some(target.manual_citation),
        }),
    }]);
    intake(
        Delivery::ApprovedImportFile,
        RegisteredSource {
            source_id: "gm".into(),
            source_revision: 1,
        },
        procedure,
        traverse,
        &VehicleVariant {
            engine: confirmed_engine.map(str::to_owned),
            ..VehicleVariant::default()
        },
        None,
    )
    .unwrap()
}

#[test]
fn gm_si_matches_the_seeded_traverse_and_preserves_prerequisite_evidence() {
    let candidate = candidate(fixture(), Some(CONFIRMED_ENGINE));
    assert_eq!(
        candidate.applicability(),
        ApplicabilityMatch::Matched { index: 0 }
    );
    assert!(candidate.gaps().is_empty(), "{:?}", candidate.gaps());
    let review = serde_json::to_value(&candidate).unwrap();
    assert_eq!(review["vehicle_id"], "traverse");
    assert_eq!(
        review["source"],
        json!({"source_id": "gm", "source_revision": 1})
    );
    let provenance = json!({
        "document_id": "GM-FIXTURE-41",
        "revision": "fixture-r4",
        "citation": "https://example.invalid/gm-si/GM-FIXTURE-41",
        "original_oem": "General Motors",
    });
    let prerequisite = json!({
        "text": "Synthetic prerequisite operation",
        "citation": "https://example.invalid/gm-si/GM-FIXTURE-41#prerequisite",
    });
    let link = json!({
        "kind": "procedure",
        "reference": "Synthetic prerequisite operation",
        "citation": "https://example.invalid/gm-si/GM-FIXTURE-41#prerequisite",
        "target": {
            "document_id": "GM-FIXTURE-06",
            "citation": "https://example.invalid/gm-si/GM-FIXTURE-06",
        },
    });
    let record = candidate.complete_record().unwrap();
    assert_eq!(record.delivery, Delivery::ApprovedImportFile);
    assert_eq!(record.vehicle_id, "traverse");
    assert_eq!(record.source.source_id, "gm");
    assert_eq!(record.source.source_revision, 1);
    assert_eq!(
        record.summary.citation,
        provenance["citation"].as_str().unwrap()
    );
    let fitment = &record.procedure.applicability.as_ref().unwrap()[record.applicability_index];
    assert_eq!(fitment.make.as_deref(), Some("Chevrolet"));
    assert_eq!(fitment.model.as_deref(), Some("Traverse"));
    assert_eq!(fitment.year, Some(2012));
    assert_eq!(fitment.market.as_deref(), Some("United States"));
    assert_eq!(fitment.kind.as_deref(), Some("Car"));
    assert_eq!(fitment.variant.engine.as_deref(), Some(CONFIRMED_ENGINE));
    let completed = serde_json::to_value(record).unwrap();
    for procedure in [&review["procedure"], &completed["procedure"]] {
        assert_eq!(procedure["provenance"], provenance);
        assert_eq!(procedure["prerequisites"], json!([prerequisite]));
        assert_eq!(procedure["links"], json!([link]));
    }
}

#[test]
fn gm_si_reports_unresolved_engine_applicability() {
    let mut missing_provider_engine = fixture();
    missing_provider_engine.fitment.engine_code = None;
    for candidate in [
        candidate(fixture(), None),
        candidate(missing_provider_engine, Some(CONFIRMED_ENGINE)),
    ] {
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Unresolved);
        assert!(candidate.gaps().iter().any(|gap| {
            gap.kind == GapKind::Unresolved && gap.field == "applicability[0].variant.engine"
        }));
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn gm_si_rejects_a_different_confirmed_engine() {
    let candidate = candidate(fixture(), Some("GM-FIXTURE-ENGINE-B"));
    assert_eq!(candidate.applicability(), ApplicabilityMatch::Mismatch);
    assert!(candidate.gaps().iter().any(|gap| {
        gap.kind == GapKind::Mismatch
            && gap.field == "applicability"
            && gap.reason.contains("variant.engine")
    }));
    assert!(candidate.complete_record().is_none());
}

#[test]
fn gm_si_keeps_an_unresolved_link_visible_for_review() {
    let mut document = fixture();
    document.prerequisite.verified_target = None;
    let candidate = candidate(document, Some(CONFIRMED_ENGINE));
    assert_eq!(
        candidate.applicability(),
        ApplicabilityMatch::Matched { index: 0 }
    );
    let review = serde_json::to_value(&candidate).unwrap();
    assert_eq!(
        review["procedure"]["links"],
        json!([{
            "kind": "procedure",
            "reference": "Synthetic prerequisite operation",
            "citation": "https://example.invalid/gm-si/GM-FIXTURE-41#prerequisite",
            "target": null,
        }])
    );
    assert!(review["gaps"].as_array().unwrap().iter().any(|gap| {
        gap["kind"] == "unresolved"
            && gap["field"] == "links[0].target"
            && gap["citation"] == "https://example.invalid/gm-si/GM-FIXTURE-41#prerequisite"
    }));
    assert!(candidate.complete_record().is_none());
}
