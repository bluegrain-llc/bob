---
version: 1
slug: "design-system-review-index-html"
primary_target: "design/system-review/index.html"
related_targets: ["design/system-review/app.js","design/system-review/styles.css"]
---

# GarageAid UI consistency proposal
Mode: Operate. A browser review of native Android pages, with a page index, evidence-backed before views, proposed after views, and a separate principles page. Synthetic workshop data and simulated actions are identified outside the app. Current Android source wins over older browser prototypes. The owner requests a draft and LAN server; native implementation is outside this deliverable.

## Direction contract
THESIS: Every page has one task and the same small family of rows, fields and icon actions, inherited from Configuration and Cars.
OWN-WORLD: Preserve GarageAid cobalt/slate Material roles, Roboto/system typography, quiet grouped settings rows and compact active-first car records. Controls use 48dp targets and 24dp icons. Keep the existing native top bar and its title, Back, microphone, settings and pin behavior in place.
STORY: Choose a page, inspect its current evidence and proposed replacement, read what moves and where, then navigate the proposed flow. A principles view explains the shared sizes and hints.
FIRST VIEWPORT: Review index at left; chosen page purpose and two equal before/after device frames at right. Current screenshots are labeled native captures; other before screens are explicitly source reconstructions. The signature is a paired page comparison with each removed item assigned a focused destination.
FORM: seed: none (pinned), “based of main configuration screen and car UI”, “buttons should not have text only hints”, “each page should be one purpose”, “keep top bar in place as is”. This extends settled product surfaces and their visual grammar, without a new world or concept tournament.
FINISH: unreviewed and undocumented is unfinished; this build ends with the finish review, the verdict, DESIGN.md, and every shipping raster carrying its provenance.

Keep root DESIGN.md and its sidecar as the native design authority; record draft-only component decisions in docs/design/ui-unification.md. The owner's subsequent explicit request to instill the single-access-button rule authorizes adding that binding design target to the root guides, without claiming native implementation. Preserve the binding setup/camera contract, local consent, no replay during fallback, preconfigured backend access and truthful per-ECU diagnostic evidence. Uniform sizes are component defaults that grow with text, not fixed heights that clip. Labeled navigation rows and field labels are content; action buttons are icon-only. Browser controls cannot grant Android access or connect hardware.

## Finish evidence — 2026-12-10
Delivered 87 browser proposal pages with purpose/before/proposed/move notes and a shared-principles view. Current Android source governs; 17 before views use native captures, remaining views are labeled source reconstructions. Root PRODUCT.md, DESIGN.md, sidecar and Android source are unchanged. Draft dimensions and full inventory are documented in docs/design/ui-unification.md. The public-only server is running on 0.0.0.0:19091; both 192.168.0.100 and .101 returned HTTP200.

Code-led browser verification: 348 page/width renders at320/390/768/1440 and174 dark/larger-text renders at320/768 passed overflow and JS checks. Interaction checks cover retained drafts/fallback, consent denial, name suggestions, guide branches, Personal navigation, explicit recording, history retention and longpress hint suppression. Required phone/desktop screenshots are under .impeccable/review/system-review/. Firstviewport checks pass51%mobile/76%desktop. All18 public rasters retain provenance; no raster generated or replaced.

The specialized finish reviewer was unavailable; a fresh independent agent used the degraded rubric. Initial disposition fix identified Client-before duplicate proposed links and missing inherited Cars selected styling. One batch corrected both, with paired and mobile-before recaptures. Verdict disposition ship scores those two findings resolved and reports no visible correction-batch regressions; its scope is the scored fixes, not a new whole-surface approval. No native build, installation, TalkBack or hardware behavior is claimed by this proposal.


## Owner follow-up — unified device access
The owner requires one stateful access button for each microphone, camera, selected USB device and Bluetooth access requirement, then explicitly requested that this rule be instilled into the design guides. DESIGN.md, onboarding binding rule 14, AGENTS.md and the design sidecar now carry it. This update supersedes the earlier root-files-unchanged statement only for this interaction rule; native source remains unchanged.

The browser principles and Permissions, Camera, Camera recovery, Microphone check, microphone setup, Bluetooth access and USB access examples share one access-row component. It demonstrates Configured, Access needed and Cannot verify access with one 48px icon action. System handoff is explicitly a preview and consent remains deliberate. Selected USB attachment access does not imply universal access; Bluetooth permission does not imply pairing or vehicle communication.

Focused Chromium interaction checks passed 84 state/width renders across seven relevant pages at 320/390/768/1440, including dark and enlarged text at 320, single-control counts, explicit simulated system consent, unknown state honesty, denial retaining camera draft, recording locks, overflow and JavaScript errors. These are browser checks, not physical Android permission or TalkBack verification. Skill captures under .impeccable/review/system-review/single-access-* include desktop/mobile, verified and unknown states. No raster assets were generated or replaced.


The focused independent finish review initially returned `fix` for inconsistent
adjacent access-status copy and onboarding's blanket native-implementation claim.
One correction batch centralized all access descriptions on the three-state
status function, removed static microphone denial text, and qualified the native
implementation notes. Twelve targeted copy checks and the 84 state/width renders
passed. Supplemental skill captures show configured microphone and unknown
camera/setup-summary states. The general reviewer substituted for the unavailable
specialized Impeccable finish reviewer; its final disposition was `ship`, limited
to the two scored fixes, with no correction-batch regressions identified.


## Owner correction — onboarding separation
Keep first-run onboarding separate from regular UI. The browser review now has separate Regular UI (81 pages plus principles) and Onboarding (6 steps) inventories, pickers and previous/next sequences. Existing setup-access links open the onboarding context. Shared access controls do not remove onboarding consent steps or fold them into daily settings. The guide's own header, progress and resumable illustrated flow remain intact. This supersedes any suggestion to merge the microphone onboarding step into regular voice configuration.
