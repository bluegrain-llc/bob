---
version: 1
slug: "saved-readings-draft"
primary_target: "design/saved-readings/index.html"
related_targets: ["android/app/src/main/java/com/bluegrain/garageaid/ObdEvidence.kt"]
---

# Saved readings browser draft

Mode: Operate. Owner request: redesign Saved readings and show a draft.
This is an interactive proposal with synthetic records, not a native implementation.

THESIS: Find the right saved record by original car and collection time before
opening its evidence. Separate finite snapshots from metric recordings.

OWN-WORLD: Inherit GarageAid's native cobalt/slate semantic palette, system type,
48dp controls, full-width destination rows and thin dividers. White for a bright
workshop; provide the existing dark palette for dimmer use.

STORY: Browse newest first, configure and apply car/type/date/state filters, open
one record, inspect its source-bounded evidence, and return to the filtered list.
Opening retained data never starts collection or changes the original car.

FIRST VIEWPORT: Saved readings app bar with Back and Filter, then dated groups
of flat rows with original car/year, available time, type, useful content
summary and an explicit interrupted state. No current-car picker or acquisition
controls. The signature is the unchanged car/time/source context carried from a
record into every evidence page. Small windows stack metadata, not swipe columns.
Follow DESIGN.md's binding UI copy rule: no record-count row, fixed-sort caption,
missing-time list placeholder or metadata-explanation footer. Undated records
remain visible after dated groups without a date heading.

FORM: Local extension of the established saved-session list and summary proposed
in design/system-review. Keep its native component language; no new visual world.
Prototype controls outside the app expose dark and empty states. All records are
sample data, labeled in the visible draft notice. No shipping raster assets.

FINISH: Browser inspection at phone, narrow/large text and tablet widths, working
filter/detail/back paths, an independent scoped review, and a direct draft link
from show-to-human. Preserve the incumbent DESIGN.md and native implementation.

## Draft verification

Browser captures under `.impeccable/review/saved-readings-draft/` cover 412px
phone, 840px tablet, dark theme, filters, record details, faults, a saved signal
graph, empty library, no matches, and 320px at 200% text. First-viewport checks
pass and the primary record opens. Interactive checks pass Apply/Cancel/Clear,
every evidence destination, comparison, graph samples, interrupted records,
back navigation and retained original car/time/source context. These are browser
checks of a synthetic draft, not native Android or real-adapter verification.

A fresh general reviewer substituted for the unavailable specialized finish
reviewer. Its material source-continuity finding was fixed in shared record
context; Readiness and Running costs were recaptured. The verdict pass scored
that fix resolved, disposition **ship**, at the scope of that correction.

The draft retains DESIGN.md's cobalt/slate colors, system sans-serif, flat rows,
thin separators and 48px web equivalents of native touch targets. Detector
Roboto and radius/color advisories were assessed against the established app
system. Existing DESIGN.md, its registry, and all native source remain unchanged
by this draft. No shipping raster assets were created.
