use super::{
    CoverageGap, GapKind, ProviderProcedure, Restriction, SourcedText, SupportLink,
    TighteningSequence,
    decode::{MAX_COLLECTION_ITEMS, MAX_TIGHTENING_PASSES, MAX_TORQUE_SEQUENCES},
};
use crate::{
    evidence::{
        MAX_CITATION_BYTES, MAX_SOURCED_TEXT_BYTES, MAX_SUMMARY_BODY_BYTES, MAX_SUMMARY_STEPS,
        MAX_SUMMARY_TITLE_BYTES, valid_text,
    },
    http_url,
};
use std::collections::BTreeSet;

const MAX_DETAILED_GAPS: usize = 128;

pub(crate) struct Validation<'a> {
    pub gaps: Vec<CoverageGap>,
    document_citation: Option<&'a str>,
    torque_representatives: usize,
    keep_next_torque_gap: bool,
}

impl<'a> Validation<'a> {
    pub fn new(document_citation: Option<&'a str>) -> Self {
        Self {
            gaps: Vec::new(),
            document_citation: document_citation.filter(|url| http_url(url)),
            torque_representatives: 0,
            keep_next_torque_gap: false,
        }
    }

    pub fn add(
        &mut self,
        field: impl Into<String>,
        kind: GapKind,
        reason: impl Into<String>,
        next_action: &str,
        citation: Option<&str>,
    ) {
        let representative = std::mem::take(&mut self.keep_next_torque_gap);
        let full = self.gaps.len() >= MAX_DETAILED_GAPS;
        if self.gaps.len() == MAX_DETAILED_GAPS {
            self.note_omitted();
        }
        if full && !representative {
            return;
        }
        let gap = CoverageGap {
            field: field.into(),
            kind,
            reason: reason.into(),
            next_action: next_action.into(),
            citation: citation
                .filter(|url| http_url(url))
                .or(self.document_citation)
                .map(str::to_owned),
        };
        if representative {
            // Keep one torque gap per step ahead of replaceable details.
            if full {
                self.gaps.remove(MAX_DETAILED_GAPS - 1);
            }
            self.gaps.insert(self.torque_representatives, gap);
            self.torque_representatives += 1;
        } else {
            self.gaps.push(gap);
        }
    }

    fn note_omitted(&mut self) {
        self.gaps.push(CoverageGap {
            field: "procedure".into(),
            kind: GapKind::Unresolved,
            reason: "Additional coverage gaps were omitted from this review.".into(),
            next_action: "Resolve the listed gaps and run intake again.".into(),
            citation: self.document_citation.map(str::to_owned),
        });
    }

    pub fn applicability_summary(
        &mut self,
        kind: GapKind,
        reason: impl Into<String>,
        next_action: &str,
    ) {
        self.prioritize_applicability(|v| v.add("applicability", kind, reason, next_action, None));
    }

    /// Give applicability gaps room before procedure validation reserves torque gaps.
    pub fn prioritize_applicability(&mut self, report: impl FnOnce(&mut Self)) {
        debug_assert_eq!(self.torque_representatives, 0);
        let earlier = std::mem::take(&mut self.gaps);
        report(self);
        let room = MAX_DETAILED_GAPS.saturating_sub(self.gaps.len());
        let omitted = earlier.len() > room;
        self.gaps.extend(earlier.into_iter().take(room));
        if omitted && self.gaps.len() == MAX_DETAILED_GAPS {
            self.note_omitted();
        }
    }

    pub fn collection_limit(
        &mut self,
        field: impl Into<String>,
        limit: usize,
        citation: Option<&str>,
    ) {
        self.add(
            field,
            GapKind::Invalid,
            format!("The evidence collection exceeds the {limit}-item limit."),
            "Review the source to identify distinct records for intake.",
            citation,
        );
    }

    pub fn procedure(&mut self, procedure: &ProviderProcedure) {
        let provenance = &procedure.provenance;
        for (field, value) in [
            ("provenance.document_id", provenance.document_id.as_deref()),
            ("provenance.revision", provenance.revision.as_deref()),
        ] {
            self.text(field, value, 200, None);
        }
        if let Some(oem) = provenance.original_oem.as_deref() {
            self.text("provenance.original_oem", Some(oem), 200, None);
        }
        match provenance.citation.as_deref() {
            None => self.add(
                "provenance.citation",
                GapKind::Missing,
                "The provider document has no citation.",
                "Record the source document’s HTTP or HTTPS link.",
                None,
            ),
            Some(url) if self.document_citation.is_none() => {
                self.invalid_citation("provenance.citation", url, None)
            }
            Some(_) => (),
        }

        for (field, limit, value) in [
            ("title", MAX_SUMMARY_TITLE_BYTES, procedure.title.as_deref()),
            ("text", MAX_SUMMARY_BODY_BYTES, procedure.text.as_deref()),
        ] {
            self.text(field, value, limit, None);
        }

        for (field, items) in [
            ("prerequisites", &procedure.prerequisites),
            ("warnings", &procedure.warnings),
            ("tools", &procedure.tools),
            ("completion_checks", &procedure.completion_checks),
        ] {
            self.list(field, items, None, |v, path, item| {
                v.sourced_text(path, Some(item), None);
            });
        }
        self.list("parts", &procedure.parts, None, |v, path, part| {
            let citation = v.sourced_text(
                &format!("{path}.description"),
                part.description.as_ref(),
                None,
            );
            if let Some(number) = part.part_number.as_deref() {
                v.text(&format!("{path}.part_number"), Some(number), 200, citation);
            }
        });
        self.links("links", &procedure.links, None);

        for (index, application) in procedure
            .applicability
            .iter()
            .filter(|items| items.len() <= MAX_COLLECTION_ITEMS)
            .flatten()
            .enumerate()
        {
            self.citation(
                &format!("applicability[{index}].citation"),
                application.citation.as_deref(),
                None,
            );
        }

        let Some(steps) = &procedure.steps else {
            self.missing_list("steps", None);
            return;
        };
        if !(1..=MAX_SUMMARY_STEPS).contains(&steps.len()) {
            let (reason, action) = if steps.is_empty() {
                (
                    "A procedure must have at least one ordered step.".into(),
                    "Recover the ordered steps from the cited source.",
                )
            } else {
                (
                    format!("The procedure exceeds the {MAX_SUMMARY_STEPS}-step record limit."),
                    "Review the source for a documented operation boundary to split the steps.",
                )
            };
            self.add("steps", GapKind::Invalid, reason, action, None);
            return;
        }

        let mut step_ids = BTreeSet::new();
        for (index, step) in steps.iter().enumerate() {
            let path = format!("steps[{index}]");
            let citation = self.sourced_text(
                &format!("{path}.instruction"),
                step.instruction.as_ref(),
                None,
            );
            let id_path = format!("{path}.id");
            self.text(&id_path, step.id.as_deref(), 200, citation);
            if let Some(id) = &step.id
                && !step_ids.insert(id)
            {
                self.add(
                    id_path,
                    GapKind::Invalid,
                    "More than one step has this identifier.",
                    "Give each step its own stable source identifier.",
                    citation,
                );
            }
            self.links(&format!("{path}.links"), &step.links, citation);
            let torque_path = format!("{path}.torque");
            self.keep_next_torque_gap = true;
            if step
                .torque
                .as_ref()
                .is_some_and(|items| items.len() > MAX_TORQUE_SEQUENCES)
            {
                self.collection_limit(torque_path, MAX_TORQUE_SEQUENCES, citation);
            } else {
                self.list(&torque_path, &step.torque, citation, |v, path, sequence| {
                    v.torque(path, sequence, citation);
                });
            }
            self.keep_next_torque_gap = false;
        }
    }

    fn list<'item, T>(
        &mut self,
        field: &str,
        items: &'item Option<Vec<T>>,
        citation: Option<&str>,
        mut check: impl FnMut(&mut Self, &str, &'item T),
    ) {
        match items {
            Some(items) if items.len() > MAX_COLLECTION_ITEMS => {
                self.collection_limit(field, MAX_COLLECTION_ITEMS, citation)
            }
            Some(items) => {
                for (index, item) in items.iter().enumerate() {
                    if self.can_skip_details() {
                        break;
                    }
                    check(self, &format!("{field}[{index}]"), item);
                }
            }
            None => self.missing_list(field, citation),
        }
    }

    fn missing_list(&mut self, field: &str, citation: Option<&str>) {
        self.add(
            field,
            GapKind::Missing,
            "The source coverage for this field is unknown.",
            "Check the cited source and record the items or confirm that none apply.",
            citation,
        );
    }

    fn can_skip_details(&self) -> bool {
        self.gaps.len() > MAX_DETAILED_GAPS && !self.keep_next_torque_gap
    }

    fn text(&mut self, field: &str, value: Option<&str>, limit: usize, citation: Option<&str>) {
        if !valid_text(value, limit) {
            let (kind, reason) = if value.is_none_or(|text| text.trim().is_empty()) {
                (GapKind::Missing, "Required source text is missing.")
            } else {
                (
                    GapKind::Invalid,
                    "The source text exceeds the supported length.",
                )
            };
            self.add(
                field,
                kind,
                reason,
                "Check the cited source and supply the supported value.",
                citation,
            );
        }
    }

    fn citation<'source>(
        &mut self,
        field: &str,
        url: Option<&'source str>,
        parent: Option<&'source str>,
    ) -> Option<&'source str> {
        match url {
            Some(url) if http_url(url) => Some(url),
            Some(url) => {
                self.invalid_citation(field, url, parent);
                parent
            }
            None => parent,
        }
    }

    fn invalid_citation(&mut self, field: &str, url: &str, parent: Option<&str>) {
        let (reason, action) = if url.len() > MAX_CITATION_BYTES {
            (
                format!("The source citation exceeds the {MAX_CITATION_BYTES}-byte limit."),
                "Record a shorter link that identifies the same source.",
            )
        } else {
            (
                "The citation must be an HTTP or HTTPS URL without credentials.".into(),
                "Record an accessible source citation that contains no credentials.",
            )
        };
        self.add(field, GapKind::Invalid, reason, action, parent);
    }

    fn sourced_text<'source>(
        &mut self,
        path: &str,
        item: Option<&'source SourcedText>,
        parent: Option<&'source str>,
    ) -> Option<&'source str> {
        let Some(item) = item else {
            self.text(path, None, MAX_SOURCED_TEXT_BYTES, parent);
            return parent;
        };
        let citation = self.citation(
            &format!("{path}.citation"),
            item.citation.as_deref(),
            parent,
        );
        self.text(
            &format!("{path}.text"),
            item.text.as_deref(),
            MAX_SOURCED_TEXT_BYTES,
            citation,
        );
        citation
    }

    fn links(&mut self, field: &str, links: &Option<Vec<SupportLink>>, parent: Option<&str>) {
        self.list(field, links, parent, |v, path, link| {
            let citation = v.citation(
                &format!("{path}.citation"),
                link.citation.as_deref(),
                parent,
            );
            if link.kind.is_none() {
                v.add(
                    format!("{path}.kind"),
                    GapKind::Missing,
                    "The type of linked evidence is unknown.",
                    "Confirm whether the source reference points to a procedure or a diagram.",
                    citation,
                );
            }
            v.text(
                &format!("{path}.reference"),
                link.reference.as_deref(),
                2000,
                citation,
            );
            let Some(target) = &link.target else {
                v.add(
                    format!("{path}.target"),
                    GapKind::Unresolved,
                    "The linked procedure or diagram has no verified target.",
                    "Resolve the reference to the target document and its citation.",
                    citation,
                );
                return;
            };
            let field = format!("{path}.target.citation");
            let target_citation = if target.citation.is_none() {
                v.add(
                    field,
                    GapKind::Missing,
                    "The linked target has no citation.",
                    "Supply a citation for the linked document or diagram.",
                    citation,
                );
                citation
            } else {
                v.citation(&field, target.citation.as_deref(), citation)
            };
            v.text(
                &format!("{path}.target.document_id"),
                target.document_id.as_deref(),
                200,
                target_citation,
            );
        });
    }

    pub(crate) fn torque(
        &mut self,
        path: &str,
        sequence: &TighteningSequence,
        parent: Option<&str>,
    ) {
        let citation = self.citation(
            &format!("{path}.citation"),
            sequence.citation.as_deref(),
            parent,
        );
        for (field, value) in [
            ("fastener", &sequence.fastener),
            ("location", &sequence.location),
            ("application", &sequence.application),
        ] {
            self.text(&format!("{path}.{field}"), value.as_deref(), 2000, citation);
        }
        self.list(
            &format!("{path}.conditions"),
            &sequence.conditions,
            citation,
            |v, path, item| {
                v.sourced_text(path, Some(item), citation);
            },
        );
        if sequence.replacement.is_none() {
            self.add(
                format!("{path}.replacement"),
                GapKind::Missing,
                "The fastener replacement requirement is unknown.",
                "Verify whether the source permits reuse or requires a new fastener.",
                citation,
            );
        }
        let declared_count = sequence.pass_count.map(usize::from);
        let unsupported_count = declared_count.is_some_and(|count| count > MAX_TIGHTENING_PASSES);
        if unsupported_count {
            self.add(
                format!("{path}.pass_count"),
                GapKind::Invalid,
                format!("The declared tightening pass count exceeds the {MAX_TIGHTENING_PASSES}-pass limit."),
                "Confirm the count in the source. Refer sequences above the import limit for manual review.",
                citation,
            );
        }
        let passes = sequence.passes.as_deref().unwrap_or_default();
        if passes.len() > MAX_TIGHTENING_PASSES {
            self.collection_limit(format!("{path}.passes"), MAX_TIGHTENING_PASSES, citation);
            return;
        }
        if !unsupported_count
            && (passes.is_empty()
                || declared_count != Some(passes.len())
                || passes
                    .iter()
                    .enumerate()
                    .any(|(index, pass)| pass.number.map(usize::from) != Some(index + 1)))
        {
            let action = if declared_count.is_some_and(|count| passes.len() > count) {
                "Verify the source count and identify which captured passes belong to the sequence."
            } else {
                "Confirm the total pass count and recover each numbered pass from the source."
            };
            self.add(
                format!("{path}.passes"),
                GapKind::Unresolved,
                "The tightening sequence does not establish every pass in order.",
                action,
                citation,
            );
        }
        for (index, pass) in passes
            .iter()
            .take(declared_count.unwrap_or(passes.len()))
            .enumerate()
        {
            if self.can_skip_details() {
                break;
            }
            let path = format!("{path}.passes[{index}]");
            let pass_citation = self.citation(
                &format!("{path}.citation"),
                pass.citation.as_deref(),
                citation,
            );
            if pass.action.is_none() {
                self.add(
                    format!("{path}.action"),
                    GapKind::Missing,
                    "The tightening pass direction is unknown.",
                    "Verify whether the source says to tighten or loosen in this pass.",
                    pass_citation,
                );
            }
            let value = pass.value.filter(|value| value.is_finite() && *value > 0.0);
            if value.is_none() {
                self.add(
                    format!("{path}.value"),
                    GapKind::Unresolved,
                    "The tightening pass has no valid measurement.",
                    "Verify the measurement value against the cited source.",
                    pass_citation,
                );
            }
            if matches!(pass.max_value, Restriction::Unknown) {
                self.add(
                    format!("{path}.max_value"),
                    GapKind::Missing,
                    "The upper value of the tightening range is unknown.",
                    "Confirm the upper value from the cited source.",
                    pass_citation,
                );
            } else if pass.max_value.specified().is_some_and(|max| {
                !max.is_finite() || *max <= 0.0 || value.is_some_and(|value| *max < value)
            }) {
                self.add(
                    format!("{path}.max_value"),
                    GapKind::Unresolved,
                    "The tightening pass has an invalid upper measurement.",
                    "Verify the upper value in the source. It must be positive and at least as large as the lower value.",
                    pass_citation,
                );
            }
            if pass.unit.is_none() {
                self.add(
                    format!("{path}.unit"),
                    GapKind::Missing,
                    "The tightening pass unit is unknown.",
                    "Verify the measurement unit against the cited source.",
                    pass_citation,
                );
            }
            if pass
                .fastener_order
                .as_ref()
                .is_some_and(|order| order.len() > MAX_COLLECTION_ITEMS)
            {
                self.collection_limit(
                    format!("{path}.fastener_order"),
                    MAX_COLLECTION_ITEMS,
                    pass_citation,
                );
            } else if pass.fastener_order.as_ref().is_none_or(|order| {
                let unique: BTreeSet<_> = order.iter().collect();
                order.len() != unique.len()
                    || order
                        .iter()
                        .any(|fastener| !valid_text(Some(fastener), 200))
            }) {
                self.add(
                    format!("{path}.fastener_order"),
                    GapKind::Unresolved,
                    "The fastener order is missing or invalid.",
                    "Confirm the source order or record that no order applies.",
                    pass_citation,
                );
            }
        }
    }
}
