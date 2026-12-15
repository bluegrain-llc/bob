use garageaid_backoffice::{
    Scope,
    procedure::{
        ApplicabilityMatch, CoverageGap, Delivery, GapKind, LinkKind, LinkTarget, Provenance,
        ProviderProcedure, RegisteredSource, ReviewCandidate, SCHEMA_VERSION, SupportLink,
        VehicleApplicability, VehicleVariant, intake,
    },
};
use serde::Deserialize;
use serde_json::{Value, json};

const FIXTURE_JSON: &str = include_str!("fixtures/motor-service-procedures.json");
const VEHICLE_ID: &str = "MOTOR-FIXTURE-V2";
const OTHER_ENGINE_VEHICLE_ID: &str = "MOTOR-FIXTURE-V8";
const OTHER_MARKET_VEHICLE_ID: &str = "MOTOR-FIXTURE-V12";
const ENGINE: &str = "MOTOR-FIXTURE-A";
const OPERATION: &str = "head-gasket";
const SOURCE_ID: &str = "motor-service-procedures";
const DOCUMENT_ID: &str = "MOTOR-FIXTURE-DOC-17";
const TARGET_OPERATION: &str = "timing-cover";
const TARGET_DOCUMENT_ID: &str = "MOTOR-FIXTURE-DOC-42";
const DOCUMENT_URL: &str = "https://example.invalid/motor/DOC-17";
const LINK_CITATION: &str = "https://example.invalid/motor/DOC-17#cross-reference";

#[derive(Deserialize)]
struct MotorFixture {
    vehicles: Vec<FixtureVehicle>,
    service_procedures: Vec<FixtureProcedure>,
}

#[derive(Deserialize)]
struct FixtureVehicle {
    vehicle_id: Option<String>,
    year: Option<u16>,
    make: Option<String>,
    model: Option<String>,
    market: Option<String>,
    #[serde(rename = "type")]
    kind: Option<String>,
    engine: Option<String>,
}

#[derive(Deserialize)]
struct FixtureProcedure {
    vehicle_id: Option<String>,
    operation: Option<String>,
    document_id: Option<String>,
    revision: Option<String>,
    citation: Option<String>,
    original_oem: Option<String>,
    cross_references: Option<Vec<FixtureReference>>,
    procedure: Option<ProviderProcedure>,
}

#[derive(Deserialize)]
struct FixtureReference {
    document_id: Option<String>,
    citation: Option<String>,
}

impl FixtureProcedure {
    fn matches_operation(&self, vehicle_id: &str, operation: &str) -> bool {
        self.vehicle_id.as_deref() == Some(vehicle_id)
            && self.operation.as_deref() == Some(operation)
    }
}

impl FixtureVehicle {
    fn applicability(&self) -> VehicleApplicability {
        VehicleApplicability {
            make: self.make.clone(),
            model: self.model.clone(),
            year: self.year,
            market: self.market.clone(),
            kind: self.kind.clone(),
            variant: VehicleVariant {
                engine: self.engine.clone(),
                ..VehicleVariant::default()
            },
            ..VehicleApplicability::default()
        }
    }
}

fn only_match<T>(mut matches: impl Iterator<Item = T>) -> Result<T, GapKind> {
    let first = matches.next().ok_or(GapKind::Missing)?;
    if matches.next().is_some() {
        return Err(GapKind::Unresolved);
    }
    Ok(first)
}

fn known_key(value: Option<&str>) -> Option<&str> {
    value.filter(|key| !key.trim().is_empty())
}

fn keyed_lookup<T>(
    rows: impl Iterator<Item = T>,
    expected: [&str; 2],
    keys: impl Fn(&T) -> [Option<&str>; 2],
) -> Result<T, GapKind> {
    let (row, complete) = only_match(rows.filter_map(|row| {
        let keys = keys(&row).map(known_key);
        // Only a known difference rules out a partially keyed row.
        if keys
            .iter()
            .zip(expected)
            .any(|(key, expected)| key.is_some_and(|key| key != expected))
        {
            return None;
        }
        let complete = keys.iter().all(Option::is_some);
        Some((row, complete))
    }))?;
    complete.then_some(row).ok_or(GapKind::Unresolved)
}

impl MotorFixture {
    fn adapt(
        mut self,
        delivery: Delivery,
        source: RegisteredSource,
        scope: &Scope,
        variant: &VehicleVariant,
        operation: &str,
    ) -> Result<ReviewCandidate, CoverageGap> {
        let review = |source, procedure| {
            intake(delivery, source, procedure, scope, variant, None).map_err(|error| CoverageGap {
                field: "procedure".into(),
                kind: GapKind::Invalid,
                reason: error.to_string(),
                next_action:
                    "Verify the normalized procedure schema and the registered source revision."
                        .into(),
                citation: None,
            })
        };
        // Use intake's applicability decision before looking up a document. The
        // other fields in this probe are unknown until the vehicle is selected.
        let mut probe: ProviderProcedure =
            serde_json::from_value(json!({"schema_version": SCHEMA_VERSION})).unwrap();
        probe.applicability = Some(
            self.vehicles
                .iter()
                .map(FixtureVehicle::applicability)
                .collect(),
        );
        let selection = review(
            RegisteredSource {
                source_id: source.source_id.clone(),
                source_revision: source.source_revision,
            },
            probe,
        )?;
        let index = match selection.applicability() {
            ApplicabilityMatch::Matched { index } => index,
            ApplicabilityMatch::Mismatch => {
                return Err(CoverageGap {
                    field: "applicability".into(),
                    kind: GapKind::Missing,
                    reason: "MOTOR returned no vehicle for this exact fitment.".into(),
                    next_action: "Verify the provider vehicle and engine identifiers for the selected market.".into(),
                    citation: None,
                });
            }
            ApplicabilityMatch::Unresolved => {
                let gap = selection
                    .gaps()
                    .iter()
                    .find(|gap| {
                        gap.field == "applicability" || gap.field.starts_with("applicability[")
                    })
                    .expect("Unresolved applicability has a coverage gap");
                return Err(CoverageGap {
                    field: gap.field.clone(),
                    kind: if gap.kind == GapKind::Invalid {
                        GapKind::Invalid
                    } else {
                        GapKind::Unresolved
                    },
                    reason: gap.reason.clone(),
                    next_action: gap.next_action.clone(),
                    citation: gap.citation.clone(),
                });
            }
        };
        let vehicle = self.vehicles.swap_remove(index);
        let vehicle_id = known_key(vehicle.vehicle_id.as_deref()).ok_or_else(|| CoverageGap {
            field: "applicability.vehicle_id".into(),
            kind: if vehicle.vehicle_id.is_none() {
                GapKind::Missing
            } else {
                GapKind::Invalid
            },
            reason: "MOTOR returned no usable identifier for this vehicle.".into(),
            next_action: "Obtain the provider vehicle identifier before looking up procedures."
                .into(),
            citation: None,
        })?;
        if self
            .vehicles
            .iter()
            .any(|other| other.vehicle_id.as_deref() == Some(vehicle_id))
        {
            return Err(CoverageGap {
                field: "applicability".into(),
                kind: GapKind::Unresolved,
                reason: "MOTOR returned the same vehicle identifier for multiple rows.".into(),
                next_action: "Confirm which fitment the provider vehicle identifier represents."
                    .into(),
                citation: None,
            });
        }

        let (document_index, _) = keyed_lookup(
            self.service_procedures.iter().enumerate(),
            [vehicle_id, operation],
            |(_, row)| [row.vehicle_id.as_deref(), row.operation.as_deref()],
        )
        .map_err(|kind| CoverageGap {
            field: "operation".into(),
            reason: match kind {
                GapKind::Missing => {
                    format!("MOTOR returned no {operation} procedure for vehicle {vehicle_id}.")
                }
                _ => format!(
                    "MOTOR could not confirm a unique {operation} procedure for vehicle {vehicle_id}."
                ),
            },
            kind,
            next_action: "Verify the operation and document for the exact provider vehicle.".into(),
            citation: None,
        })?;
        let document = self.service_procedures.swap_remove(document_index);
        let mut procedure = document.procedure.ok_or_else(|| CoverageGap {
            field: "procedure".into(),
            kind: GapKind::Missing,
            reason: format!(
                "MOTOR listed {} without procedure details.",
                document.document_id.as_deref().unwrap_or(operation)
            ),
            next_action: "Obtain the procedure details for this document and revision.".into(),
            citation: document.citation.clone(),
        })?;
        // The lookup records supply applicability, operation and provenance.
        let Provenance {
            document_id,
            revision,
            citation,
            original_oem,
        } = &procedure.provenance;
        for (field, supplied) in [
            ("procedure.applicability", procedure.applicability.is_some()),
            ("procedure.operation", procedure.operation.is_some()),
            ("procedure.provenance.document_id", document_id.is_some()),
            ("procedure.provenance.revision", revision.is_some()),
            ("procedure.provenance.citation", citation.is_some()),
            ("procedure.provenance.original_oem", original_oem.is_some()),
        ] {
            if supplied {
                return Err(CoverageGap {
                    field: field.into(),
                    kind: GapKind::Invalid,
                    reason: format!(
                        "The MOTOR procedure details supplied {field}, which belongs to the lookup records."
                    ),
                    next_action:
                        "Verify the detail and lookup records against the source before importing."
                            .into(),
                    citation: document.citation.clone(),
                });
            }
        }
        procedure.operation = document.operation;
        let references = document.cross_references.ok_or_else(|| CoverageGap {
            field: "cross_references".into(),
            kind: GapKind::Missing,
            reason: "The MOTOR document listing did not include its cross-reference list.".into(),
            next_action: "Obtain the cross-reference list or confirm that the document has none."
                .into(),
            citation: document.citation.clone(),
        })?;
        procedure
            .links
            .get_or_insert_with(Vec::new)
            .extend(references.into_iter().map(|reference| SupportLink {
                kind: Some(LinkKind::Procedure),
                reference: reference.document_id,
                citation: reference.citation,
                target: None,
            }));
        let resolve_target = |reference: Option<&str>| {
            let reference = known_key(reference)?;
            // A self-reference cannot resolve to another row with the same ID.
            if document.document_id.as_deref() == Some(reference) {
                return None;
            }
            keyed_lookup(
                self.service_procedures.iter(),
                [vehicle_id, reference],
                |target| [target.vehicle_id.as_deref(), target.document_id.as_deref()],
            )
            .ok()
            .map(|target| LinkTarget {
                document_id: target.document_id.clone(),
                citation: target.citation.clone(),
            })
        };
        let step_links = procedure
            .steps
            .iter_mut()
            .flatten()
            .flat_map(|step| step.links.iter_mut().flatten());
        for link in procedure.links.iter_mut().flatten().chain(step_links) {
            if matches!(link.kind, Some(LinkKind::Procedure)) {
                link.target = resolve_target(link.reference.as_deref());
            }
        }
        procedure.provenance = Provenance {
            document_id: document.document_id,
            revision: document.revision,
            citation: document.citation,
            original_oem: document.original_oem,
        };
        procedure.applicability = Some(vec![vehicle.applicability()]);
        review(source, procedure)
    }
}

fn fixture() -> MotorFixture {
    serde_json::from_str(FIXTURE_JSON).unwrap()
}

fn fixture_json() -> Value {
    serde_json::from_str(FIXTURE_JSON).unwrap()
}

fn fixture_vehicle_json_mut<'a>(fixture: &'a mut Value, vehicle_id: &str) -> &'a mut Value {
    fixture["vehicles"]
        .as_array_mut()
        .unwrap()
        .iter_mut()
        .find(|row| row["vehicle_id"] == vehicle_id)
        .unwrap()
}

fn fixture_procedure_json_mut<'a>(
    fixture: &'a mut Value,
    vehicle_id: &str,
    operation: &str,
) -> &'a mut Value {
    fixture["service_procedures"]
        .as_array_mut()
        .unwrap()
        .iter_mut()
        .find(|row| row["vehicle_id"] == vehicle_id && row["operation"] == operation)
        .unwrap()
}

fn vehicle_mut<'a>(fixture: &'a mut MotorFixture, vehicle_id: &str) -> &'a mut FixtureVehicle {
    fixture
        .vehicles
        .iter_mut()
        .find(|vehicle| vehicle.vehicle_id.as_deref() == Some(vehicle_id))
        .unwrap()
}

fn procedure_mut<'a>(fixture: &'a mut MotorFixture, operation: &str) -> &'a mut FixtureProcedure {
    fixture
        .service_procedures
        .iter_mut()
        .find(|document| document.matches_operation(VEHICLE_ID, operation))
        .unwrap()
}

fn set_field(row: &mut Value, field: &str, value: Option<Value>) {
    let row = row.as_object_mut().unwrap();
    if let Some(value) = value {
        row.insert(field.into(), value);
    } else {
        row.remove(field);
    }
}

fn scope() -> Scope {
    Scope {
        id: "motor-fixture-sedan".into(),
        year: "2025".into(),
        make: "Fixture Motors".into(),
        model: "Sedan".into(),
        market: "Canada".into(),
        kind: "Car".into(),
        context: vec![],
    }
}

fn adapt(
    fixture: MotorFixture,
    delivery: Delivery,
    scope: &Scope,
    engine: Option<&str>,
    operation: &str,
) -> Result<ReviewCandidate, CoverageGap> {
    fixture.adapt(
        delivery,
        RegisteredSource {
            source_id: SOURCE_ID.into(),
            source_revision: 7,
        },
        scope,
        &VehicleVariant {
            engine: engine.map(str::to_owned),
            ..VehicleVariant::default()
        },
        operation,
    )
}

#[test]
fn motor_selects_exact_vehicle_and_operation_and_preserves_provenance() {
    for delivery in [
        Delivery::AuthorizedApiResponse,
        Delivery::ApprovedImportFile,
    ] {
        let candidate = adapt(fixture(), delivery, &scope(), Some(ENGINE), OPERATION).unwrap();
        assert_eq!(
            candidate.applicability(),
            ApplicabilityMatch::Matched { index: 0 }
        );
        assert!(candidate.gaps().is_empty(), "{:?}", candidate.gaps());

        let complete = candidate.complete_record().unwrap();
        assert_eq!(complete.delivery, delivery);
        assert_eq!(complete.vehicle_id, "motor-fixture-sedan");
        assert_eq!(complete.applicability_index, 0);
        assert_eq!(complete.source.source_id, SOURCE_ID);
        assert_eq!(complete.source.source_revision, 7);
        assert_eq!(complete.summary.steps, ["Synthetic MOTOR step."]);
        assert_eq!(complete.summary.citation, DOCUMENT_URL);
        assert_eq!(complete.procedure.operation.as_deref(), Some(OPERATION));
        assert_eq!(
            serde_json::to_value(&complete.procedure.provenance).unwrap(),
            json!({
                "document_id": DOCUMENT_ID,
                "revision": "fixture-r3",
                "citation": DOCUMENT_URL,
                "original_oem": "Fictional Engineering Works"
            })
        );

        let fitment = &complete.procedure.applicability.as_ref().unwrap()[0];
        assert_eq!(fitment.make.as_deref(), Some("Fixture Motors"));
        assert_eq!(fitment.model.as_deref(), Some("Sedan"));
        assert_eq!(fitment.year, Some(2025));
        assert_eq!(fitment.market.as_deref(), Some("Canada"));
        assert_eq!(fitment.kind.as_deref(), Some("Car"));
        assert_eq!(fitment.variant.engine.as_deref(), Some(ENGINE));

        let [link] = complete.procedure.links.as_deref().unwrap() else {
            panic!("Expected one procedure cross-reference");
        };
        assert!(matches!(link.kind, Some(LinkKind::Procedure)));
        assert_eq!(link.reference.as_deref(), Some(TARGET_DOCUMENT_ID));
        assert_eq!(link.citation.as_deref(), Some(LINK_CITATION));
        let target = link.target.as_ref().unwrap();
        assert_eq!(target.document_id.as_deref(), Some(TARGET_DOCUMENT_ID));
        assert_eq!(
            target.citation.as_deref(),
            Some("https://example.invalid/motor/DOC-42")
        );
    }
}

#[test]
fn motor_does_not_resolve_a_missing_or_ambiguous_cross_reference() {
    let mut target_missing = fixture();
    let target = only_match(
        target_missing
            .service_procedures
            .extract_if(.., |document| {
                document.matches_operation(VEHICLE_ID, TARGET_OPERATION)
            }),
    )
    .unwrap();
    let mut target_ambiguous = fixture();
    target_ambiguous.service_procedures.push(target);

    let mut target_collides_with_source = fixture();
    procedure_mut(&mut target_collides_with_source, OPERATION)
        .cross_references
        .as_mut()
        .unwrap()
        .iter_mut()
        .find(|reference| reference.document_id.as_deref() == Some(TARGET_DOCUMENT_ID))
        .unwrap()
        .document_id = Some(DOCUMENT_ID.into());
    procedure_mut(&mut target_collides_with_source, TARGET_OPERATION).document_id =
        Some(DOCUMENT_ID.into());

    for (fixture, reference_id) in [
        (target_missing, TARGET_DOCUMENT_ID),
        (target_ambiguous, TARGET_DOCUMENT_ID),
        (target_collides_with_source, DOCUMENT_ID),
    ] {
        let candidate = adapt(
            fixture,
            Delivery::AuthorizedApiResponse,
            &scope(),
            Some(ENGINE),
            OPERATION,
        )
        .unwrap();
        assert_eq!(
            candidate.applicability(),
            ApplicabilityMatch::Matched { index: 0 }
        );
        let [link] = candidate.procedure().links.as_deref().unwrap() else {
            panic!("The source cross-reference should be retained");
        };
        assert_eq!(link.reference.as_deref(), Some(reference_id));
        assert_eq!(link.citation.as_deref(), Some(LINK_CITATION));
        assert!(link.target.is_none());

        let [gap] = candidate.gaps() else {
            panic!("Expected one unresolved cross-reference gap");
        };
        assert_eq!(gap.kind, GapKind::Unresolved);
        assert_eq!(gap.field, "links[0].target");
        assert_eq!(gap.citation.as_deref(), Some(LINK_CITATION));
        assert_eq!(
            gap.next_action,
            "Resolve the reference to the target document and its citation."
        );
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn motor_requires_lookup_cross_reference_coverage_with_detail_links() {
    for lookup_references in [None, Some(Value::Null)] {
        for detail_links in [
            Some(json!([])),
            None,
            Some(json!([procedure_link(
                TARGET_DOCUMENT_ID,
                DETAIL_LINK_CITATION
            )])),
        ] {
            let mut fixture = fixture_json();
            let document = fixture_procedure_json_mut(&mut fixture, VEHICLE_ID, OPERATION);
            set_field(document, "cross_references", lookup_references.clone());
            set_field(&mut document["procedure"], "links", detail_links);
            let gap = adapt(
                serde_json::from_value(fixture).unwrap(),
                Delivery::AuthorizedApiResponse,
                &scope(),
                Some(ENGINE),
                OPERATION,
            )
            .expect_err("Detail links cannot establish the listing's cross-reference coverage");
            assert_eq!(gap.field, "cross_references");
            assert_eq!(gap.kind, GapKind::Missing);
            assert_eq!(gap.citation.as_deref(), Some(DOCUMENT_URL));
            assert_eq!(
                gap.next_action,
                "Obtain the cross-reference list or confirm that the document has none."
            );
        }
    }
}

#[test]
fn motor_accepts_explicitly_empty_lookup_cross_references() {
    for with_detail_links in [false, true] {
        let mut fixture = fixture();
        let document = procedure_mut(&mut fixture, OPERATION);
        document.cross_references = Some(vec![]);
        if with_detail_links {
            let procedure = document.procedure.as_mut().unwrap();
            procedure.links = Some(vec![procedure_link(
                TARGET_DOCUMENT_ID,
                DETAIL_LINK_CITATION,
            )]);
            let [step] = procedure.steps.as_deref_mut().unwrap() else {
                panic!("Expected the fixture step");
            };
            step.links = Some(vec![procedure_link(TARGET_DOCUMENT_ID, STEP_LINK_CITATION)]);
        }
        let candidate = adapt(
            fixture,
            Delivery::AuthorizedApiResponse,
            &scope(),
            Some(ENGINE),
            OPERATION,
        )
        .unwrap();
        let complete = candidate.complete_record().unwrap();
        let detail_links = complete.procedure.links.as_deref().unwrap();
        let [step] = complete.procedure.steps.as_deref().unwrap() else {
            panic!("Expected the fixture step");
        };
        let step_links = step.links.as_deref().unwrap();
        if with_detail_links {
            let ([detail_link], [step_link]) = (detail_links, step_links) else {
                panic!("Expected one detail link and one step link");
            };
            for (link, citation) in [
                (detail_link, DETAIL_LINK_CITATION),
                (step_link, STEP_LINK_CITATION),
            ] {
                assert_eq!(link.reference.as_deref(), Some(TARGET_DOCUMENT_ID));
                assert_eq!(link.citation.as_deref(), Some(citation));
                let target = link.target.as_ref().unwrap();
                assert_eq!(target.document_id.as_deref(), Some(TARGET_DOCUMENT_ID));
                assert_eq!(
                    target.citation.as_deref(),
                    Some("https://example.invalid/motor/DOC-42")
                );
            }
        } else {
            assert!(detail_links.is_empty() && step_links.is_empty());
        }
    }
}

#[test]
fn motor_retains_a_cited_cross_reference_without_a_usable_id() {
    for id in [None, Some(Value::Null), Some(json!("")), Some(json!(" \t"))] {
        let expected_id = id.as_ref().and_then(Value::as_str);
        let mut fixture = fixture_json();
        let document = fixture_procedure_json_mut(&mut fixture, VEHICLE_ID, OPERATION);
        let reference = document["cross_references"]
            .as_array_mut()
            .unwrap()
            .iter_mut()
            .find(|row| row["document_id"] == TARGET_DOCUMENT_ID)
            .unwrap();
        set_field(reference, "document_id", id.clone());

        let candidate = adapt(
            serde_json::from_value(fixture).unwrap(),
            Delivery::AuthorizedApiResponse,
            &scope(),
            Some(ENGINE),
            OPERATION,
        )
        .unwrap();
        let [link] = candidate.procedure().links.as_deref().unwrap() else {
            panic!("Expected the cited cross-reference to be retained");
        };
        assert_eq!(link.reference.as_deref(), expected_id);
        assert_eq!(link.citation.as_deref(), Some(LINK_CITATION));
        assert!(link.target.is_none());
        let [reference_gap, target_gap] = candidate.gaps() else {
            panic!("Expected gaps for both the reference and the target");
        };
        assert_eq!(reference_gap.field, "links[0].reference");
        assert_eq!(reference_gap.kind, GapKind::Missing);
        assert_eq!(target_gap.field, "links[0].target");
        assert_eq!(target_gap.kind, GapKind::Unresolved);
        for gap in [reference_gap, target_gap] {
            assert_eq!(gap.citation.as_deref(), Some(LINK_CITATION));
            assert!(!gap.next_action.is_empty());
        }
        assert!(candidate.complete_record().is_none());
    }
}

const DETAIL_LINK_CITATION: &str = "https://example.invalid/motor/DOC-17#detail-link";
const STEP_LINK_CITATION: &str = "https://example.invalid/motor/DOC-17#step-link";

fn procedure_link(reference: &str, citation: &str) -> SupportLink {
    SupportLink {
        kind: Some(LinkKind::Procedure),
        reference: Some(reference.into()),
        citation: Some(citation.into()),
        target: Some(LinkTarget {
            document_id: Some("unverified-document".into()),
            citation: Some("https://example.invalid/motor/unverified-document".into()),
        }),
    }
}

#[test]
fn motor_resolves_document_and_step_procedure_links_and_preserves_diagrams() {
    let mut fixture = fixture();
    let procedure = procedure_mut(&mut fixture, OPERATION)
        .procedure
        .as_mut()
        .unwrap();
    const DIAGRAM_CITATION: &str = "https://example.invalid/motor/DOC-17#step-diagram";
    const DIAGRAM_TARGET: &str = "https://example.invalid/motor/diagram-1";
    procedure.links = Some(vec![procedure_link(
        TARGET_DOCUMENT_ID,
        DETAIL_LINK_CITATION,
    )]);
    let [step] = procedure.steps.as_deref_mut().unwrap() else {
        panic!("Expected the fixture step");
    };
    step.links = Some(vec![
        procedure_link(TARGET_DOCUMENT_ID, STEP_LINK_CITATION),
        SupportLink {
            kind: Some(LinkKind::Diagram),
            reference: Some("fixture-diagram".into()),
            citation: Some(DIAGRAM_CITATION.into()),
            target: Some(LinkTarget {
                document_id: Some("fixture-diagram".into()),
                citation: Some(DIAGRAM_TARGET.into()),
            }),
        },
    ]);

    let candidate = adapt(
        fixture,
        Delivery::AuthorizedApiResponse,
        &scope(),
        Some(ENGINE),
        OPERATION,
    )
    .unwrap();
    let complete = candidate.complete_record().unwrap();
    let [detail_link, source_reference] = complete.procedure.links.as_deref().unwrap() else {
        panic!("Expected both document-level link occurrences");
    };
    let [step] = complete.procedure.steps.as_deref().unwrap() else {
        panic!("Expected the fixture step");
    };
    assert_eq!(step.id.as_deref(), Some("fixture-step"));
    let [step_link, diagram] = step.links.as_deref().unwrap() else {
        panic!("Expected the procedure and diagram step links");
    };
    for (link, occurrence) in [
        (detail_link, DETAIL_LINK_CITATION),
        (source_reference, LINK_CITATION),
        (step_link, STEP_LINK_CITATION),
    ] {
        assert!(matches!(link.kind, Some(LinkKind::Procedure)));
        assert_eq!(link.reference.as_deref(), Some(TARGET_DOCUMENT_ID));
        assert_eq!(link.citation.as_deref(), Some(occurrence));
        let target = link.target.as_ref().unwrap();
        assert_eq!(target.document_id.as_deref(), Some(TARGET_DOCUMENT_ID));
        assert_eq!(
            target.citation.as_deref(),
            Some("https://example.invalid/motor/DOC-42")
        );
    }
    assert!(matches!(diagram.kind, Some(LinkKind::Diagram)));
    assert_eq!(diagram.reference.as_deref(), Some("fixture-diagram"));
    assert_eq!(diagram.citation.as_deref(), Some(DIAGRAM_CITATION));
    let target = diagram.target.as_ref().unwrap();
    assert_eq!(target.document_id.as_deref(), Some("fixture-diagram"));
    assert_eq!(target.citation.as_deref(), Some(DIAGRAM_TARGET));
}

#[test]
fn motor_leaves_step_links_unresolved_when_target_is_absent_or_for_another_vehicle() {
    for reference in ["MOTOR-FIXTURE-DOC-404", "MOTOR-FIXTURE-DOC-80"] {
        let mut fixture = fixture();
        let procedure = procedure_mut(&mut fixture, OPERATION)
            .procedure
            .as_mut()
            .unwrap();
        let [step] = procedure.steps.as_deref_mut().unwrap() else {
            panic!("Expected the fixture step");
        };
        let mut link = procedure_link(reference, STEP_LINK_CITATION);
        link.target.as_mut().unwrap().document_id = Some(reference.into());
        step.links = Some(vec![link]);

        let candidate = adapt(
            fixture,
            Delivery::AuthorizedApiResponse,
            &scope(),
            Some(ENGINE),
            OPERATION,
        )
        .unwrap();
        let [step] = candidate.procedure().steps.as_deref().unwrap() else {
            panic!("Expected the fixture step");
        };
        assert_eq!(step.id.as_deref(), Some("fixture-step"));
        let [link] = step.links.as_deref().unwrap() else {
            panic!("Expected one unresolved step link");
        };
        assert_eq!(link.reference.as_deref(), Some(reference));
        assert_eq!(link.citation.as_deref(), Some(STEP_LINK_CITATION));
        assert!(link.target.is_none());
        let [gap] = candidate.gaps() else {
            panic!("Expected one unresolved step link gap");
        };
        assert_eq!(gap.kind, GapKind::Unresolved);
        assert_eq!(gap.field, "steps[0].links[0].target");
        assert_eq!(gap.citation.as_deref(), Some(STEP_LINK_CITATION));
        assert!(!gap.next_action.is_empty());
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn motor_leaves_missing_document_identity_as_an_intake_gap() {
    let mut fixture = fixture();
    procedure_mut(&mut fixture, OPERATION).document_id = None;
    let candidate = adapt(
        fixture,
        Delivery::AuthorizedApiResponse,
        &scope(),
        Some(ENGINE),
        OPERATION,
    )
    .unwrap();
    let [gap] = candidate.gaps() else {
        panic!("Expected one missing document identity gap");
    };
    assert_eq!(gap.kind, GapKind::Missing);
    assert_eq!(gap.field, "provenance.document_id");
    assert!(candidate.complete_record().is_none());
}

#[test]
fn motor_reports_an_operation_missing_for_the_selected_vehicle() {
    let mut fixture = fixture();
    fixture
        .service_procedures
        .retain(|document| !document.matches_operation(VEHICLE_ID, OPERATION));
    let gap = adapt(
        fixture,
        Delivery::AuthorizedApiResponse,
        &scope(),
        Some(ENGINE),
        OPERATION,
    )
    .unwrap_err();
    assert_eq!(gap.kind, GapKind::Missing);
    assert_eq!(gap.field, "operation");
    assert_eq!(
        gap.reason,
        "MOTOR returned no head-gasket procedure for vehicle MOTOR-FIXTURE-V2."
    );
    assert_eq!(
        gap.next_action,
        "Verify the operation and document for the exact provider vehicle."
    );
}

#[test]
fn motor_rejects_lookup_fields_in_the_procedure_details() {
    for (field, supplied) in [
        (
            "applicability",
            json!([{"variant": {"engine": "MOTOR-FIXTURE-B"}}]),
        ),
        ("operation", json!("timing-cover")),
        (
            "provenance.document_id",
            json!("MOTOR-FIXTURE-WRONG-DOCUMENT"),
        ),
        ("provenance.revision", json!("wrong-revision")),
        (
            "provenance.citation",
            json!("https://example.invalid/motor/wrong-citation"),
        ),
        ("provenance.original_oem", json!("Other Engineering Works")),
    ] {
        let mut fixture = fixture_json();
        let body =
            &mut fixture_procedure_json_mut(&mut fixture, VEHICLE_ID, OPERATION)["procedure"];
        if let Some((parent, child)) = field.split_once('.') {
            body[parent] = json!({(child): supplied});
        } else {
            body[field] = supplied;
        }

        let gap = adapt(
            serde_json::from_value(fixture).unwrap(),
            Delivery::AuthorizedApiResponse,
            &scope(),
            Some(ENGINE),
            OPERATION,
        )
        .unwrap_err();
        assert_eq!(gap.field, format!("procedure.{field}"));
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(DOCUMENT_URL));
        assert_eq!(
            gap.next_action,
            "Verify the detail and lookup records against the source before importing."
        );
    }
}

fn unknown_key_values() -> [Option<Value>; 4] {
    [None, Some(Value::Null), Some(json!("")), Some(json!(" \t"))]
}

#[test]
fn motor_requires_one_fully_keyed_operation_result() {
    for (key, competitor, excluded) in [
        (
            "vehicle_id",
            (OTHER_ENGINE_VEHICLE_ID, OPERATION),
            (OTHER_ENGINE_VEHICLE_ID, TARGET_OPERATION),
        ),
        (
            "operation",
            (VEHICLE_ID, TARGET_OPERATION),
            (OTHER_ENGINE_VEHICLE_ID, OPERATION),
        ),
    ] {
        for unknown in unknown_key_values() {
            for ((vehicle_id, operation), unresolved) in [
                (competitor, true),
                ((VEHICLE_ID, OPERATION), true),
                (excluded, false),
            ] {
                let mut fixture = fixture_json();
                let row = fixture_procedure_json_mut(&mut fixture, vehicle_id, operation);
                set_field(row, key, unknown.clone());
                if !unresolved {
                    // Keep this operation decoy outside the separate reference lookup.
                    row["document_id"] = json!("MOTOR-FIXTURE-EXCLUDED-DOCUMENT");
                }
                let result = adapt(
                    serde_json::from_value(fixture).unwrap(),
                    Delivery::AuthorizedApiResponse,
                    &scope(),
                    Some(ENGINE),
                    OPERATION,
                );
                if unresolved {
                    let gap = result.unwrap_err();
                    assert_eq!(gap.kind, GapKind::Unresolved);
                    assert_eq!(gap.field, "operation");
                    assert_eq!(
                        gap.next_action,
                        "Verify the operation and document for the exact provider vehicle."
                    );
                } else {
                    let candidate = result.unwrap();
                    let complete = candidate.complete_record().unwrap();
                    assert_eq!(
                        complete.procedure.provenance.document_id.as_deref(),
                        Some(DOCUMENT_ID)
                    );
                }
            }
        }
    }
}

#[test]
fn motor_requires_one_fully_keyed_cross_reference_target() {
    for key in ["vehicle_id", "document_id"] {
        for unknown in unknown_key_values() {
            for (vehicle_id, unresolved) in [
                (OTHER_ENGINE_VEHICLE_ID, true),
                (VEHICLE_ID, true),
                (OTHER_ENGINE_VEHICLE_ID, false),
            ] {
                let mut fixture = fixture_json();
                let row = fixture_procedure_json_mut(&mut fixture, vehicle_id, TARGET_OPERATION);
                set_field(row, key, unknown.clone());
                if unresolved && key == "document_id" {
                    row["vehicle_id"] = json!(VEHICLE_ID);
                } else if !unresolved && key == "vehicle_id" {
                    row["document_id"] = json!("MOTOR-FIXTURE-EXCLUDED-DOCUMENT");
                }

                let candidate = adapt(
                    serde_json::from_value(fixture).unwrap(),
                    Delivery::AuthorizedApiResponse,
                    &scope(),
                    Some(ENGINE),
                    OPERATION,
                )
                .unwrap();
                let [link] = candidate.procedure().links.as_deref().unwrap() else {
                    panic!("Expected the source cross-reference to be retained");
                };
                assert_eq!(link.reference.as_deref(), Some(TARGET_DOCUMENT_ID));
                assert_eq!(link.citation.as_deref(), Some(LINK_CITATION));
                if unresolved {
                    assert!(link.target.is_none());
                    let [gap] = candidate.gaps() else {
                        panic!("Expected one unresolved cross-reference gap");
                    };
                    assert_eq!(gap.kind, GapKind::Unresolved);
                    assert_eq!(gap.field, "links[0].target");
                    assert_eq!(gap.citation.as_deref(), Some(LINK_CITATION));
                    assert_eq!(
                        gap.next_action,
                        "Resolve the reference to the target document and its citation."
                    );
                    assert!(candidate.complete_record().is_none());
                } else {
                    let target = link.target.as_ref().unwrap();
                    assert_eq!(target.document_id.as_deref(), Some(TARGET_DOCUMENT_ID));
                    assert_eq!(
                        target.citation.as_deref(),
                        Some("https://example.invalid/motor/DOC-42")
                    );
                    assert!(candidate.complete_record().is_some());
                }
            }
        }
    }
}

#[test]
fn motor_reports_a_listed_procedure_without_details() {
    let gap = adapt(
        fixture(),
        Delivery::AuthorizedApiResponse,
        &scope(),
        Some("MOTOR-FIXTURE-B"),
        OPERATION,
    )
    .unwrap_err();
    assert_eq!(gap.kind, GapKind::Missing);
    assert_eq!(gap.field, "procedure");
    assert_eq!(
        gap.reason,
        "MOTOR listed MOTOR-FIXTURE-DOC-80 without procedure details."
    );
    assert_eq!(
        gap.citation.as_deref(),
        Some("https://example.invalid/motor/DOC-80")
    );
    assert_eq!(
        gap.next_action,
        "Obtain the procedure details for this document and revision."
    );
}

#[test]
fn motor_requires_an_independently_confirmed_exact_fitment() {
    for (engine, kind) in [
        (None, GapKind::Unresolved),
        (Some(" \t"), GapKind::Unresolved),
        (Some("MOTOR-FIXTURE-C"), GapKind::Missing),
    ] {
        let mut scope = scope();
        scope.context.push(ENGINE.into());
        let gap = adapt(
            fixture(),
            Delivery::ApprovedImportFile,
            &scope,
            engine,
            OPERATION,
        )
        .unwrap_err();
        assert_eq!(gap.kind, kind);
        assert_eq!(gap.field, "applicability");
        assert!(!gap.next_action.is_empty());
    }
}

#[test]
fn motor_reports_ambiguous_vehicle_and_operation_results() {
    let mut duplicate_vehicle = fixture();
    let mut duplicate = only_match(
        fixture()
            .vehicles
            .into_iter()
            .filter(|vehicle| vehicle.vehicle_id.as_deref() == Some(VEHICLE_ID)),
    )
    .unwrap();
    duplicate.vehicle_id = Some("MOTOR-FIXTURE-V2-SECOND".into());
    duplicate_vehicle.vehicles.push(duplicate);
    let mut reused_vehicle_id = fixture();
    vehicle_mut(&mut reused_vehicle_id, OTHER_ENGINE_VEHICLE_ID).vehicle_id =
        Some(VEHICLE_ID.into());

    let mut duplicate_operation = fixture();
    let duplicate = only_match(
        fixture()
            .service_procedures
            .into_iter()
            .filter(|document| document.matches_operation(VEHICLE_ID, OPERATION)),
    )
    .unwrap();
    duplicate_operation.service_procedures.push(duplicate);

    for (fixture, field) in [
        (duplicate_vehicle, "applicability"),
        (reused_vehicle_id, "applicability"),
        (duplicate_operation, "operation"),
    ] {
        let gap = adapt(
            fixture,
            Delivery::AuthorizedApiResponse,
            &scope(),
            Some(ENGINE),
            OPERATION,
        )
        .unwrap_err();
        assert_eq!(gap.kind, GapKind::Unresolved);
        assert_eq!(gap.field, field);
        assert!(!gap.next_action.is_empty());
    }
}

#[test]
fn motor_rules_out_known_differences_on_each_fitment_axis() {
    for (field, mismatch) in [
        ("year", json!(2024)),
        ("make", json!("Other Motors")),
        ("model", json!("Hatchback")),
        ("market", json!("US")),
        ("type", json!("Light truck")),
        ("engine", json!("b".repeat(100))),
    ] {
        let unknown_other = if field == "engine" {
            "market"
        } else {
            "engine"
        };
        for unknown in [None, Some(unknown_other)] {
            let mut fixture = fixture_json();
            let row = fixture_vehicle_json_mut(&mut fixture, OTHER_MARKET_VEHICLE_ID);
            row["market"] = json!("Canada");
            set_field(row, field, Some(mismatch.clone()));
            if let Some(unknown) = unknown {
                set_field(row, unknown, None);
            }

            let candidate = adapt(
                serde_json::from_value(fixture).unwrap(),
                Delivery::AuthorizedApiResponse,
                &scope(),
                Some(ENGINE),
                OPERATION,
            )
            .unwrap_or_else(|gap| {
                panic!("Known difference on {field}, unknown axis {unknown:?}: {gap:?}")
            });
            assert!(candidate.complete_record().is_some(), "{field}");
        }
    }
}

#[test]
fn motor_keeps_unknown_fitment_axes_as_potential_overlaps() {
    for (field, invalid) in [
        ("year", json!(0)),
        ("make", json!(" ")),
        ("model", json!(" ")),
        ("market", json!("")),
        ("type", json!("Unknown type")),
        ("engine", json!("a".repeat(101))),
        ("engine", json!(" \t")),
    ] {
        for unknown in [None, Some(Value::Null), Some(invalid)] {
            let mut fixture = fixture_json();
            let row = fixture_vehicle_json_mut(&mut fixture, OTHER_MARKET_VEHICLE_ID);
            row["market"] = json!("Canada");
            set_field(row, field, unknown);

            let gap = adapt(
                serde_json::from_value(fixture).unwrap(),
                Delivery::AuthorizedApiResponse,
                &scope(),
                Some(ENGINE),
                OPERATION,
            )
            .unwrap_err();
            assert_eq!(gap.kind, GapKind::Unresolved, "{field}");
            assert_eq!(gap.field, "applicability");
            assert_eq!(
                gap.next_action,
                "Resolve the overlapping provider variants before selecting the procedure."
            );
        }
    }
}

#[test]
fn motor_requires_confirmed_fitment_even_when_only_one_row_is_possible() {
    let mut fixture = fixture();
    vehicle_mut(&mut fixture, VEHICLE_ID).engine = None;
    let gap = adapt(
        fixture,
        Delivery::AuthorizedApiResponse,
        &scope(),
        Some(ENGINE),
        OPERATION,
    )
    .unwrap_err();
    assert_eq!(gap.kind, GapKind::Unresolved);
    assert!(gap.field.ends_with(".variant.engine"), "{gap:?}");
    assert_eq!(
        gap.next_action,
        "Verify the condition against the provider document."
    );
}

#[test]
fn motor_preserves_intake_applicability_limit_gap() {
    let mut fixture = fixture_json();
    let row = fixture_vehicle_json_mut(&mut fixture, VEHICLE_ID).clone();
    fixture["vehicles"] = json!(vec![row; 129]);
    let gap = adapt(
        serde_json::from_value(fixture).unwrap(),
        Delivery::AuthorizedApiResponse,
        &scope(),
        Some(ENGINE),
        OPERATION,
    )
    .unwrap_err();
    assert_eq!(gap.field, "applicability");
    assert_eq!(gap.kind, GapKind::Invalid);
    assert!(gap.reason.contains("128-item limit"));
    assert!(!gap.next_action.is_empty());
}

#[test]
fn motor_requires_a_provider_vehicle_id_before_joining_procedures() {
    for (id, kind) in [
        (None, GapKind::Missing),
        (Some(json!("")), GapKind::Invalid),
        (Some(json!(" \t")), GapKind::Invalid),
    ] {
        let mut fixture = fixture_json();
        let vehicle = fixture_vehicle_json_mut(&mut fixture, VEHICLE_ID);
        set_field(vehicle, "vehicle_id", id.clone());
        for document in fixture["service_procedures"]
            .as_array_mut()
            .unwrap()
            .iter_mut()
            .filter(|row| row["vehicle_id"] == VEHICLE_ID)
        {
            set_field(document, "vehicle_id", id.clone());
        }
        let gap = adapt(
            serde_json::from_value(fixture).unwrap(),
            Delivery::ApprovedImportFile,
            &scope(),
            Some(ENGINE),
            OPERATION,
        )
        .unwrap_err();
        assert_eq!(gap.kind, kind);
        assert_eq!(gap.field, "applicability.vehicle_id");
        assert_eq!(
            gap.next_action,
            "Obtain the provider vehicle identifier before looking up procedures."
        );
    }
}
