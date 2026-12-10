---
version: 1
slug: "design-obd-metrics-index-html"
primary_target: "design/obd-metrics/index.html"
related_targets: ["design/obd-metrics/styles.css","design/obd-metrics/app.js"]
---

# OBD metric views

Mode: Operate. Browser drafts extending GarageAid's existing OBD evidence surface; not shipped Android functionality. Target: workshop users viewing selected standard OBD metrics, focused data and retained sessions. No vehicle profile required.

## Direction contract

THESIS: One metric model, two presentations and two time sources. Selected metrics form a working dashboard; warm-up, fuel/air and electrical screens arrange the same evidence around a task.

OWN-WORLD: Inherit GarageAid's cobalt/slate Material vocabulary, Roboto/system typography, 48px controls, flat rows, 16px tonal containers and light/dark semantic tokens. Daylight workshop use makes light the opening theme; dark is a reviewable alternative.

STORY: Choose metrics, view each as a current value or time graph, switch to a saved session, then inspect the same timestamp across views. Missing samples and unsupported metrics remain explicit.

FIRST VIEWPORT: App bar and source strip, Live / History selector, Selected / Focused navigation, then selected readings with per-metric Current / Graph controls. A persistent acquisition control names the finite read or monitoring action. Signature interaction: moving the history cursor updates every displayed value and graph cursor together. Graphs reveal without decorative entrances; transitions use 140ms deceleration and respect reduced motion.

FORM: seed: none (pinned). The owner specified “generic UIs that shows selected metrics and specialized UIs that show focused data”; “each metric should be able to shown as time graph or as current metric” and “the same from historical data”. This is a precise extension of the established OBD views.

FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance

## Scope and boundaries

- Generic dashboard, selection from the app's 24 standard metrics, metric detail, Warm-up, Fuel & air and Electrical views.
- Independent Current / Graph presentation for each metric. Live snapshot and selectable saved sessions share the same screens. A historical cursor selects a real sample time, never fabricates a value across a gap.
- All readings and sessions are synthetic. No real dongle, AI, permission request, upload or clearing action. Proposed capabilities are clearly separated from shipped native functionality.
- Explicit demo read/start/stop; navigating, changing presentation or restoring a view does not start acquisition. Active monitoring remains visible while viewing history.
- Loading, stale, disconnected, empty, unsupported and per-metric failed states; units, PID/ECU source and timestamps remain inspectable. No invented diagnosis or normal-range claims.
- Local server binds all interfaces and serves only this draft directory, for owner LAN review.

## Documentation

DESIGN.md remains the incumbent authority. No new visual system or token changes are required. Finish records comparison and review evidence here.

## Verification and finish

- Compared the implemented draft with incumbent DESIGN.md: cobalt/slate light and dark roles, Roboto/system hierarchy, flat surfaces, 12/16px browser equivalents of native shapes, 48px minimum controls, page/group spacing and authored vector icons. PRODUCT.md and both system files are preserved. Stronger control outlines and warning tints are local prototype semantics, not a global system revision.
- Browser interaction checks passed independent Current/Graph choices, persistence across generic/focused views, two saved sessions, synchronized historical cursors, sample gaps, 24-metric selection, unsupported and failed replies, explicit finite reads, monitoring across history, Stop and connection recovery. No real adapter or backend is contacted.
- Rendered and checked 320, 390, 768, 1024 and 1440px widths, light/dark themes and doubled text. Screenshots are working evidence under `.impeccable/review/obd-metrics/`. The targeted toolbar check confirms opening-viewport access, reachability after scrolling and reserved space beneath the final content, including enlarged text.
- Ran the web detector once. Its Roboto warning follows the incumbent Android system; the reported side border is an internal segmented-control divider. Radius advisories match the documented native shapes. Remaining palette advisories were supplied to the independent reviewer, which found no material system drift.
- The harness did not expose the shipped reviewer role. A fresh agent used Impeccable's degraded finish-reviewer contract. Its initial disposition was `fix`, with one material issue: acquisition controls appeared below the full metric list. The correction provides a persistent bottom action area and measured content clearance; the catalog retains its own selection footer.
- No shipping rasters: all icons and graphs are code-authored SVG. Screenshots are development evidence, not product assets.
- LAN preview serves only `design/obd-metrics/` on port 19087, bound to all interfaces. Launch command: `python3 -m http.server 19087 --bind 0.0.0.0 --directory design/obd-metrics`. Current host LAN addresses are 192.168.0.100 and 192.168.0.101.
- Final verdict: `ship`. The independent fallback reviewer scored the acquisition-control fix **resolved**, including every required width, dark enlarged text and final-content clearance. This verdict scores that correction; it is not a second whole-surface review. Direction contract discharged with the review, documented incumbent-system comparison and no shipping raster assets.
