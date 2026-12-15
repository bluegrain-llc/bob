use garageaid_backoffice::{
    Scope,
    procedure::{
        ApplicabilityMatch, CoverageGap, Delivery, GapKind, LinkKind, LinkTarget,
        MAX_PROCEDURE_JSON_BYTES, Part, Provenance, ProviderProcedure, RegisteredSource,
        ReviewCandidate, SCHEMA_VERSION, SourcedText, Step, StorageDecodeError, SupportLink,
        VehicleApplicability, VehicleVariant, decode_json, decode_json_for_storage, intake,
    },
};
use scraper::{ElementRef, Html, Node, Selector};
use serde::Deserialize;
use std::collections::HashSet;

const FIXTURE: &str = include_str!("fixtures/tecrmi-manuals.json");
const SOURCE_ID: &str = "tecrmi-manuals";
const ITEM_ID: u32 = 41;
const OPERATION: &str = "fixture-cover";

#[derive(Deserialize)]
struct Fixture {
    vehicle_types: Vec<VehicleType>,
    vehicle_has_manuals: Vec<Availability>,
    manual_list: Vec<ManualList>,
    manual_html: Vec<ManualHtml>,
}

#[derive(Deserialize)]
struct VehicleType {
    type_id: Option<u32>,
    fitment: Fitment,
}

#[derive(Deserialize)]
struct Fitment {
    year: Option<u16>,
    make: Option<String>,
    model: Option<String>,
    market: Option<String>,
    #[serde(rename = "type")]
    kind: Option<String>,
    engine: Option<String>,
    citation: Option<String>,
}

impl Fitment {
    fn applicability(&self) -> VehicleApplicability {
        VehicleApplicability {
            year: self.year,
            make: self.make.clone(),
            model: self.model.clone(),
            market: self.market.clone(),
            kind: self.kind.clone(),
            variant: VehicleVariant {
                engine: self.engine.clone(),
                ..Default::default()
            },
            citation: self.citation.clone(),
            ..Default::default()
        }
    }
}

#[derive(Deserialize)]
struct Availability {
    type_id: Option<u32>,
    country_code: Option<String>,
    has_manuals: Option<bool>,
}

#[derive(Deserialize)]
struct LocaleKey {
    type_id: Option<u32>,
    country_code: Option<String>,
    language_code: Option<String>,
}

struct Locale<'a> {
    type_id: u32,
    country: &'a str,
    language: &'a str,
}

impl LocaleKey {
    fn matches(&self, locale: &Locale<'_>) -> [Option<bool>; 3] {
        [
            id_matches(self.type_id, locale.type_id),
            code_matches(self.country_code.as_deref(), locale.country),
            code_matches(self.language_code.as_deref(), locale.language),
        ]
    }
}

#[derive(Deserialize)]
struct ManualList {
    #[serde(flatten)]
    key: LocaleKey,
    groups: Option<Vec<MainGroup>>,
}

#[derive(Deserialize)]
#[serde(rename_all = "PascalCase")]
struct MainGroup {
    sub_groups: Option<Vec<SubGroup>>,
}

#[derive(Deserialize)]
#[serde(rename_all = "PascalCase")]
struct SubGroup {
    item_mps: Option<Vec<Item>>,
}

#[derive(Clone, Deserialize)]
#[serde(rename_all = "PascalCase")]
struct Item {
    item_mp_id: Option<u32>,
    is_locked: Option<bool>,
    manuals: Option<Vec<Manual>>,
}

#[derive(Clone, Deserialize, Eq, Hash, Ord, PartialEq, PartialOrd)]
struct Manual {
    #[serde(rename = "ManualId")]
    manual_id: Option<u32>,
    revision: Option<String>,
    citation: Option<String>,
    original_oem: Option<String>,
}

#[derive(Deserialize)]
struct ManualHtml {
    #[serde(flatten)]
    key: LocaleKey,
    manual_id: Option<u32>,
    html: Option<String>,
}

fn known_id(value: Option<u32>) -> Option<u32> {
    value.filter(|value| *value > 0)
}

fn required_id(
    field: &str,
    value: Option<u32>,
    citation: Option<&str>,
) -> Result<u32, CoverageGap> {
    known_id(value).ok_or_else(|| {
        let label = field.rsplit('.').next().unwrap_or(field);
        let (kind, reason) = if value.is_none() {
            (
                GapKind::Missing,
                format!("The TecRMI result does not supply {label}."),
            )
        } else {
            (
                GapKind::Invalid,
                format!("The TecRMI {label} must be a positive identifier."),
            )
        };
        gap(
            field,
            kind,
            &reason,
            &format!("Verify {label} in the selected TecRMI response."),
            citation,
        )
    })
}

fn id_matches(value: Option<u32>, expected: u32) -> Option<bool> {
    known_id(value).map(|value| value == expected)
}

fn valid_code(code: &str) -> bool {
    code.len() == 2 && code.bytes().all(|byte| byte.is_ascii_alphabetic())
}

fn code_matches(value: Option<&str>, expected: &str) -> Option<bool> {
    value
        .filter(|value| valid_code(value))
        .map(|value| value.eq_ignore_ascii_case(expected))
}

// An incomplete row remains a possible match unless a known key excludes it.
fn select<T, const N: usize>(
    rows: impl IntoIterator<Item = T>,
    matches: impl Fn(&T) -> [Option<bool>; N],
) -> Result<T, GapKind> {
    let mut possible = rows.into_iter().filter_map(|row| {
        let matches = matches(&row);
        (!matches.contains(&Some(false))).then_some((row, matches.iter().all(Option::is_some)))
    });
    let (row, exact) = possible.next().ok_or(GapKind::Missing)?;
    if exact && possible.next().is_none() {
        Ok(row)
    } else {
        Err(GapKind::Unresolved)
    }
}

fn gap(
    field: &str,
    kind: GapKind,
    reason: &str,
    next_action: &str,
    citation: Option<&str>,
) -> CoverageGap {
    CoverageGap {
        field: field.into(),
        kind,
        reason: reason.into(),
        next_action: next_action.into(),
        citation: citation.map(str::to_owned),
    }
}

fn lookup_gap(field: &str, kind: GapKind, citation: Option<&str>) -> CoverageGap {
    let reason = match kind {
        GapKind::Missing => "No result covers the requested TecRMI scope.",
        _ => "The results do not establish a unique response for the requested TecRMI scope.",
    };
    gap(
        field,
        kind,
        reason,
        "Verify the TecRMI vehicle, market, language or manual selection.",
        citation,
    )
}

fn empty_procedure() -> ProviderProcedure {
    ProviderProcedure {
        schema_version: SCHEMA_VERSION,
        operation: None,
        provenance: Provenance::default(),
        applicability: None,
        title: None,
        text: None,
        prerequisites: None,
        warnings: None,
        tools: None,
        parts: None,
        steps: None,
        links: None,
        completion_checks: None,
    }
}

fn review(
    candidate: ProviderProcedure,
    scope: &Scope,
    confirmed: &VehicleVariant,
) -> ReviewCandidate {
    intake(
        Delivery::ApprovedImportFile,
        RegisteredSource {
            source_id: SOURCE_ID.into(),
            source_revision: 1,
        },
        candidate,
        scope,
        confirmed,
        None,
    )
    .expect("synthetic adapter sets the intake schema and registered source")
}

impl Fixture {
    fn resolve_type(
        &self,
        scope: &Scope,
        confirmed: &VehicleVariant,
    ) -> Result<(u32, VehicleApplicability), CoverageGap> {
        let mut probe = empty_procedure();
        probe.applicability = Some(
            self.vehicle_types
                .iter()
                .map(|vehicle| vehicle.fitment.applicability())
                .collect(),
        );
        let choice = review(probe, scope, confirmed);
        let index = match choice.applicability() {
            ApplicabilityMatch::Matched { index } => index,
            ApplicabilityMatch::Mismatch => {
                let mismatch = choice
                    .gaps()
                    .iter()
                    .find(|gap| gap.field == "applicability" && gap.kind == GapKind::Mismatch)
                    .expect("shared review supplies the vehicle mismatch summary");
                return Err(gap(
                    "TypeId",
                    GapKind::Mismatch,
                    &mismatch.reason,
                    &mismatch.next_action,
                    mismatch.citation.as_deref(),
                ));
            }
            ApplicabilityMatch::Unresolved => {
                return Err(lookup_gap("TypeId", GapKind::Unresolved, None));
            }
        };
        let selected = &self.vehicle_types[index];
        let citation = selected.fitment.citation.as_deref();
        let type_id = required_id("TypeId", selected.type_id, citation)?;
        if self
            .vehicle_types
            .iter()
            .enumerate()
            .any(|(other, vehicle)| other != index && vehicle.type_id == Some(type_id))
        {
            return Err(lookup_gap("TypeId", GapKind::Unresolved, citation));
        }
        Ok((type_id, selected.fitment.applicability()))
    }

    fn availability(&self, locale: &Locale<'_>) -> Result<(), CoverageGap> {
        let response = select(&self.vehicle_has_manuals, |row| {
            [
                id_matches(row.type_id, locale.type_id),
                code_matches(row.country_code.as_deref(), locale.country),
            ]
        })
        .map_err(|kind| lookup_gap("VehicleHasManuals", kind, None))?;
        match response.has_manuals {
            Some(true) => Ok(()),
            Some(false) => Err(gap(
                "VehicleHasManuals",
                GapKind::Missing,
                "TecRMI reported no manuals for this vehicle type and country.",
                "Confirm the type and check another authorized source for this vehicle.",
                None,
            )),
            None => Err(gap(
                "VehicleHasManuals",
                GapKind::Unresolved,
                "The selected TecRMI response omitted the manual availability flag.",
                "Obtain an explicit VehicleHasManuals answer for the selected vehicle type and country.",
                None,
            )),
        }
    }

    fn map(
        &self,
        scope: &Scope,
        confirmed: &VehicleVariant,
        language: &str,
        operation: &str,
    ) -> Result<ReviewCandidate, CoverageGap> {
        // This fixture maps only the cover operation to a TecRMI topic.
        let item_id = match operation {
            OPERATION => ITEM_ID,
            _ => return Err(lookup_gap("operation", GapKind::Missing, None)),
        };
        let (type_id, applicability) = self.resolve_type(scope, confirmed)?;
        let country = [("United States", "US"), ("Canada", "CA")]
            .into_iter()
            .find_map(|(market, code)| market.eq_ignore_ascii_case(&scope.market).then_some(code))
            .ok_or_else(|| lookup_gap("CountryCode", GapKind::Unresolved, None))?;
        if !valid_code(language) {
            return Err(gap(
                "LanguageCode",
                GapKind::Invalid,
                "TecRMI requires a two-letter language code.",
                "Choose a supported two-letter code such as en.",
                None,
            ));
        }
        let locale = Locale {
            type_id,
            country,
            language,
        };
        self.availability(&locale)?;

        let list = select(&self.manual_list, |list| list.key.matches(&locale))
            .map_err(|kind| lookup_gap("ManualList", kind, None))?;
        let items = list.items().ok_or_else(|| {
            gap(
                "ManualList",
                GapKind::Unresolved,
                "The TecRMI topic tree is incomplete, so the requested topic cannot be confirmed.",
                "Obtain the complete topic tree for the selected vehicle type, country and language.",
                None,
            )
        })?;
        let item = select_item(&items, item_id)
            .map_err(|kind| lookup_gap("ManualList.ItemMpId", kind, None))?;
        if item.is_locked != Some(false) {
            return Err(gap(
                "ManualList.IsLocked",
                GapKind::Unresolved,
                "The TecRMI listing does not establish that this topic is accessible.",
                "Confirm the topic's access status before retrieving its manual.",
                None,
            ));
        }
        let manual = match item.manuals.as_deref() {
            Some([manual]) => manual,
            None | Some([]) => {
                return Err(lookup_gap("ManualList.Manuals", GapKind::Missing, None));
            }
            Some(_) => return Err(lookup_gap("ManualList.Manuals", GapKind::Unresolved, None)),
        };
        let citation = manual.citation.as_deref();
        let manual_id = required_id("ManualList.ManualId", manual.manual_id, citation)?;
        if items
            .iter()
            .flat_map(|item| item.manuals.iter().flatten())
            .any(|other| other.manual_id == Some(manual_id) && other != manual)
        {
            return Err(gap(
                "ManualList.ManualId",
                GapKind::Unresolved,
                "The TecRMI topic tree supplies conflicting provenance for the selected manual ID.",
                "Verify the manual identity and citation against the approved sample.",
                citation,
            ));
        }
        let response = select(&self.manual_html, |response| {
            let [vehicle, country, language] = response.key.matches(&locale);
            [
                vehicle,
                country,
                language,
                id_matches(response.manual_id, manual_id),
            ]
        })
        .map_err(|kind| lookup_gap("ManualHtml", kind, citation))?;
        let html = response
            .html
            .as_deref()
            .filter(|html| !html.trim().is_empty())
            .ok_or_else(|| lookup_gap("ManualHtml", GapKind::Missing, citation))?;
        let mut procedure = parse_html(html, citation, |link| {
            resolve_target(&items, manual_id, link)
        })?;
        procedure.operation = Some(operation.to_owned());
        procedure.applicability = Some(vec![applicability]);
        procedure.provenance = Provenance {
            document_id: Some(manual_id.to_string()),
            citation: manual.citation.clone(),
            revision: manual.revision.clone(),
            original_oem: manual.original_oem.clone(),
        };
        let procedure = serde_json::to_vec(&procedure)
            .map_err(StorageDecodeError::Serialize)
            .and_then(|bytes| decode_json_for_storage(&bytes))
            .map_err(|error| {
                gap(
                    "ApprovedImportFile",
                    GapKind::Invalid,
                    &format!("The TecRMI procedure failed approved-file JSON validation. {error}."),
                    "Check the canonical file for invalid values or obtain a smaller approved operation sample.",
                    citation,
                )
            })?;
        Ok(review(procedure, scope, confirmed))
    }
}

impl ManualList {
    fn items(&self) -> Option<Vec<&Item>> {
        let mut items = Vec::new();
        let mut seen = HashSet::new();
        for group in self.groups.as_ref()? {
            for subgroup in group.sub_groups.as_ref()? {
                for item in subgroup.item_mps.as_ref()? {
                    // A known item can appear under several subgroups. Keep conflicting rows and
                    // rows without a usable ID so that lookup still detects ambiguity.
                    let Some(item_id) = known_id(item.item_mp_id) else {
                        items.push(item);
                        continue;
                    };
                    let manuals = item.manuals.as_ref().map(|manuals| {
                        // Manual order can vary between placements of the same topic.
                        let mut manuals: Vec<_> = manuals.iter().collect();
                        manuals.sort_unstable();
                        manuals
                    });
                    let unknown_manual_id = manuals.as_ref().is_some_and(|manuals| {
                        manuals
                            .iter()
                            .any(|manual| known_id(manual.manual_id).is_none())
                    });
                    if unknown_manual_id || seen.insert((item_id, item.is_locked, manuals)) {
                        items.push(item);
                    }
                }
            }
        }
        Some(items)
    }
}

fn select_item<'a>(items: &[&'a Item], item_id: u32) -> Result<&'a Item, GapKind> {
    select(items.iter().copied(), |item| {
        [id_matches(item.item_mp_id, item_id)]
    })
}

fn resolve_target(items: &[&Item], source_id: u32, link: ElementRef<'_>) -> Option<LinkTarget> {
    let target_id = known_id(link.attr("data-manual-id")?.parse().ok())?;
    if target_id == source_id || items.iter().any(|item| item.manuals.is_none()) {
        return None;
    }
    let manuals = items
        .iter()
        .flat_map(|item| item.manuals.iter().flatten().map(|manual| (*item, manual)));
    let (item, manual) = select(manuals, |(_, manual)| {
        [id_matches(manual.manual_id, target_id)]
    })
    .ok()?;
    select_item(items, known_id(item.item_mp_id)?).ok()?;
    let citation = manual.citation.as_deref()?;
    (item.is_locked == Some(false) && link.attr("href") == Some(citation)).then(|| LinkTarget {
        document_id: Some(target_id.to_string()),
        citation: Some(citation.to_owned()),
    })
}

fn child<'a>(parent: ElementRef<'a>, tag: &str, section: Option<&str>) -> Option<ElementRef<'a>> {
    let mut matching =
        parent
            .children()
            .filter_map(ElementRef::wrap)
            .filter(|element| match section {
                Some(section) => element.attr("data-section") == Some(section),
                None => element.value().name() == tag && element.attr("data-section").is_none(),
            });
    let first = matching.next()?;
    (matching.next().is_none() && first.value().name() == tag).then_some(first)
}

fn list_items<'a>(parent: ElementRef<'a>, tag: &str, section: &str) -> Option<Vec<ElementRef<'a>>> {
    let list = child(parent, tag, Some(section))?;
    let mut items = Vec::new();
    for node in list.children() {
        if let Some(element) = ElementRef::wrap(node) {
            if element.value().name() != "li" {
                return None;
            }
            items.push(element);
        } else if !is_spacing(node.value()) {
            return None;
        }
    }
    Some(items)
}

fn is_spacing(node: &Node) -> bool {
    node.is_comment() || node.as_text().is_some_and(|text| text.trim().is_empty())
}

fn is_inline_markup(element: ElementRef<'_>) -> bool {
    matches!(element.value().name(), "strong" | "em" | "span" | "b" | "i")
}

fn has_only_inline_markup(element: ElementRef<'_>) -> bool {
    element
        .descendants()
        .skip(1)
        .filter_map(ElementRef::wrap)
        .all(is_inline_markup)
}

fn text(element: ElementRef<'_>) -> Option<String> {
    if !has_only_inline_markup(element) {
        return None;
    }
    let text = element.text().collect::<String>();
    let normalized = text.split_whitespace().collect::<Vec<_>>().join(" ");
    (!normalized.is_empty()).then_some(normalized)
}

fn sourced_text(element: ElementRef<'_>, citation: Option<&str>) -> SourcedText {
    SourcedText {
        text: text(element),
        citation: element
            .attr("data-citation")
            .or(citation)
            .map(str::to_owned),
    }
}

fn is_article_section(section: &str) -> bool {
    matches!(
        section,
        "summary"
            | "prerequisites"
            | "warnings"
            | "tools"
            | "parts"
            | "steps"
            | "links"
            | "completion"
    )
}

fn is_step_section(section: &str) -> bool {
    matches!(section, "instruction" | "links" | "torque")
}

fn supported_section_layout(body: ElementRef<'_>) -> bool {
    body.descendants()
        .filter_map(ElementRef::wrap)
        .all(|element| {
            let Some(section) = element.attr("data-section") else {
                return true;
            };
            let Some(parent) = element.parent().and_then(ElementRef::wrap) else {
                return false;
            };
            if parent == body {
                return is_article_section(section);
            }
            parent.value().name() == "li"
                && is_step_section(section)
                && parent
                    .parent()
                    .and_then(ElementRef::wrap)
                    .is_some_and(|steps| {
                        steps.value().name() == "ol"
                            && steps.attr("data-section") == Some("steps")
                            && steps.parent().and_then(ElementRef::wrap) == Some(body)
                    })
        })
}

fn is_link(element: ElementRef<'_>) -> bool {
    element.value().name() == "a"
        && ["href", "data-manual-id", "data-citation"]
            .iter()
            .any(|name| element.attr(name).is_some())
}

fn is_bookmark(element: ElementRef<'_>) -> bool {
    element.value().name() == "a"
        && !is_link(element)
        && ["id", "name"].iter().any(|name| {
            element
                .attr(name)
                .is_some_and(|value| !value.trim().is_empty())
        })
        && element.children().all(|node| is_spacing(node.value()))
}

fn link_anchors(item: ElementRef<'_>) -> impl Iterator<Item = ElementRef<'_>> {
    item.descendants()
        .filter_map(ElementRef::wrap)
        .filter(|&element| is_link(element))
}

fn supported_link_row(row: ElementRef<'_>) -> bool {
    // Inline wrappers may group links. Visible text belongs inside a link label.
    let mut wrappers = vec![row];
    while let Some(wrapper) = wrappers.pop() {
        for node in wrapper.children() {
            match ElementRef::wrap(node) {
                Some(element) if is_link(element) && has_only_inline_markup(element) => {}
                Some(element) if is_bookmark(element) => {}
                Some(element) if is_inline_markup(element) => wrappers.push(element),
                None if is_spacing(node.value()) => {}
                _ => return false,
            }
        }
    }
    true
}

fn validate_links<'a>(body: ElementRef<'a>, steps: &[ElementRef<'a>]) -> Result<(), &'static str> {
    let rows = std::iter::once(body)
        .chain(steps.iter().copied())
        .flat_map(|parent| list_items(parent, "ul", "links").into_iter().flatten());
    let mut supported = HashSet::new();
    for row in rows {
        if !supported_link_row(row) {
            return Err("The TecRMI HTML has unsupported content in a links row.");
        }
        supported.extend(link_anchors(row).map(|anchor| anchor.id()));
    }
    let misplaced = body
        .descendants()
        .filter_map(ElementRef::wrap)
        .any(|element| {
            (is_link(element) || element.attr("data-manual-id").is_some())
                && !supported.contains(&element.id())
        });
    if misplaced {
        return Err("The TecRMI HTML has a link outside a supported links row.");
    }
    Ok(())
}

fn supported_children(parent: ElementRef<'_>, accepts: impl Fn(ElementRef<'_>) -> bool) -> bool {
    parent.children().all(|node| match ElementRef::wrap(node) {
        Some(element) => accepts(element) || is_bookmark(element),
        None => is_spacing(node.value()),
    })
}

fn parse_html(
    html: &str,
    citation: Option<&str>,
    verified_target: impl Fn(ElementRef<'_>) -> Option<LinkTarget>,
) -> Result<ProviderProcedure, CoverageGap> {
    let invalid = |reason| {
        gap(
            "ManualHtml",
            GapKind::Invalid,
            reason,
            "Check the supported markup and operation boundary against the approved sample.",
            citation,
        )
    };
    if html.len() > MAX_PROCEDURE_JSON_BYTES {
        return Err(invalid(
            "The TecRMI HTML exceeds the fixture input size limit.",
        ));
    }
    // The fixture grammar reads inert text and metadata from a single article.
    let document = Html::parse_document(html);
    if !document.errors.is_empty() {
        return Err(invalid("The TecRMI HTML contains malformed markup."));
    }
    // Templates store inactive descendants that must not supply procedure evidence.
    let template = Selector::parse("template").expect("fixed fixture selector");
    if document.select(&template).next().is_some() {
        return Err(invalid("The TecRMI HTML contains an unsupported template."));
    }
    let article = Selector::parse("article[data-procedure]").expect("fixed fixture selector");
    let mut articles = document.select(&article);
    let body = articles
        .next()
        .filter(|_| articles.next().is_none())
        .ok_or_else(|| invalid("The TecRMI HTML does not contain a unique procedure article."))?;
    // The synthetic manual supports HTML without foreign content or conditional visibility.
    let styles =
        Selector::parse("style, link[rel~=\"stylesheet\" i]").expect("fixed fixture selector");
    if document.select(&styles).next().is_some()
        || body
            .ancestors()
            .chain(body.descendants())
            .filter_map(ElementRef::wrap)
            .any(|element| {
                let namespace: &str = element.value().name.ns.as_ref();
                namespace != "http://www.w3.org/1999/xhtml"
                    || matches!(
                        element.value().name(),
                        "canvas"
                            | "details"
                            | "dialog"
                            | "noscript"
                            | "object"
                            | "audio"
                            | "video"
                            | "iframe"
                    )
                    || ["hidden", "inert", "style", "popover"]
                        .iter()
                        .any(|name| element.attr(name).is_some())
            })
    {
        return Err(invalid(
            "The TecRMI HTML uses unsupported visibility controls.",
        ));
    }
    if body
        .parent()
        .and_then(ElementRef::wrap)
        .is_none_or(|parent| parent.value().name() != "body")
    {
        return Err(invalid(
            "The TecRMI procedure article must be a direct child of the HTML body.",
        ));
    }
    if !supported_section_layout(body) {
        return Err(invalid(
            "The TecRMI HTML has an unsupported marked section.",
        ));
    }
    let step_items = list_items(body, "ol", "steps");
    validate_links(body, step_items.as_deref().unwrap_or_default()).map_err(invalid)?;
    if !supported_children(body, |element| match element.attr("data-section") {
        Some(section) => is_article_section(section),
        None => element.value().name() == "h1",
    }) {
        return Err(invalid(
            "The TecRMI HTML has article content outside a supported section.",
        ));
    }
    if step_items.iter().flatten().copied().any(|step| {
        !supported_children(step, |element| {
            element.attr("data-section").is_some_and(is_step_section)
        })
    }) {
        return Err(invalid(
            "The TecRMI HTML has step content outside a supported section.",
        ));
    }
    let list = |section| {
        list_items(body, "ul", section).map(|items| {
            items
                .into_iter()
                .map(|item| sourced_text(item, None))
                .collect()
        })
    };
    let link = |anchor: Option<ElementRef<'_>>| SupportLink {
        kind: Some(LinkKind::Procedure),
        reference: anchor.and_then(|link| link.attr("href")).map(str::to_owned),
        citation: anchor
            .and_then(|link| link.attr("data-citation"))
            .map(str::to_owned),
        target: anchor.and_then(&verified_target),
    };
    let links = |parent| {
        let mut mapped = Vec::new();
        for item in list_items(parent, "ul", "links")? {
            let mut anchors = link_anchors(item);
            let first = anchors.next();
            if first.is_none()
                && item
                    .descendants()
                    .filter_map(ElementRef::wrap)
                    .any(is_bookmark)
            {
                continue;
            }
            mapped.push(link(first));
            mapped.extend(anchors.map(|anchor| link(Some(anchor))));
        }
        Some(mapped)
    };
    let steps = step_items.map(|items| {
        items
            .into_iter()
            .map(|step| Step {
                id: step.attr("id").map(str::to_owned),
                instruction: child(step, "p", Some("instruction"))
                    .map(|instruction| sourced_text(instruction, step.attr("data-citation"))),
                links: links(step),
                // This fixture supports an explicit empty torque section.
                torque: list_items(step, "ul", "torque")
                    .filter(Vec::is_empty)
                    .map(|_| Vec::new()),
            })
            .collect()
    });
    Ok(ProviderProcedure {
        title: child(body, "h1", None).and_then(text),
        text: child(body, "p", Some("summary")).and_then(text),
        prerequisites: list("prerequisites"),
        warnings: list("warnings"),
        tools: list("tools"),
        parts: list_items(body, "ul", "parts").map(|items| {
            items
                .into_iter()
                .map(|item| Part {
                    description: Some(sourced_text(item, None)),
                    part_number: item.attr("data-part-number").map(str::to_owned),
                })
                .collect()
        }),
        steps,
        links: links(body),
        completion_checks: list("completion"),
        ..empty_procedure()
    })
}

const MANUAL_URL: &str = "https://fixture.invalid/tecrmi/manuals/6031";
const TARGET_URL: &str = "https://fixture.invalid/tecrmi/manuals/6032";
const LINK_CITATION: &str = "https://fixture.invalid/tecrmi/manuals/6031#fixture-open-ref";

fn fixture() -> Fixture {
    serde_json::from_str(FIXTURE).expect("well-formed synthetic TecRMI fixture")
}

fn scope() -> Scope {
    Scope {
        id: "tecrmi-fixture".into(),
        year: "2024".into(),
        make: "Fixture Mobility".into(),
        model: "Atlas Fixture".into(),
        kind: "Car".into(),
        market: "United States".into(),
        context: vec!["RMI-FIXTURE-A".into()],
    }
}

fn variant(engine: Option<&str>) -> VehicleVariant {
    VehicleVariant {
        engine: engine.map(str::to_owned),
        ..Default::default()
    }
}

fn map(fixture: &Fixture) -> Result<ReviewCandidate, CoverageGap> {
    fixture.map(&scope(), &variant(Some("RMI-FIXTURE-A")), "en", OPERATION)
}

fn english_list(fixture: &mut Fixture) -> &mut ManualList {
    fixture
        .manual_list
        .iter_mut()
        .find(|list| {
            list.key.type_id == Some(71021)
                && list.key.country_code.as_deref() == Some("US")
                && list.key.language_code.as_deref() == Some("en")
        })
        .unwrap()
}

fn item(fixture: &mut Fixture, item_id: u32) -> &mut Item {
    english_list(fixture)
        .groups
        .as_mut()
        .unwrap()
        .iter_mut()
        .flat_map(|group| group.sub_groups.as_mut().unwrap())
        .flat_map(|subgroup| subgroup.item_mps.as_mut().unwrap())
        .find(|item| item.item_mp_id == Some(item_id))
        .unwrap()
}

fn linked_manual(item: &mut Item) -> &mut Manual {
    item.manuals
        .as_mut()
        .unwrap()
        .iter_mut()
        .find(|manual| manual.manual_id == Some(6032))
        .expect("fixture linked manual")
}

fn body(fixture: &mut Fixture) -> &mut ManualHtml {
    fixture
        .manual_html
        .iter_mut()
        .find(|row| {
            row.key.type_id == Some(71021)
                && row.key.country_code.as_deref() == Some("US")
                && row.key.language_code.as_deref() == Some("en")
                && row.manual_id == Some(6031)
        })
        .unwrap()
}

fn assert_lookup_gap(
    result: Result<ReviewCandidate, CoverageGap>,
    field: &str,
    kind: GapKind,
    citation: Option<&str>,
) {
    let gap = result.unwrap_err();
    assert_eq!(gap.field, field);
    assert_eq!(gap.kind, kind);
    assert_eq!(gap.citation.as_deref(), citation);
    assert!(!gap.reason.is_empty());
    assert!(!gap.next_action.is_empty());
}

#[test]
fn exact_manual_html_maps_ordered_procedure_and_verified_provenance() {
    let fixture = fixture();
    let candidate = map(&fixture).unwrap();
    assert!(candidate.gaps().is_empty(), "{:?}", candidate.gaps());
    let record = candidate.complete_record().unwrap();
    assert_eq!(record.delivery, Delivery::ApprovedImportFile);
    assert_eq!(record.source.source_id, SOURCE_ID);
    assert_eq!(record.vehicle_id, "tecrmi-fixture");
    assert_eq!(record.procedure.operation.as_deref(), Some(OPERATION));
    assert_eq!(record.summary.title, "Fixture cover procedure");
    assert_eq!(
        record.summary.text,
        "Synthetic manual content for the fixture cover & seal."
    );
    assert_eq!(
        record.summary.steps,
        [
            "Open the fixture cover.",
            "Check the fixture cover position."
        ]
    );
    let provenance = &record.procedure.provenance;
    assert_eq!(provenance.document_id.as_deref(), Some("6031"));
    assert_eq!(provenance.revision.as_deref(), Some("fixture-r3"));
    assert_eq!(
        provenance.original_oem.as_deref(),
        Some("Fixture Manufacturer")
    );
    assert_eq!(provenance.citation.as_deref(), Some(MANUAL_URL));
    let [applicability] = record.procedure.applicability.as_deref().unwrap() else {
        panic!("expected the selected fixture vehicle");
    };
    assert_eq!(
        applicability.variant.engine.as_deref(),
        Some("RMI-FIXTURE-A")
    );
    assert_eq!(applicability.make.as_deref(), Some("Fixture Mobility"));
    assert_eq!(applicability.year, Some(2024));
    assert_eq!(applicability.market.as_deref(), Some("United States"));
    assert_eq!(
        applicability.citation.as_deref(),
        Some("https://fixture.invalid/tecrmi/fitment/71021")
    );
    let [first, second] = record.procedure.steps.as_deref().unwrap() else {
        panic!("expected both fixture steps");
    };
    assert_eq!(first.id.as_deref(), Some("fixture-open"));
    assert_eq!(second.id.as_deref(), Some("fixture-check"));
    assert_eq!(
        first.instruction.as_ref().unwrap().citation.as_deref(),
        Some("https://fixture.invalid/tecrmi/manuals/6031#fixture-open")
    );
    let [link] = first.links.as_deref().unwrap() else {
        panic!("expected an explicit linked manual");
    };
    assert!(matches!(link.kind, Some(LinkKind::Procedure)));
    assert_eq!(link.reference.as_deref(), Some(TARGET_URL));
    assert_eq!(link.citation.as_deref(), Some(LINK_CITATION));
    let target = link.target.as_ref().unwrap();
    assert_eq!(target.document_id.as_deref(), Some("6032"));
    assert_eq!(target.citation.as_deref(), Some(TARGET_URL));
    assert!(matches!(first.torque.as_deref(), Some([])));
    assert!(matches!(second.torque.as_deref(), Some([])));
    assert!(matches!(second.links.as_deref(), Some([])));
    assert!(matches!(record.procedure.links.as_deref(), Some([])));
    for (items, expected) in [
        (&record.procedure.prerequisites, "Locate the fixture cover."),
        (
            &record.procedure.warnings,
            "This manual uses synthetic evidence.",
        ),
        (&record.procedure.tools, "Fixture hand tool."),
        (
            &record.procedure.completion_checks,
            "Confirm the fixture position.",
        ),
    ] {
        let [item] = items.as_deref().unwrap() else {
            panic!("expected exactly one source item for {expected}");
        };
        assert_eq!(item.text.as_deref(), Some(expected));
    }
    let [part] = record.procedure.parts.as_deref().unwrap() else {
        panic!("expected exactly one source part");
    };
    assert_eq!(part.part_number.as_deref(), Some("FIXTURE-SEAL"));
    assert_eq!(
        part.description.as_ref().unwrap().text.as_deref(),
        Some("Fixture seal.")
    );
}

#[test]
fn type_lookup_uses_exact_fitment_and_distinguishes_missing_confirmation() {
    let mut sample = fixture();
    assert_lookup_gap(
        sample.map(&scope(), &variant(None), "en", OPERATION),
        "TypeId",
        GapKind::Unresolved,
        None,
    );
    let gap = sample
        .map(&scope(), &variant(Some("RMI-FIXTURE-C")), "en", OPERATION)
        .unwrap_err();
    assert_eq!(gap.field, "TypeId");
    assert_eq!(gap.kind, GapKind::Mismatch);
    assert_eq!(gap.citation, None);
    assert_eq!(
        gap.reason,
        "The selected vehicle differs from every provider variant (variant.engine)."
    );
    assert_eq!(
        gap.next_action,
        "Select the documented variant or obtain a procedure for the selected vehicle."
    );
    let other = sample
        .vehicle_types
        .iter_mut()
        .find(|row| row.type_id == Some(71022))
        .unwrap();
    other.fitment.engine = None;
    assert_lookup_gap(map(&sample), "TypeId", GapKind::Unresolved, None);
    let other = sample
        .vehicle_types
        .iter_mut()
        .find(|row| row.type_id == Some(71022))
        .unwrap();
    other.fitment.engine = Some("RMI-FIXTURE-B".into());
    other.type_id = None;
    assert!(map(&sample).unwrap().complete_record().is_some());
}

#[test]
fn required_identifiers_distinguish_invalid_values_from_missing_fields() {
    for (value, kind) in [(Some(0), GapKind::Invalid), (None, GapKind::Missing)] {
        let mut vehicle = fixture();
        vehicle
            .vehicle_types
            .iter_mut()
            .find(|row| row.type_id == Some(71021))
            .unwrap()
            .type_id = value;
        let mut manual = fixture();
        item(&mut manual, ITEM_ID).manuals.as_mut().unwrap()[0].manual_id = value;
        for (sample, field, label, citation) in [
            (
                vehicle,
                "TypeId",
                "TypeId",
                "https://fixture.invalid/tecrmi/fitment/71021",
            ),
            (manual, "ManualList.ManualId", "ManualId", MANUAL_URL),
        ] {
            let gap = map(&sample).unwrap_err();
            assert_eq!(gap.field, field);
            assert_eq!(gap.kind, kind);
            assert_eq!(gap.citation.as_deref(), Some(citation));
            let expected_reason = if value.is_some() {
                format!("The TecRMI {label} must be a positive identifier.")
            } else {
                format!("The TecRMI result does not supply {label}.")
            };
            assert_eq!(gap.reason, expected_reason);
            assert_eq!(
                gap.next_action,
                format!("Verify {label} in the selected TecRMI response.")
            );
        }
    }
}

#[test]
fn unsupported_operation_cannot_be_imported_as_the_fixture_topic() {
    assert_lookup_gap(
        fixture().map(
            &scope(),
            &variant(Some("RMI-FIXTURE-A")),
            "en",
            "fixture-alignment",
        ),
        "operation",
        GapKind::Missing,
        None,
    );
}

#[test]
fn availability_is_checked_for_the_selected_type_and_country() {
    let mut canada = fixture();
    canada
        .vehicle_types
        .iter_mut()
        .find(|row| row.type_id == Some(71021))
        .unwrap()
        .fitment
        .market = Some("Canada".into());
    let mut canada_scope = scope();
    canada_scope.market = "Canada".into();
    let gap = canada
        .map(
            &canada_scope,
            &variant(Some("RMI-FIXTURE-A")),
            "en",
            OPERATION,
        )
        .unwrap_err();
    assert_eq!(gap.field, "VehicleHasManuals");
    assert_eq!(gap.kind, GapKind::Missing);
    assert_eq!(
        gap.reason,
        "TecRMI reported no manuals for this vehicle type and country."
    );

    let mut sample = fixture();
    let gap = sample
        .map(&scope(), &variant(Some("RMI-FIXTURE-B")), "en", OPERATION)
        .unwrap_err();
    assert_eq!(gap.field, "VehicleHasManuals");
    assert_eq!(gap.kind, GapKind::Missing);
    assert_eq!(
        gap.reason,
        "TecRMI reported no manuals for this vehicle type and country."
    );
    let selected = sample
        .vehicle_has_manuals
        .iter_mut()
        .find(|row| row.type_id == Some(71021) && row.country_code.as_deref() == Some("US"))
        .unwrap();
    selected.has_manuals = None;
    let gap = map(&sample).unwrap_err();
    assert_eq!(gap.field, "VehicleHasManuals");
    assert_eq!(gap.kind, GapKind::Unresolved);
    assert_eq!(gap.citation, None);
    assert_eq!(
        gap.reason,
        "The selected TecRMI response omitted the manual availability flag."
    );
    assert_eq!(
        gap.next_action,
        "Obtain an explicit VehicleHasManuals answer for the selected vehicle type and country."
    );
    sample
        .vehicle_has_manuals
        .retain(|row| row.type_id != Some(71021) || row.country_code.as_deref() != Some("US"));
    assert_lookup_gap(map(&sample), "VehicleHasManuals", GapKind::Missing, None);
}

#[test]
fn unavailable_and_ambiguous_topic_results_produce_lookup_gaps() {
    let mut sample = fixture();
    english_list(&mut sample).groups = Some(vec![]);
    assert_lookup_gap(map(&sample), "ManualList.ItemMpId", GapKind::Missing, None);

    let mut sample = fixture();
    item(&mut sample, ITEM_ID).item_mp_id = Some(999);
    assert_lookup_gap(map(&sample), "ManualList.ItemMpId", GapKind::Missing, None);

    let mut sample = fixture();
    item(&mut sample, 42).item_mp_id = None;
    assert_lookup_gap(
        map(&sample),
        "ManualList.ItemMpId",
        GapKind::Unresolved,
        None,
    );

    for locked in [Some(true), None] {
        let mut sample = fixture();
        item(&mut sample, ITEM_ID).is_locked = locked;
        assert_lookup_gap(
            map(&sample),
            "ManualList.IsLocked",
            GapKind::Unresolved,
            None,
        );
    }
    for manuals in [None, Some(vec![])] {
        let mut sample = fixture();
        item(&mut sample, ITEM_ID).manuals = manuals;
        assert_lookup_gap(map(&sample), "ManualList.Manuals", GapKind::Missing, None);
    }

    let mut sample = fixture();
    linked_manual(item(&mut sample, 42)).manual_id = Some(6031);
    assert_lookup_gap(
        map(&sample),
        "ManualList.ManualId",
        GapKind::Unresolved,
        Some(MANUAL_URL),
    );

    let mut sample = fixture();
    let alternative = linked_manual(item(&mut fixture(), 42)).clone();
    item(&mut sample, ITEM_ID)
        .manuals
        .as_mut()
        .unwrap()
        .push(alternative);
    assert_lookup_gap(
        map(&sample),
        "ManualList.Manuals",
        GapKind::Unresolved,
        None,
    );
}

#[test]
fn missing_topic_tree_data_leaves_the_selection_unresolved() {
    let mut missing_groups = fixture();
    english_list(&mut missing_groups).groups = None;
    let mut missing_subgroups = fixture();
    english_list(&mut missing_subgroups)
        .groups
        .as_mut()
        .unwrap()
        .push(MainGroup { sub_groups: None });
    let mut missing_items = fixture();
    english_list(&mut missing_items)
        .groups
        .as_mut()
        .unwrap()
        .push(MainGroup {
            sub_groups: Some(vec![SubGroup { item_mps: None }]),
        });
    for sample in [missing_groups, missing_subgroups, missing_items] {
        let gap = map(&sample).unwrap_err();
        assert_eq!(gap.field, "ManualList");
        assert_eq!(gap.kind, GapKind::Unresolved);
        assert_eq!(
            gap.reason,
            "The TecRMI topic tree is incomplete, so the requested topic cannot be confirmed."
        );
    }
}

#[test]
fn localized_list_and_html_cannot_fall_back_to_other_results() {
    let change_axis: [fn(&mut LocaleKey); 3] = [
        |key| key.type_id = Some(71999),
        |key| key.country_code = Some("GB".into()),
        |key| key.language_code = Some("de".into()),
    ];
    for change in change_axis {
        let mut sample = fixture();
        change(&mut english_list(&mut sample).key);
        assert_lookup_gap(map(&sample), "ManualList", GapKind::Missing, None);

        let mut sample = fixture();
        change(&mut body(&mut sample).key);
        assert_lookup_gap(
            map(&sample),
            "ManualHtml",
            GapKind::Missing,
            Some(MANUAL_URL),
        );
    }

    let mut sample = fixture();
    sample
        .manual_list
        .iter_mut()
        .find(|list| list.key.language_code.as_deref() == Some("fr"))
        .unwrap()
        .key
        .language_code = None;
    assert_lookup_gap(map(&sample), "ManualList", GapKind::Unresolved, None);

    let mut sample = fixture();
    sample
        .manual_html
        .iter_mut()
        .find(|row| row.key.type_id == Some(71022))
        .unwrap()
        .key
        .type_id = None;
    assert_lookup_gap(
        map(&sample),
        "ManualHtml",
        GapKind::Unresolved,
        Some(MANUAL_URL),
    );
}

#[test]
fn missing_html_body_has_a_cited_gap() {
    for html in [None, Some(" \n ".into())] {
        let mut sample = fixture();
        body(&mut sample).html = html;
        assert_lookup_gap(
            map(&sample),
            "ManualHtml",
            GapKind::Missing,
            Some(MANUAL_URL),
        );
    }
}

#[test]
fn well_formed_html_must_have_exactly_one_procedure_article() {
    let mut sample = fixture();
    assert!(map(&sample).unwrap().complete_record().is_some());
    let original = body(&mut sample).html.clone().unwrap();
    for (marker, replacement) in [
        ("<article data-procedure>", "<article>"),
        (
            "</article>",
            "</article><article data-procedure><h1>Second procedure</h1></article>",
        ),
    ] {
        assert!(original.contains(marker), "fixture article marker missing");
        let html = original.replacen(marker, replacement, 1);
        let parsed = Html::parse_document(&html);
        assert!(parsed.errors.is_empty(), "{:?}", parsed.errors);
        body(&mut sample).html = Some(html);
        let gap = map(&sample).unwrap_err();
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML does not contain a unique procedure article."
        );
    }
}

#[test]
fn missing_provenance_is_not_invented_from_the_html() {
    let mut sample = fixture();
    let manual = &mut item(&mut sample, ITEM_ID).manuals.as_mut().unwrap()[0];
    manual.revision = None;
    manual.citation = None;
    manual.original_oem = None;
    let html = body(&mut sample).html.as_mut().unwrap();
    let article_start = html.find("<article").expect("fixture procedure article");
    html.insert_str(
        article_start + "<article".len(),
        " data-revision=\"unverified\"",
    );
    let parsed = Html::parse_document(html);
    let article = Selector::parse("article[data-procedure]").unwrap();
    assert_eq!(
        parsed
            .select(&article)
            .next()
            .unwrap()
            .attr("data-revision"),
        Some("unverified")
    );
    let candidate = map(&sample).unwrap();
    let provenance = &candidate.procedure().provenance;
    assert_eq!(provenance.document_id.as_deref(), Some("6031"));
    assert_eq!(provenance.revision, None);
    assert_eq!(provenance.original_oem, None);
    assert_eq!(provenance.citation, None);
    for field in ["provenance.revision", "provenance.citation"] {
        assert!(
            candidate
                .gaps()
                .iter()
                .any(|gap| gap.field == field && gap.kind == GapKind::Missing)
        );
    }
    assert!(candidate.complete_record().is_none());
}

#[test]
fn unknown_and_conflicting_manual_links_preserve_the_occurrence() {
    let mut unknown = fixture();
    item(&mut unknown, 42).manuals = Some(Vec::new());
    let mut locked = fixture();
    item(&mut locked, 42).is_locked = Some(true);
    let mut wrong = fixture();
    item(&mut wrong, 42).manuals.as_mut().unwrap().insert(
        0,
        Manual {
            manual_id: Some(9001),
            revision: None,
            citation: Some("https://fixture.invalid/tecrmi/manuals/9001".into()),
            original_oem: None,
        },
    );
    assert!(map(&wrong).unwrap().complete_record().is_some());
    linked_manual(item(&mut wrong, 42)).citation =
        Some("https://fixture.invalid/tecrmi/other".into());
    for sample in [unknown, locked, wrong] {
        let candidate = map(&sample).unwrap();
        let step = &candidate.procedure().steps.as_ref().unwrap()[0];
        let link = &step.links.as_ref().unwrap()[0];
        assert_eq!(link.reference.as_deref(), Some(TARGET_URL));
        assert_eq!(link.citation.as_deref(), Some(LINK_CITATION));
        assert!(link.target.is_none());
        assert!(candidate.gaps().iter().any(|gap| {
            gap.field == "steps[0].links[0].target"
                && gap.kind == GapKind::Unresolved
                && gap.citation.as_deref() == Some(LINK_CITATION)
        }));
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn unknown_sections_and_unsupported_html_are_not_confirmed_empty() {
    let mut sample = fixture();
    let html = body(&mut sample).html.as_mut().unwrap();
    *html = html
        .replace(
            "<ul data-section=\"links\"></ul>\n  <ul data-section=\"completion\">",
            "<ul data-section=\"completion\">",
        )
        .replace(
            "Open the <strong>fixture cover</strong>.",
            "<script>unsafe text</script>",
        );
    let candidate = map(&sample).unwrap();
    assert!(candidate.procedure().links.is_none());
    let step = &candidate.procedure().steps.as_ref().unwrap()[0];
    assert_eq!(step.instruction.as_ref().unwrap().text, None);
    assert!(
        candidate
            .gaps()
            .iter()
            .any(|gap| gap.field == "links" && gap.kind == GapKind::Missing)
    );
    assert!(candidate.complete_record().is_none());
}

fn insert_after(fixture: &mut Fixture, marker: &str, addition: &str) {
    let html = body(fixture).html.as_mut().unwrap();
    let start = html
        .find(marker)
        .expect("fixture markup for the regression case");
    html.insert_str(start + marker.len(), addition);
}

#[test]
fn mixed_tag_duplicate_sections_leave_coverage_gaps() {
    let mut sample = fixture();
    insert_after(
        &mut sample,
        "<ul data-section=\"warnings\"><li>This manual uses synthetic evidence.</li></ul>",
        "<ol data-section=\"warnings\"><li>Additional fixture warning.</li></ol>",
    );
    insert_after(
        &mut sample,
        "<p data-section=\"summary\">Synthetic manual content for the fixture cover &amp; seal.</p>",
        "<div data-section=\"summary\">Alternative fixture summary.</div>",
    );
    insert_after(
        &mut sample,
        "<ul data-section=\"torque\"></ul>",
        "<ol data-section=\"torque\"><li>Fixture torque sequence.</li></ol>",
    );
    insert_after(
        &mut sample,
        "<p data-section=\"instruction\">Open the <strong>fixture cover</strong>.</p>",
        "<div data-section=\"instruction\">Alternative fixture instruction.</div>",
    );
    let candidate = map(&sample).unwrap();
    for field in [
        "warnings",
        "text",
        "steps[0].torque",
        "steps[0].instruction",
    ] {
        assert!(
            candidate
                .gaps()
                .iter()
                .any(|gap| gap.field == field && gap.kind == GapKind::Missing),
            "missing the gap for {field}: {:?}",
            candidate.gaps()
        );
    }
    assert!(candidate.complete_record().is_none());

    let mut nested = fixture();
    insert_after(
        &mut nested,
        "<ul data-section=\"warnings\"><li>This manual uses synthetic evidence.</li></ul>",
        "<aside><ul data-section=\"warnings\"><li>Nested warning.</li></ul></aside>",
    );
    assert_lookup_gap(
        map(&nested),
        "ManualHtml",
        GapKind::Invalid,
        Some(MANUAL_URL),
    );
}

#[test]
fn both_direct_and_nested_anchor_occurrences_require_verified_targets() {
    const UNKNOWN_URL: &str = "https://fixture.invalid/tecrmi/manuals/9000";
    const NESTED_CITATION: &str = "https://fixture.invalid/tecrmi/manuals/6031#nested-manual";
    for (id, url, verified) in [("6032", TARGET_URL, true), ("9000", UNKNOWN_URL, false)] {
        let mut sample = fixture();
        insert_after(
            &mut sample,
            ">Fixture alignment manual</a>",
            &format!(
                "<span><a href=\"{url}\" data-manual-id=\"{id}\" data-citation=\"{NESTED_CITATION}\"><strong>Another</strong> manual reference</a></span>"
            ),
        );
        let candidate = map(&sample).unwrap();
        let step = &candidate.procedure().steps.as_ref().unwrap()[0];
        let [direct, nested] = step.links.as_deref().unwrap() else {
            panic!("both manual links must survive the HTML mapping");
        };
        assert_eq!(direct.reference.as_deref(), Some(TARGET_URL));
        assert_eq!(direct.citation.as_deref(), Some(LINK_CITATION));
        assert_eq!(
            direct.target.as_ref().unwrap().document_id.as_deref(),
            Some("6032")
        );
        assert_eq!(nested.reference.as_deref(), Some(url));
        assert_eq!(nested.citation.as_deref(), Some(NESTED_CITATION));
        if verified {
            assert_eq!(
                nested.target.as_ref().unwrap().document_id.as_deref(),
                Some(id)
            );
            assert!(
                candidate.complete_record().is_some(),
                "{:?}",
                candidate.gaps()
            );
        } else {
            assert!(nested.target.is_none());
            assert!(candidate.gaps().iter().any(|gap| {
                gap.field == "steps[0].links[1].target"
                    && gap.kind == GapKind::Unresolved
                    && gap.citation.as_deref() == Some(NESTED_CITATION)
            }));
            assert!(candidate.complete_record().is_none());
        }
    }
}

#[test]
fn empty_bookmarks_do_not_create_link_occurrences() {
    let mut sample = fixture();
    insert_after(
        &mut sample,
        ">Fixture alignment manual</a>",
        "<a id=\"reference-bookmark\"></a><a name=\"legacy-bookmark\"> </a></li><li><a id=\"bookmark-row\"></a>",
    );
    let candidate = map(&sample).unwrap();
    let links = candidate.procedure().steps.as_ref().unwrap()[0]
        .links
        .as_ref()
        .unwrap();
    assert_eq!(links.len(), 1);
    assert_eq!(links[0].reference.as_deref(), Some(TARGET_URL));
    assert_eq!(
        links[0].target.as_ref().unwrap().document_id.as_deref(),
        Some("6032")
    );
    assert!(candidate.complete_record().is_some());
}

#[test]
fn visible_content_in_link_rows_must_belong_to_a_link_label() {
    for extra in [
        "Tighten the fixture fastener.",
        "<p>Tighten the fixture fastener.</p>",
        "<span>Tighten the fixture fastener.</span>",
        "<a id=\"misleading-bookmark\">Tighten the fixture fastener.</a>",
    ] {
        let mut sample = fixture();
        insert_after(&mut sample, ">Fixture alignment manual</a>", extra);
        let Err(gap) = map(&sample) else {
            panic!("unmapped link-row content reached shared intake");
        };
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML has unsupported content in a links row."
        );
    }
}

#[test]
fn marked_manual_links_outside_link_rows_are_reported() {
    for marker in [
        "<h1>Fixture cover procedure</h1>",
        "<p data-section=\"instruction\">Open the <strong>fixture cover</strong>.</p>",
    ] {
        let mut sample = fixture();
        insert_after(
            &mut sample,
            marker,
            "<a href=\"https://fixture.invalid/tecrmi/manuals/9000\" data-manual-id=\"9000\">Another manual</a>",
        );
        let gap = map(&sample).unwrap_err();
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML has a link outside a supported links row."
        );
    }
}

#[test]
fn cited_link_without_a_manual_id_requires_a_supported_link_row() {
    const CITATION: &str = "https://fixture.invalid/tecrmi/manuals/6031#other-ref";
    let anchor =
        format!("<a href=\"{TARGET_URL}\" data-citation=\"{CITATION}\">Another reference</a>");
    let mut in_row = fixture();
    insert_after(&mut in_row, ">Fixture alignment manual</a>", &anchor);
    let candidate = map(&in_row).unwrap();
    let step = &candidate.procedure().steps.as_ref().unwrap()[0];
    let link = &step.links.as_ref().unwrap()[1];
    assert_eq!(link.reference.as_deref(), Some(TARGET_URL));
    assert_eq!(link.citation.as_deref(), Some(CITATION));
    assert!(link.target.is_none());
    assert!(candidate.complete_record().is_none());

    let mut outside_row = fixture();
    insert_after(
        &mut outside_row,
        "<h1>Fixture cover procedure</h1>",
        &anchor,
    );
    let Err(gap) = map(&outside_row) else {
        panic!("cited reference outside a supported links row was discarded");
    };
    assert_eq!(gap.field, "ManualHtml");
    assert_eq!(gap.kind, GapKind::Invalid);
    assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
    assert_eq!(
        gap.reason,
        "The TecRMI HTML has a link outside a supported links row."
    );
}

#[test]
fn inactive_template_content_cannot_supply_a_link_or_a_procedure() {
    let anchor = format!(
        "<a href=\"{TARGET_URL}\" data-manual-id=\"6032\" data-citation=\"{LINK_CITATION}\">Fixture alignment manual</a>"
    );
    let template_link = format!("<template>{anchor}</template>");
    for (marker, replacement) in [
        (anchor.as_str(), template_link.as_str()),
        (
            "</article>",
            "</article><template><article data-procedure></article></template>",
        ),
    ] {
        let mut sample = fixture();
        let html = body(&mut sample).html.as_mut().unwrap();
        assert!(html.contains(marker), "fixture template stimulus missing");
        *html = html.replacen(marker, replacement, 1);
        let parsed = Html::parse_document(html);
        assert!(parsed.errors.is_empty(), "{:?}", parsed.errors);
        let Err(gap) = map(&sample) else {
            panic!("inactive template markup reached shared intake");
        };
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML contains an unsupported template."
        );
    }
}

#[test]
fn hidden_or_inert_markup_cannot_supply_procedure_evidence() {
    for (marker, replacement) in [
        ("<li id=\"fixture-open\"", "<li hidden id=\"fixture-open\""),
        ("<article data-procedure>", "<article inert data-procedure>"),
        ("<body>", "<body hidden>"),
    ] {
        let mut sample = fixture();
        let html = body(&mut sample).html.as_mut().unwrap();
        assert!(html.contains(marker), "fixture visibility stimulus missing");
        *html = html.replacen(marker, replacement, 1);
        let Err(gap) = map(&sample) else {
            panic!("hidden or inert markup reached shared intake");
        };
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML uses unsupported visibility controls."
        );
    }
}

#[test]
fn canvas_fallback_cannot_supply_a_link_or_a_procedure() {
    let anchor = format!(
        "<a href=\"{TARGET_URL}\" data-manual-id=\"6032\" data-citation=\"{LINK_CITATION}\">Fixture alignment manual</a>"
    );
    let mut nested_link = fixture();
    let html = body(&mut nested_link).html.as_mut().unwrap();
    assert!(html.contains(&anchor), "fixture alignment anchor missing");
    *html = html.replacen(&anchor, &format!("<canvas>{anchor}</canvas>"), 1);

    let mut nested_article = fixture();
    let html = body(&mut nested_article).html.as_mut().unwrap();
    assert!(html.contains("<article data-procedure>") && html.contains("</article>"));
    *html = html
        .replace(
            "<article data-procedure>",
            "<canvas><article data-procedure>",
        )
        .replace("</article>", "</article></canvas>");

    for mut sample in [nested_link, nested_article] {
        let parsed = Html::parse_document(body(&mut sample).html.as_ref().unwrap());
        assert!(parsed.errors.is_empty(), "{:?}", parsed.errors);
        let Err(gap) = map(&sample) else {
            panic!("canvas fallback reached shared intake");
        };
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML uses unsupported visibility controls."
        );
    }
}

#[test]
fn svg_definitions_cannot_supply_a_link_or_a_procedure() {
    let anchor = format!(
        "<a href=\"{TARGET_URL}\" data-manual-id=\"6032\" data-citation=\"{LINK_CITATION}\">Fixture alignment manual</a>"
    );
    let mut nested_link = fixture();
    let html = body(&mut nested_link).html.as_mut().unwrap();
    assert!(html.contains(&anchor));
    *html = html.replacen(&anchor, &format!("<svg><defs>{anchor}</defs></svg>"), 1);

    let mut nested_article = fixture();
    let html = body(&mut nested_article).html.as_mut().unwrap();
    assert!(html.contains("<article data-procedure>") && html.contains("</article>"));
    *html = html
        .replace(
            "<article data-procedure>",
            "<svg><defs><foreignObject><article data-procedure>",
        )
        .replace("</article>", "</article></foreignObject></defs></svg>");

    for mut sample in [nested_link, nested_article] {
        let parsed = Html::parse_document(body(&mut sample).html.as_ref().unwrap());
        assert!(parsed.errors.is_empty(), "{:?}", parsed.errors);
        let gap = map(&sample).unwrap_err();
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML uses unsupported visibility controls."
        );
    }
}

#[test]
fn procedure_article_must_be_a_direct_child_of_the_html_body() {
    let mut sample = fixture();
    let html = body(&mut sample).html.as_mut().unwrap();
    assert!(html.contains("<article data-procedure>") && html.contains("</article>"));
    *html = html
        .replace(
            "<article data-procedure>",
            "<datalist><article data-procedure>",
        )
        .replace("</article>", "</article></datalist>");
    let parsed = Html::parse_document(html);
    assert!(parsed.errors.is_empty(), "{:?}", parsed.errors);
    let selector = Selector::parse("datalist > article[data-procedure]").unwrap();
    assert_eq!(parsed.select(&selector).count(), 1);

    let Err(gap) = map(&sample) else {
        panic!("a procedure article nested in datalist reached shared intake");
    };
    assert_eq!(gap.field, "ManualHtml");
    assert_eq!(gap.kind, GapKind::Invalid);
    assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
    assert_eq!(
        gap.reason,
        "The TecRMI procedure article must be a direct child of the HTML body."
    );
}

#[test]
fn marked_sections_outside_the_procedure_article_do_not_supply_evidence() {
    let mut sample = fixture();
    insert_after(
        &mut sample,
        "</article>",
        "<ul data-section=\"warnings\"><li>Unrelated fixture warning.</li></ul>",
    );
    let candidate = map(&sample).unwrap();
    let record = candidate.complete_record().unwrap();
    let [warning] = record.procedure.warnings.as_deref().unwrap() else {
        panic!("expected only the warning from the procedure article");
    };
    assert_eq!(
        warning.text.as_deref(),
        Some("This manual uses synthetic evidence.")
    );
}

#[test]
fn visible_article_content_outside_supported_sections_is_reported() {
    for extra in [
        "<ol><li>Tighten the fixture fastener.</li></ol>",
        "<p>Tighten the fixture fastener.</p>",
        "Tighten the fixture fastener.",
    ] {
        let mut sample = fixture();
        insert_after(&mut sample, "</ol>", extra);
        let Err(gap) = map(&sample) else {
            panic!("unmapped article content reached shared intake");
        };
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML has article content outside a supported section."
        );
    }
}

#[test]
fn visible_step_content_outside_supported_sections_is_reported() {
    for extra in [
        "Tighten the fixture fastener.",
        "<p>Tighten the fixture fastener.</p>",
    ] {
        let mut sample = fixture();
        insert_after(
            &mut sample,
            "<p data-section=\"instruction\">Open the <strong>fixture cover</strong>.</p>",
            extra,
        );
        let Err(gap) = map(&sample) else {
            panic!("visible step content outside a supported section was discarded");
        };
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(
            gap.reason,
            "The TecRMI HTML has step content outside a supported section."
        );
    }
}

#[test]
fn html_duplicate_attributes_are_rejected_before_mapping_the_recovered_dom() {
    for (marker, duplicate) in [
        ("data-manual-id=\"6032\"", " data-manual-id=\"9000\""),
        ("data-section=\"warnings\"", " data-section=\"tools\""),
    ] {
        let mut sample = fixture();
        insert_after(&mut sample, marker, duplicate);
        let Err(gap) = map(&sample) else {
            panic!("parser recovery hid a conflicting fixture attribute: {duplicate}");
        };
        assert_eq!(gap.field, "ManualHtml");
        assert_eq!(gap.kind, GapKind::Invalid);
        assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
        assert_eq!(gap.reason, "The TecRMI HTML contains malformed markup.");
    }
}

#[test]
fn language_diagnostic_identifies_the_malformed_input() {
    let gap = fixture()
        .map(
            &scope(),
            &variant(Some("RMI-FIXTURE-A")),
            "en-US",
            OPERATION,
        )
        .unwrap_err();
    assert_eq!(gap.field, "LanguageCode");
    assert_eq!(gap.kind, GapKind::Invalid);
    assert_eq!(gap.reason, "TecRMI requires a two-letter language code.");
    assert_eq!(
        gap.next_action,
        "Choose a supported two-letter code such as en."
    );
}

#[test]
fn html_size_limit_rejects_an_oversized_otherwise_valid_manual() {
    let mut sample = fixture();
    let html = body(&mut sample).html.as_mut().unwrap();
    let padding = MAX_PROCEDURE_JSON_BYTES.checked_sub(html.len()).unwrap();
    html.push_str(&" ".repeat(padding));
    assert!(map(&sample).unwrap().complete_record().is_some());

    body(&mut sample).html.as_mut().unwrap().push(' ');
    let gap = map(&sample).unwrap_err();
    assert_eq!(gap.field, "ManualHtml");
    assert_eq!(gap.kind, GapKind::Invalid);
    assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
    assert_eq!(
        gap.reason,
        "The TecRMI HTML exceeds the fixture input size limit."
    );
}

#[test]
fn escaped_canonical_json_must_fit_the_approved_file_limit() {
    for (quote_count, fits) in [(1000, true), (1500, false)] {
        let mut sample = fixture();
        let rows = format!("<li>{}</li>", "\"".repeat(quote_count)).repeat(100);
        for marker in [
            "<li>This manual uses synthetic evidence.</li>",
            "<li>Fixture hand tool.</li>",
        ] {
            insert_after(&mut sample, marker, &rows);
        }
        assert!(body(&mut sample).html.as_ref().unwrap().len() < MAX_PROCEDURE_JSON_BYTES);
        let result = map(&sample);
        if fits {
            let candidate = result.unwrap();
            assert!(
                candidate.complete_record().is_some(),
                "{:?}",
                candidate.gaps()
            );
            let bytes = serde_json::to_vec(candidate.procedure()).unwrap();
            assert!(decode_json(&bytes).is_ok());
        } else {
            let Err(gap) = result else {
                panic!("oversized canonical approval file was accepted");
            };
            assert_eq!(gap.field, "ApprovedImportFile");
            assert_eq!(gap.kind, GapKind::Invalid);
            assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
            assert!(
                gap.reason.contains(&format!(
                    "exceeds the {MAX_PROCEDURE_JSON_BYTES}-byte limit"
                )),
                "{}",
                gap.reason
            );
        }
    }
}

#[test]
fn approved_file_rejects_decoded_nul_but_keeps_printable_escapes() {
    let mut sample = fixture();
    let printable = r"Fixture\u0000Manufacturer";
    item(&mut sample, ITEM_ID).manuals.as_mut().unwrap()[0].original_oem = Some(printable.into());
    let candidate = map(&sample).unwrap();
    assert!(candidate.complete_record().is_some());
    assert_eq!(
        candidate.procedure().provenance.original_oem.as_deref(),
        Some(printable)
    );

    item(&mut sample, ITEM_ID).manuals.as_mut().unwrap()[0].original_oem =
        Some("Fixture\0Manufacturer".into());
    let Err(gap) = map(&sample) else {
        panic!("decoded null character reached shared intake");
    };
    assert_eq!(gap.field, "ApprovedImportFile");
    assert_eq!(gap.kind, GapKind::Invalid);
    assert_eq!(gap.citation.as_deref(), Some(MANUAL_URL));
    assert!(
        gap.reason.contains("contains a null character"),
        "{}",
        gap.reason
    );
}

fn repeat_topic(sample: &mut Fixture, item_id: u32, edit: impl FnOnce(&mut Item)) {
    let (subgroups, mut repeat) = english_list(sample)
        .groups
        .as_mut()
        .unwrap()
        .iter_mut()
        .find_map(|group| {
            let subgroups = group.sub_groups.as_mut()?;
            let repeat = subgroups
                .iter()
                .flat_map(|subgroup| subgroup.item_mps.iter().flatten())
                .find(|item| item.item_mp_id == Some(item_id))?
                .clone();
            Some((subgroups, repeat))
        })
        .expect("fixture group containing the topic");
    edit(&mut repeat);
    subgroups.push(SubGroup {
        item_mps: Some(vec![repeat]),
    });
}

#[test]
fn identical_known_topics_can_repeat_in_multiple_subgroups() {
    for item_id in [ITEM_ID, 42] {
        let mut sample = fixture();
        for group in english_list(&mut sample).groups.as_mut().unwrap() {
            group.sub_groups.as_mut().unwrap().insert(
                0,
                SubGroup {
                    item_mps: Some(vec![]),
                },
            );
        }
        repeat_topic(&mut sample, item_id, |_| {});
        let candidate = map(&sample).unwrap();
        assert!(
            candidate.complete_record().is_some(),
            "{:?}",
            candidate.gaps()
        );
        let links = candidate.procedure().steps.as_ref().unwrap()[0]
            .links
            .as_ref()
            .unwrap();
        assert_eq!(
            links[0].target.as_ref().unwrap().citation.as_deref(),
            Some(TARGET_URL)
        );
    }
}

#[test]
fn reordered_linked_topic_placements_require_matching_manual_metadata() {
    for conflicting in [false, true] {
        let mut sample = fixture();
        item(&mut sample, 42).manuals.as_mut().unwrap().insert(
            0,
            Manual {
                manual_id: Some(9000),
                revision: None,
                citation: Some("https://fixture.invalid/tecrmi/manuals/9000".into()),
                original_oem: None,
            },
        );
        repeat_topic(&mut sample, 42, |item| {
            if conflicting {
                linked_manual(item).citation =
                    Some("https://fixture.invalid/tecrmi/other/6032".into());
            }
            item.manuals.as_mut().unwrap().reverse();
        });
        let candidate = map(&sample).unwrap();
        if conflicting {
            assert!(candidate.gaps().iter().any(|gap| {
                gap.field == "steps[0].links[0].target" && gap.kind == GapKind::Unresolved
            }));
            assert!(candidate.complete_record().is_none());
        } else {
            assert!(
                candidate.complete_record().is_some(),
                "{:?}",
                candidate.gaps()
            );
            let step = &candidate.procedure().steps.as_ref().unwrap()[0];
            let link = &step.links.as_ref().unwrap()[0];
            assert_eq!(
                link.target.as_ref().unwrap().citation.as_deref(),
                Some(TARGET_URL)
            );
        }
    }
}

#[test]
fn conflicting_or_unkeyed_topic_placements_remain_unresolved() {
    let mut conflicting_source = fixture();
    repeat_topic(&mut conflicting_source, ITEM_ID, |item| {
        item.is_locked = Some(true)
    });
    assert_lookup_gap(
        map(&conflicting_source),
        "ManualList.ItemMpId",
        GapKind::Unresolved,
        None,
    );
    let mut unkeyed = fixture();
    repeat_topic(&mut unkeyed, ITEM_ID, |item| item.item_mp_id = None);
    assert_lookup_gap(
        map(&unkeyed),
        "ManualList.ItemMpId",
        GapKind::Unresolved,
        None,
    );

    let mut unkeyed_manual = fixture();
    item(&mut unkeyed_manual, ITEM_ID).manuals.as_mut().unwrap()[0].manual_id = None;
    repeat_topic(&mut unkeyed_manual, ITEM_ID, |_| {});
    assert_lookup_gap(
        map(&unkeyed_manual),
        "ManualList.ItemMpId",
        GapKind::Unresolved,
        None,
    );

    let mut conflicting_target = fixture();
    repeat_topic(&mut conflicting_target, 42, |item| {
        linked_manual(item).manual_id = Some(9000);
    });
    let candidate = map(&conflicting_target).unwrap();
    assert!(
        candidate.gaps().iter().any(|gap| {
            gap.field == "steps[0].links[0].target" && gap.kind == GapKind::Unresolved
        })
    );
    assert!(candidate.complete_record().is_none());
}
