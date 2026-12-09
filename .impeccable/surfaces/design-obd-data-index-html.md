---
version: 1
slug: "design-obd-data-index-html"
primary_target: "design/obd-data/index.html"
related_targets: ["design/obd-data/app.js","design/obd-data/styles.css"]
---

# OBD evidence view drafts

Operate mode. Browser-only proposals extending GarageAid's shared OBD evidence
views and conversation. Equal emphasis on owners and mechanics, confirmed by the
owner. Seven question-led lenses share selected car, session, ECU and sample.
Owner correction: “car should be already known when obd start working”. Every
OBD session starts in the known car's context; there is no unassigned-car flow.

## Direction contract

THESIS: Make the same observation useful to an owner seeking an explanation and
a mechanic seeking evidence, with one detail switch and explicit coverage.

OWN-WORLD: Inherit GarageAid's cobalt, white/slate tonal surfaces, semantic dark
scheme, system sans-serif, 48px draft targets and quiet Material-inspired rows.
A light workshop canvas supports daylight legibility; dark mode supports dim bays.

STORY: Inspect the session, open fault evidence or a signal group, select a
sample, compare this car's comparable visits and ask about the same evidence.
Standard and OEM data share the known car context; actual support stays conditional.

FIRST VIEWPORT: A review rail outside the app controls evidence state. Audience is
changed inside the app; the known car is read-only, supplied by the prior workflow. Inside the app, the known car header leads into an evidence
summary, fault entry and captured signal rows. The ask action retains focus.

FORM: seed: none (pinned), inherited user specification in
docs/design/obd-shared-views.md: “a graph, a table or ... a dongle UI embedded ...
in dialog” and “guided user to the UI keeping dialog/session going”. Extend that
existing summary/table/graph/conversation surface in the established DESIGN.md
world; the seven question-led lenses are proposals, not approved new directions.
Signature interaction: switch Owner/Mechanic without changing the underlying
evidence; select a chart/table sample and carry it into a scripted conversation.
Brief state transitions respect reduced motion.

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

## Boundaries

All values and devices are synthetic, with visible labels. Read-only simulation:
no native feature change, real connection, upload, provider change or permission.
OEM source preparation never appears as live installed coverage. Costs identify
their method and withhold totals across missing input intervals. Existing
DESIGN.md is preserved; its older Russian-first description is pre-existing
drift superseded for copy by PRODUCT.md. No shipping raster assets are needed.
