# Interactive Cars design drafts

Open the [LAN browser drafts](http://192.168.0.100:19085/)
to compare three compact car workflows. These are browser studies with synthetic
sample data, visibly labelled as simulations. They do not access a phone,
account, camera, microphone or vehicle, and nothing is uploaded.

Open the [Add car draft](http://192.168.0.100:19085/?draft=inline&screen=add)
to start with empty Make, Model, Year, VIN and Notes fields and fixed bottom
**Save car** / **Cancel** controls. `screen=add` works with all three drafts.

| Draft | Interaction | Direct link |
| --- | --- | --- |
| Compact cards | Fixed outlined rows with direct selection, Edit and knowledge controls. | [Cards](https://dkropachev-ai-rig.tail62c9f9.ts.net/garageaid-cars/?draft=inline) |
| Quick list | The same direct actions in a flat roster. | [Quick](https://dkropachev-ai-rig.tail62c9f9.ts.net/garageaid-cars/?draft=quick) |
| Search cars | Filter by make, model, year or VIN, then select or use the row actions. | [Search](https://dkropachev-ai-rig.tail62c9f9.ts.net/garageaid-cars/?draft=focus) |

Wide windows show all three studies together; windows at 1000px or below show
the selected study with a draft switcher. The selected draft stays in the URL.
Each study keeps independent sample cars and selection in browser local storage;
**Reset** restores its starting data after confirmation.

## Workflows and design

Try selecting and clearing a car, add/edit, validation, reviewed sample VIN entry,
knowledge download/update/removal, issue drafting and review, sync consent, and
the empty roster from the car menu. All three studies use fixed, unexpandable
rows, about 64px high at default text size. Metadata shows the year followed by
the full VIN when present, without suffix truncation. They share a line at 390px
with normal text; narrow or larger-text layouts wrap the VIN and let the row grow.
The identity area toggles selection;
separate 48px Edit and knowledge icons provide management access. The selected
row has tonal emphasis and a check, and moves first while other rows keep their
relative order. Selecting it again clears selection. There is no extra selection
chip, unselected row or summary footer. Search filters the roster without opening
a detail page when an identity is selected. Notes and full profile editing stay
on separate screens; editing from a roster returns to that roster.
Scan, Paste and Dictate
use a reviewed sample VIN without requesting device or clipboard access.
Download, sync and issue submission only simulate their results.

Every roster car has one 48px knowledge status control: a file with an arrow
means **Not downloaded**, a clock means **Downloading**, and a check means
**Downloaded**. Its accessible label names the car and state. Selecting the icon
opens a separate **Car knowledge** screen; it never starts a download directly.
The legacy detail preview exposes the same control. The knowledge screen offers explicit
**Download** or **Check updates**, progress with **Cancel download**, package
details, issue reporting and confirmed removal. A simulated transfer can
continue while browsing; saved status stays in local browser data, while an
unfinished transfer does not resume after a reload.

Editors retain bottom **Save car** and **Cancel** controls outside the scrollable
form. Model/Year stack on narrow screens and with larger text. The toolbar offers
dark theme and larger text; reduced-motion preferences are respected. Query
parameters can open example states: `screen=add`, `screen=edit`, `screen=knowledge` or
`screen=issue-review`, with `theme=dark` and `text=large` for review configurations.
The older `screen=details` deep link remains available for review; roster rows
do not navigate there.
Combine them with `draft=inline`, `draft=quick` or `draft=focus`.

Source semantic color roles, Roboto/system type, restrained outlines and
48px app controls were checked against [DESIGN.md](../../DESIGN.md) and the
existing design registry. These code-led studies extend the incumbent native
cobalt/slate Material direction; they do not replace its tokens. The native
[Cars implementation](cars.md) now adopts compact rows, selection toggling,
full VIN metadata, separate editing and a dedicated knowledge view in Compose.
The three browser variants remain simulations: search, sample VIN tools and
simulated transfers do not establish shipped Android behavior or native test
coverage. Their source in `design/cars/` is retained as design evidence. The browser direction contract is
[Cars browser drafts](../../.impeccable/surfaces/design-cars-index-html.md).
No new raster assets are shipped.

## Serving and verification — 2026-12-09

The public HTTPS route `/garageaid-cars/` was verified with HTTP 200 through both
relay IPs. The transient system service `garageaid-cars-drafts` runs as `dkropachev`, listens
on all IPv4 interfaces at port 19085 and serves only `design/cars`, with restart on failure.
The LAN route `http://192.168.0.100:19085/` was also verified with HTTP 200.
The existing Funnel HTTPS 443 configuration retains its other routes.
This transient preview service is separate from Android installation and is not
a shipped app service.

For a local preview, run from the repository root:

```sh
python3 -m http.server 19085 --bind 0.0.0.0 --directory design/cars
```

The compact-row change passed keyboard selection, stable selected-first ordering,
toggle-off, reload persistence, editing/saving and knowledge-download checks in
all three studies. Checks also passed at 320, 390, 768 and 1440px, including 48px
controls, dark theme, larger text and search. Current local generated screenshots
are in `.impeccable/review/cars-compact/`. Independent review returned **ship**,
with no material findings within the compact-row and active-first selection
change, after reviewing all five supplied captures and source. Its local record
is `.impeccable/review/cars-compact/review.md`; this verdict covers that change
only. These are browser checks, not screen-reader or native Android coverage.

The Add car deep link passed browser checks for empty fields, the fixed footer,
validation focus, a valid save and Cancel in all three studies. Local generated
evidence for the full-VIN and Add car changes is in
`.impeccable/review/cars-vin/` and `.impeccable/review/cars-add/`.
Independent review returned **ship**, with no material findings within the
full-VIN and direct Add car refinement. The local generated record is
`.impeccable/review/cars-add/review.md`; this verdict covers that refinement only.

Earlier scoped reviews returned **ship** for the focus repair, knowledge UI and
previous selection-summary refinement. Their local generated records are
`.impeccable/review/cars-browser/final/fix-verdict.md`,
`.impeccable/review/cars-knowledge/review.md` and
`.impeccable/review/cars-selection/review.md`. Those verdicts cover their own
changes and do not establish the latest compact-row behavior. Earlier browser,
keyboard and background-transfer test evidence remains in the corresponding
local `/tmp/garageaid-*.log` and test scripts. The earlier detector's Roboto
warning reflects the binding native identity; radius/color advisories were
retained for reviewer context.
