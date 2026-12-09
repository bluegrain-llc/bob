'use strict';

const icons = {
  obd: '<path d="M6 5h12l3 12-3 2H6l-3-2Z"/><path d="M8 9v4m4-4v4m4-4v4"/>',
  overview: '<rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/>',
  fault: '<path d="M9 3h6m-3 0v3M6 8h11l3 3v7H6l-3-3v-4h3Zm14 3h2v7h-2M1 10v5"/><path d="m12 10-2 4h4l-2 3"/>',
  signals: '<path d="M3 12h4l3-8 4 16 3-8h4"/>',
  readiness: '<path d="M9 5h11M9 12h11M9 19h11m-17-14 1 1 2-3m-3 9 1 1 2-3m-3 9 1 1 2-3"/>',
  compare: '<path d="M4 5h15m-4-4 4 4-4 4M20 19H5m4-4-4 4 4 4"/>',
  costs: '<rect x="4" y="3" width="12" height="18" rx="2"/><path d="M7 6h6v5H7Zm9 6h2a2 2 0 0 1 2 2v2a1 1 0 0 0 2 0V9l-3-3M2 21h16"/>',
  coverage: '<rect x="8" y="8" width="8" height="8" rx="1"/><path d="M12 8V3m0 18v-5M8 12H3m18 0h-5M5 3h14v18H5Z"/>',
  arrow: '<path d="m9 5 7 7-7 7"/>',
  back: '<path d="m12 5-7 7 7 7M5 12h15"/>',
  chat: '<path d="M4 4h16v12H9l-5 4Z"/><path d="M8 8h8m-8 4h5"/>',
  clock: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
  check: '<circle cx="12" cy="12" r="9"/><path d="m8 12 3 3 5-6"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v6m0-10v.1"/>',
  missing: '<circle cx="12" cy="12" r="9"/><path d="M8 12h8"/>',
  disconnect: '<path d="m3 3 18 18M7 7l-3 3 5 5 3-3m2 2 3-3-4-4m3-4-4 4m-5 5-4 4"/>',
  car: '<path d="m5 9 2-5h10l2 5m-14 0h14l2 4v6H3v-6Zm0 0-2-1m16 1 2-1M3 15h18M7 18v3m10-3v3M6 12h2m8 0h2"/>',
  battery: '<rect x="3" y="6" width="17" height="12" rx="2"/><path d="M20 10h2v4h-2m-13-2h4m-2-2v4m5-2h3"/>',
  source: '<path d="M6 3h9l4 4v14H6Z"/><path d="M14 3v5h5M9 12h7m-7 4h5"/>'
};
const icon = name => `<svg class="icon" aria-hidden="true" viewBox="0 0 24 24">${icons[name] || icons.info}</svg>`;
const $ = selector => document.querySelector(selector);
const views = [
  ['overview', 'Overview'], ['fault', 'Fault evidence'], ['signals', 'Signal workbench'],
  ['readiness', 'Emissions readiness'], ['compare', 'Repair comparison'],
  ['costs', 'Running costs'], ['coverage', 'Coverage & systems']
];
const params = new URLSearchParams(location.search);
const allowed = (key, values, fallback) => values.includes(params.get(key)) ? params.get(key) : fallback;
const state = {
  view: allowed('view', views.map(v => v[0]), 'overview'),
  audience: allowed('audience', ['owner', 'mechanic'], 'owner'),
  vehicle: allowed('vehicle', ['petrol', 'diesel', 'ev'], 'petrol'),
  evidence: allowed('evidence', ['captured', 'stale', 'disconnected', 'unsupported', 'empty', 'mismatch'], 'captured'),
  format: 'graph', group: 'thermal', sample: 8, faultTab: 'stored', compareMode: 'matched',
  costMode: 'complete', price: 1.65, chat: false, monitoring: false, sourceOpen: false
};
if (params.get('theme') === 'dark') document.body.classList.add('dark');

const notes = {
  overview: ['Start with a question', 'A shared entry point for an owner checking a warning and a mechanic opening a diagnostic session.', 'Owner', 'Understand what was observed and which questions remain open.', 'Mechanic', 'Keep ECU identity, source scope and the route into deeper evidence close at hand.'],
  fault: ['A code needs context', 'Bring together the reported fault, its status and a historical snapshot without turning a code into a parts order.', 'Event, not a verdict', 'Stored, pending and permanent codes are different evidence states. None establishes a failed part.', 'Shared evidence', 'Ask from this page and carry the selected status, ECU and frame into the conversation.'],
  signals: ['Follow the symptom', 'A few related signals, a common time axis and a table of the same observations.', 'Time stays honest', 'A missing reading breaks the trace. A sample slider gives touch and keyboard access to exact values.', 'Same sample, two depths', 'Owner copy explains the measurement. Mechanic copy exposes request IDs and source scope.'],
  readiness: ['Completion is its own state', 'A checklist gives every emissions monitor a named state, without collapsing the result into a vehicle health score.', 'Unsupported is not ready', 'Unsupported, incomplete and unknown remain separate. No-data states never become zero.', 'Local rules matter', 'An emissions self-test summary does not predict inspection eligibility without the applicable jurisdiction and vehicle rules.'],
  compare: ['Make change assessable', 'Both visits belong to the already known car. Signal meanings and operating conditions must also be comparable.', 'History for this car', 'Keep visits scoped to the current car, even when the same dongle is used on several vehicles.', 'Show the conditions', 'Matched examples expose RPM and temperature. A mismatch blocks the improvement claim.'],
  costs: ['Show the calculation', 'A trip ledger connects useful consumption data to the owner’s fuel price, with the method and missing inputs exposed.', 'Derived data', 'Trip totals belong to the app’s calculation layer. They are not a universal dongle reading.', 'Evidence before precision', 'The example withholds totals across missing intervals. EV charging costs need their own supported energy inputs.'],
  coverage: ['Availability is evidence', 'Separate an ECU’s supported standard readings from OEM definitions that have only been prepared in a source catalog.', 'Vehicle-specific gates', 'Model selection alone never unlocks an OEM measurement. Fitment, source, adapter route and a valid reply are separate.', 'A useful empty state', 'An electric-car profile does not inherit fuel trims or an invented battery-health reading. Explain the missing read path.']
};

const series = {
  thermal: [
    { name: 'Coolant temperature', owner: 'Temperature reported by the engine controller', request: '0105', unit: '°C', digits: 0, values: [84,85,86,88,89,null,91,92,92] },
    { name: 'Engine speed', owner: 'Engine revolutions each minute', request: '010C', unit: 'rpm', digits: 0, values: [808,812,805,822,817,null,810,806,804] }
  ],
  fuel: [
    { name: 'Short-term fuel trim · B1', owner: 'Immediate fuel adjustment reported by the ECU', request: '0106', unit: '%', digits: 1, values: [14.1,15.6,14.8,16.4,15.6,null,13.3,14.8,14.8] },
    { name: 'Mass airflow', owner: 'Air mass reported at the sensor', request: '0110', unit: 'g/s', digits: 2, values: [3.12,3.24,3.18,3.36,3.22,null,3.18,3.15,3.12] }
  ],
  electrical: [
    { name: 'Control-module voltage', owner: 'Voltage reported at the controller, not an adapter-voltage reading', request: '0142', unit: 'V', digits: 2, values: [14.22,14.24,14.21,14.20,14.18,null,14.23,14.24,14.22] },
    { name: 'Engine speed', owner: 'Engine operating context for this voltage sample', request: '010C', unit: 'rpm', digits: 0, values: [808,812,805,822,817,null,810,806,804] }
  ]
};
const time = i => `10:42:${String(i * 10 % 60).padStart(2, '0')}`.replace('10:42', i >= 6 ? '10:43' : '10:42');
const value = (metric, index = state.sample) => metric.values[index] == null ? 'No sample' : metric.values[index].toLocaleString('en-US', {minimumFractionDigits: metric.digits, maximumFractionDigits: metric.digits});
const vehicleNames = { petrol: '2015 Ford Explorer · petrol', diesel: '2017 Volkswagen Golf · diesel', ev: '2020 Nissan Leaf · electric' };
const sessionIds = { petrol: 'EXPLORER-014', diesel: 'GOLF-008', ev: 'LEAF-003' };
const isMechanic = () => state.audience === 'mechanic';
const pill = (text, tone = '') => `<span class="pill ${tone}">${text}</span>`;
const notice = (text, error = false) => `<div class="notice ${error ? 'error' : ''}">${icon(error ? 'info' : 'source')}<p>${text}</p></div>`;
const heading = (title, desc, symbol = state.view) => `<div class="page-heading"><div><h2>${title}</h2><p>${desc}</p></div>${icon(symbol)}</div>`;
const source = (text = 'ECU 7E8 · standard OBD') => `<div class="source"><span>${icon('source')}${text}</span><span>${icon('clock')}Sample recorded 10:43:20</span></div>`;
const facts = rows => `<dl class="fact-list">${rows.map(([name, val]) => `<div><dt>${name}</dt><dd>${val}</dd></div>`).join('')}</dl>`;
const rowLink = (view, title, desc, symbol = view) => `<button class="row-link" data-view="${view}">${icon(symbol)}<span><strong>${title}</strong><small>${desc}</small></span>${icon('arrow')}</button>`;
const chips = (name, entries, selected) => `<div class="segmented" role="group" aria-label="${name}">${entries.map(([key, title]) => `<button class="chip" data-${name}="${key}" aria-pressed="${key === selected}">${title}</button>`).join('')}</div>`;
const empty = (title, desc, target = 'coverage', action = 'Review coverage', symbol = 'missing') => `<div class="empty-state">${icon(symbol)}<h3>${title}</h3><p>${desc}</p><button class="primary" data-view="${target}">${action}${icon('arrow')}</button></div>`;

function evidenceNotice() {
  const messages = {
    stale: 'Readings are 12 minutes old. These are saved values; they do not describe what the car is doing now.',
    disconnected: 'The example connection was lost. Saved evidence stays visible. The missing interval is not filled or replayed.',
    mismatch: 'The phone and server disagree on this example’s decoding. Values are held for review; neither result is selected as correct.'
  };
  return messages[state.evidence] ? notice(messages[state.evidence], state.evidence === 'mismatch') : '';
}

function overview() {
  return heading('What did the car report?', isMechanic() ? 'A bounded standard-emissions session. Read scope before interpreting the result.' : 'Start with the warning, then explore the readings behind it.') +
    `<div class="evidence-summary"><h3>${state.vehicle === 'diesel' ? 'Fault decoding needs context' : 'One stored code'}</h3><p>${state.vehicle === 'diesel' ? 'This diesel example has no decoded fault capture. Review source prerequisites before interpreting a code.' : 'Example P0171: a lean-mixture condition for bank 1. The code does not identify the failed part.'}</p><button class="text-button" data-view="fault">Open the fault evidence ${icon('arrow')}</button></div>` +
    `<div class="section-title"><h3>At the latest captured sample</h3><span>10:43:20</span></div>` +
    signalRow('Coolant temperature', '92', '°C', isMechanic() ? '01 05 · ECU 7E8 · synthetic sample' : 'Engine-controller reading; no health threshold applied') +
    signalRow('Engine speed', '804', 'rpm', isMechanic() ? '01 0C · ECU 7E8 · synthetic sample' : 'Recorded operating context for this sample') +
    signalRow('Control-module voltage', '14.22', 'V', isMechanic() ? '01 42 · distinct from adapter supply voltage' : 'A voltage reading, not a battery-health test') +
    `<p class="caption">Readings and history belong to this car. Standard definitions are shared across vehicles; availability still depends on this car’s responding ECU.</p>` +
    rowLink('signals', 'Explore signals together', 'Temperature, fuel / air and electrical views') +
    rowLink('readiness', 'Check emissions self-tests', 'Completion, support and unknown states') +
    (isMechanic() ? source() + notice('Scope: selected ECU 7E8 only. No complete module inventory or physical vehicle validation is established.') : source());
}

function signalRow(name, val, unit, desc) {
  return `<div class="signal-row"><div><strong>${name}</strong><small>${desc}</small></div><span>${val}<span class="unit">${unit}</span></span></div>`;
}

function fault() {
  const tab = state.faultTab;
  const intro = heading('Understand the warning', isMechanic() ? 'Service 03 / 07 / 0A · each result belongs to one ECU and one read.' : 'See what was reported and the conditions recorded with it.');
  if (state.vehicle === 'diesel') return intro + empty('No decoded diesel fault capture','This profile does not supply fault or freeze-frame evidence. The petrol example is kept separate; source prerequisites and a valid capture are needed.','coverage','Review fault coverage');
  const tabs = chips('fault-tab', [['stored','Stored · 1'],['pending','Pending · 0'],['permanent','Permanent · unknown']], tab);
  if (tab === 'pending') return intro + tabs + notice('No pending codes in this example reply. This is not a complete vehicle fault inventory.') + source('ECU 7E8 · Service 07');
  if (tab === 'permanent') return intro + tabs + notice('Permanent-code support is not established in this example. “Unknown” does not mean no permanent codes.') + source('ECU 7E8 · Service 0A not established');
  return intro + tabs + `<div class="fault-body"><div class="fault-code"><strong>P0171</strong>${pill('Stored · ECU 7E8','error-tone')}</div><h3>System too lean · bank 1</h3><p>The controller reported a lean-mixture condition. Fuel-trim and airflow evidence can help investigate it; this code alone cannot identify a failed sensor, leak or component.</p></div>` +
    `<div class="section-title"><h3>When the event was recorded</h3>${pill('Freeze frame')}</div>` +
    facts([['Engine speed','2,180 rpm'],['Vehicle speed','62 km/h'],['Coolant temperature','88 °C'],['Short-term fuel trim · B1','+18.8%']]) +
    `<p class="caption">Historical example frame associated with P0171. The ECU did not supply a wall-clock event time. These are not the current readings.</p>` +
    rowLink('signals','Inspect fuel and airflow','Open the same session’s signal workbench') +
    (isMechanic() ? `<details><summary>Evidence and interpretation limits</summary><p>Synthetic Service 03 code and Service 02 frame. Response ECU 7E8; protocol 6. Only this controller and reply are represented. A real installation needs the reviewed fault sources before displaying a decoded meaning. Generic code names do not establish an OEM test plan.</p><pre>Example code payload: 43 01 01 71\nDTC status: stored\nFrame origin: synthetic demonstration\nPhysical vehicle validation: none</pre></details>` : notice('Save the evidence before any later clearing operation. Clearing can remove diagnostic context and reset readiness; this draft has no clearing action.'));
}

function plot(metric, n) {
  const content = $('#content'), spacing = getComputedStyle(content);
  const chartWidth = Math.max(240, Math.floor(content.clientWidth - parseFloat(spacing.paddingLeft) - parseFloat(spacing.paddingRight)));
  const valid = metric.values.filter(v => v !== null);
  const lo = Math.min(...valid), hi = Math.max(...valid), span = Math.max(hi - lo, 0.01);
  const y = v => 112 - (v - lo) / span * 88;
  const x = i => 40 + i / 8 * (chartWidth - 52);
  let segments = [], current = [];
  metric.values.forEach((v, i) => {
    if (v == null) { if (current.length) segments.push(current); current = []; }
    else current.push(`${x(i)},${y(v)}`);
  });
  if (current.length) segments.push(current);
  const selected = metric.values[state.sample];
  return `<section class="plot"><div class="plot-title"><h3>${metric.name}</h3><span>${value(metric)} <small>${selected == null ? '' : metric.unit}</small></span></div>
    <svg viewBox="0 0 ${chartWidth} 164" role="img" aria-labelledby="plot-title-${n} plot-desc-${n}"><title id="plot-title-${n}">${metric.name} over 80 seconds</title><desc id="plot-desc-${n}">Eight synthetic readings with a missing sample at 50 seconds. Use the sample slider or table for exact values. No trace connects across the gap.</desc>
    <path class="grid-line" d="M40 24H${chartWidth - 12}M40 68H${chartWidth - 12}M40 112H${chartWidth - 12}"/>
    <text x="0" y="28">${hi.toFixed(metric.digits)}</text><text x="0" y="115">${lo.toFixed(metric.digits)}</text>
    ${segments.map(points => `<polyline class="trace" points="${points.join(' ')}"/>`).join('')}
    ${metric.values.map((v,i) => v == null ? '' : `<circle class="plot-point" cx="${x(i)}" cy="${y(v)}" r="2.8"/>`).join('')}
    <line class="selected-line" x1="${x(state.sample)}" x2="${x(state.sample)}" y1="20" y2="116"/>
    ${selected == null ? '' : `<circle class="selected-point" cx="${x(state.sample)}" cy="${y(selected)}" r="5"/>`}
    <text x="40" y="145">10:42:00</text><text x="${x(5)}" y="145" text-anchor="middle">Gap</text><text x="${chartWidth - 12}" y="145" text-anchor="end">10:43:20</text></svg>
    ${isMechanic() ? `<p class="caption">${metric.request} · ECU 7E8 · ${metric.unit} · standard source arithmetic</p>` : `<p class="caption">${metric.owner}.</p>`}</section>`;
}

function signals() {
  const metrics = series[state.group];
  if (state.vehicle === 'diesel' && state.group === 'fuel') return heading('Follow the signals','Select quantities that apply to this powertrain.') + chips('group', [['thermal','Warm-up'],['fuel','Fuel / air'],['electrical','Electrical']],state.group) + empty('No applicable fuel-trim example','Petrol fuel-trim data is not reused for this diesel profile. DPF, regeneration and SCR data need their own reviewed acquisition.','coverage','Review diesel coverage');
  const sampleControl = `<div class="sample-control"><label for="sample">Selected observation <span>${time(state.sample)} · ECU 7E8</span></label><input id="sample" type="range" min="0" max="8" value="${state.sample}" aria-valuetext="${time(state.sample)}${state.sample === 5 ? ', no sample' : ''}"></div>`;
  const table = `<div class="table-wrap"><table><caption class="caption">Synthetic observations · ECU 7E8</caption><thead><tr><th>Time / selection</th>${metrics.map(m => `<th>${m.name}<br>${m.unit}</th>`).join('')}</tr></thead><tbody>${Array.from({length:9}, (_,i) => `<tr class="${state.sample === i ? 'selected' : ''}"><td><button class="text-button" data-sample="${i}" aria-pressed="${state.sample === i}">${time(i)}</button></td>${metrics.map(m => `<td>${value(m,i)}</td>`).join('')}</tr>`).join('')}</tbody></table></div>`;
  return heading('Follow the signals', isMechanic() ? 'Related quantities, separate scales, one selected time. No health bands are inferred.' : 'Choose a useful group. Select a moment to see the readings together.') +
    chips('group', [['thermal','Warm-up'],['fuel','Fuel / air'],['electrical','Electrical']],state.group) +
    `<div class="workbench-tools">${chips('format',[['graph','Graph'],['table','Table']],state.format)}<button class="text-button" id="monitor">${state.monitoring ? 'Stop demo monitoring' : 'Preview monitoring'}</button></div>` +
    (state.monitoring ? notice('Demo monitoring is active. The synthetic sample window stays fixed for inspection. Stop is independent of navigation and conversation.') : '') +
    (state.format === 'graph' ? metrics.map(plot).join('') + sampleControl : table) +
    notice(state.sample === 5 ? 'No observation at the selected time. The gap is retained; a missing reading does not become zero.' : 'One missing interval is shown at 10:42:50. Curves are not connected through it. These are saved synthetic samples.') +
    (isMechanic() ? `<details><summary>Acquisition and source details</summary><p>Example session ${sessionIds[state.vehicle]} · protocol 6 · full response ID 7E8. Each metric remains separate by request and ECU. Values demonstrate a reviewed standard decoder, not installed vehicle fitment or healthy limits. A real polling cadence depends on adapter, ECU and selected signals.</p></details>` : '');
}

function readiness() {
  const diesel = state.vehicle === 'diesel';
  const rows = diesel ? [
    ['Components','Complete','check'],['Exhaust gas sensor','Incomplete','clock'],['Particulate filter','Unknown','info'],['NOx / SCR','Not supported','missing']
  ] : [
    ['Misfire','Complete','check'],['Fuel system','Complete','check'],['Components','Complete','check'],['Catalyst','Incomplete','clock'],['Evaporative system','Incomplete','clock'],['Oxygen sensor','Complete','check'],['Secondary air','Not supported','missing'],['EGR / VVT','Unknown','info']
  ];
  return heading('Have the self-tests run?', isMechanic() ? `PID 01 · ${diesel ? 'compression' : 'spark'}-ignition example layout. Support and completion are independent.` : 'See the completion of emissions self-tests reported by the controller.') +
    notice('This view does not determine whether the car will pass an inspection. Applicable rules depend on the vehicle and inspection location.') +
    `<div class="status-row">${icon('fault')}<div><strong>Check-engine lamp requested</strong><small>Reported by this ECU in the example</small></div>${pill('On','error-tone')}</div>` +
    rows.map(([name,status,symbol]) => `<div class="status-row">${icon(symbol)}<div><strong>${name}</strong>${isMechanic() ? `<small>${status === 'Unknown' ? 'Support evidence not established' : status === 'Not supported' ? 'Not advertised by this example ECU' : 'Completion bit from example PID 01'}</small>` : ''}</div>${pill(status,status === 'Complete' ? 'primary-tone' : '')}</div>`).join('') +
    `<p class="caption">Incomplete means the self-test has not completed. Unsupported means it is not available here. Unknown means this evidence does not establish its state.</p>` + source('ECU 7E8 · illustrative readiness matrix') +
    (isMechanic() ? `<details><summary>Drive cycles and permanent codes</summary><p>Use a vehicle-specific, sourced procedure for monitor enable conditions. Permanent codes have their own retention rules and are not erased like ordinary stored codes. Monitor completion alone is not an overall repair or roadworthiness verdict.</p></details>` : '');
}

function compare() {
  const intro = heading('What changed after the work?', isMechanic() ? 'Compare the same vehicle and signal definitions at comparable operating conditions.' : 'Keep the before and after evidence together, with the conditions that make it meaningful.');
  if (state.vehicle === 'diesel') return intro + empty('No paired diesel visits','This profile has no compatible before/after evidence. A petrol fuel-trim comparison is not transferred to a diesel car.','coverage','Review vehicle context');
  const matched = state.compareMode === 'matched';
  return intro + chips('comparison',[['matched','Comparable conditions'],['mismatch','Different conditions']],state.compareMode) +
    notice(matched ? 'Both example visits belong to this Ford Explorer. Both were recorded at warm idle, with compatible metric definitions.' : 'Both visits belong to this Ford Explorer, but conditions differ: warm idle versus a cold, raised-speed sample. Changes below cannot establish improvement.', !matched) +
    `<div class="compare-header"><span>Saved visits</span><span>Before · 09:14</span><span>After · 14:32</span></div>` +
    compareRow('Coolant temperature','91','°C',matched ? '92' : '34','°C') +
    compareRow('Engine speed','808','rpm',matched ? '804' : '1,540','rpm') +
    compareRow('Short-term trim · B1','+14.8','%',matched ? '+3.1' : '+3.1','%') +
    `<div class="section-title"><h3>${matched ? 'Measured difference' : 'Comparison held'}</h3></div><p class="caption">${matched ? 'Short-term trim differs by −11.7 percentage points in these synthetic samples. A change in one measurement does not prove that a repair is complete.' : 'No improvement label is calculated. Match the operating conditions and recheck before drawing a conclusion.'}</p>` +
    facts([['Car','2015 Ford Explorer'],['Signal','Standard 0106 · bank 1'],['Response ECU','7E8 on both visits'],['Source semantics','Same demo decoder']]) +
    (isMechanic() ? `<details><summary>What a real comparison must retain</summary><p>Vehicle identity confirmation, ECU relationship, decoder/source version, fuel and engine type, load, temperature, RPM, timestamps, units, missing intervals and any repair note. Never compare unrelated source definitions because their display names happen to match.</p></details>` : '');
}
function compareRow(name,before,unit,after,afterUnit) { return `<div class="compare-row"><h3>${name}</h3><span>${before}<small>${unit}</small></span><span>${after}<small>${afterUnit}</small></span></div>`; }

function costs() {
  const complete = state.costMode === 'complete' && state.evidence === 'captured';
  return heading('What did the trip use?', isMechanic() ? 'Derived trip example. The calculation needs supported input signals and a complete acquisition interval.' : 'A trip ledger that shows its inputs before turning them into a cost.') +
    notice('Future calculation concept. Fuel flow and trip accounting are not part of the current 24-metric native read plan. All inputs below are illustrative.') +
    chips('cost-mode',[['complete','Complete-input example'],['gap','Missing-input example']],state.costMode) +
    `<label class="price-field"><span>Fuel price · USD / litre</span><input id="price" type="number" min="0" max="100" step="0.01" value="${state.price}" aria-label="Fuel price in USD per litre"></label>` +
    `<dl class="fact-list cost-ledger"><div><dt>Trip distance</dt><dd>42.6 km</dd></div><div><dt>Fuel used · derived</dt><dd>${complete ? '2.90 L' : 'Withheld'}</dd></div><div><dt>Average consumption</dt><dd>${complete ? '6.8 L/100 km' : 'Withheld'}</dd></div><div class="total"><dt>Estimated fuel cost</dt><dd id="cost-total">${complete ? money() : 'Unavailable'}</dd></div></dl>` +
    `<p class="caption">${complete ? 'Calculation: 2.90 litres × your fuel price. This example assumes complete fuel-flow integration and distance inputs over the same trip.' : 'Input coverage is incomplete or held in this state. Missing intervals are not extrapolated into a precise trip total.'}</p>` +
    `<details><summary>Method and data boundaries</summary><p>Fuel flow would be integrated over time, and distance would use a documented speed integration or an explicitly permissioned phone source. An airflow-based estimate needs a different, declared model with fuel assumptions. Fuel level is not a reliable replacement for fuel flow. Cost excludes maintenance, depreciation and other ownership expenses. No GPS or journey was actually recorded.</p></details>`;
}
function money() { return (2.9 * state.price).toLocaleString('en-US',{style:'currency',currency:'USD'}); }

function coverage() {
  const ev = state.vehicle === 'ev';
  const standardDesc = ev ? 'No supported EV reading is established by this example. Do not substitute combustion PIDs for traction-battery signals.' : 'The native plan contains 24 reviewed Service 01 quantities. Each needs its own ECU support and valid response.';
  return heading('What can this setup show?', isMechanic() ? 'Connection, ECU support, decoder and installed applicability are separate gates.' : 'A connection does not mean every reading or every vehicle system is available.') +
    `<div class="evidence-summary"><h3>${ev ? 'Battery and charging data for this Leaf' : 'Available data for this car'}</h3><p>The car is known before OBD starts. Its powertrain and saved history provide context; each reading still needs applicable ECU, adapter and decoder support. These profiles and readings are illustrative.</p></div>` +
    coverageItem('Standard engine readings',ev ? 'Not established' : 'Conditional',standardDesc) +
    coverageItem('Emissions faults & readiness','Source prerequisites','Retained-capture interpretation exists. Fresh acquisition, reviewed source files and completeness still need to be established; no full-vehicle scan is implied.') +
    (ev ? coverageItem('Traction battery & charging','No validated read path','SOC, BMS-reported health, temperature and charging power would be useful for this Leaf. No compatible native acquisition is established here.') :
      state.vehicle === 'petrol' ? coverageItem('Transmission temperature','Prepared source only','A 2015 Explorer source definition is prepared. This car is known, but exact ECU applicability and native enhanced acquisition remain unverified.','transmission') : coverageItem('Transmission temperature','No validated read path','No applicable native transmission-temperature read is established for this Golf. A source definition for another car is not reused.')) +
    (!ev ? coverageItem('ABS / ESC, SRS, body','No validated read path',isMechanic() ? 'The separate Honda/Toyota source preparations do not establish module coverage for this car. Check its exact ECU and adapter route.' : 'Knowing the car does not establish access to every module. No applicable native module scan is established here.') : '') +
    (state.vehicle === 'diesel' ? coverageItem('DPF, regeneration & SCR','Proposed','Useful diesel-specific signals, but no validated native enhanced acquisition is established by selecting a diesel profile.') : '') +
    `<details><summary>Identity evidence</summary><p>No observed VIN, calibration ID or CVN is supplied by this browser draft. The selected profile is illustrative user context. A real standard VIN reply would still not establish installed powertrain or complete module fitment.</p></details>` +
    `<p class="caption">Source definitions describe how a reply could be interpreted. A signal becomes usable only when the adapter route, applicable ECU and reviewed response are established.</p>` +
    (state.sourceOpen && state.vehicle === 'petrol' ? `<div class="notice"><p><strong>Transmission source preparation</strong><br>Selected source: OBDb Explorer 2015 transmission temperature. The repository prepares interpretation of a supplied reply. No live read, installed binding or successful vehicle measurement is claimed.</p></div>` : '');
}
function coverageItem(title,status,desc,detail) { return `<section class="coverage-item"><div><h3>${title}</h3>${pill(status)}</div><p>${desc}</p>${detail ? '<button class="text-button" id="source-detail">Inspect preparation boundary</button>' : ''}</section>`; }

function focusLabel() {
  if (['empty','unsupported','mismatch'].includes(state.evidence)) return `${views.find(v => v[0] === state.view)[1].toLowerCase()} · ${state.evidence === 'empty' ? 'no observations' : state.evidence === 'mismatch' ? 'interpretation held' : 'not supported'}`;
  if (state.vehicle === 'ev') return `${views.find(v => v[0] === state.view)[1].toLowerCase()} · no validated EV read path`;
  if (state.vehicle === 'diesel' && (['fault','compare'].includes(state.view) || state.view === 'signals' && state.group === 'fuel')) return 'No applicable captured diesel evidence';
  if (state.view === 'signals') return `${series[state.group][0].name} · ${time(state.sample)} · ECU 7E8${state.sample === 5 ? ' · no sample' : ''}`;
  if (state.view === 'fault') return `${state.faultTab === 'stored' ? 'P0171 · stored' : state.faultTab + ' evidence'} · ECU 7E8`;
  return views.find(v => v[0] === state.view)[1].toLowerCase();
}

function chat() {
  const context = focusLabel();
  let answer = 'This is a scripted preview of an evidence-linked conversation. The readings belong to the selected example session. Their availability and recorded conditions matter before drawing a conclusion.';
  if (state.evidence === 'mismatch') answer = 'The decoder results disagree, so the draft holds numerical interpretation. Preserve the original observations and resolve the source/decoder difference before using the values.';
  else if (state.evidence === 'empty') answer = 'No observations were acquired in this example state. There is no reading to interpret. Review the connection and explicitly request a read when the real app supports this path.';
  else if (state.evidence === 'unsupported') answer = 'The selected example ECU does not advertise this requested data. That does not mean its value is zero or the vehicle has no faults. Review the available signals and module coverage.';
  else if (state.vehicle === 'ev') answer = 'This Leaf is already known, but the draft has no validated traction-battery read path. SOC, battery health and charging measurements still need an applicable source, ECU and adapter route.';
  else if (state.vehicle === 'diesel' && state.view === 'signals' && state.group === 'fuel') answer = 'This diesel profile has no applicable captured fuel-trim example. The petrol sample is not reused. Review available and source-verified diesel signals first.';
  else if (state.view === 'signals') answer = state.sample === 5 ? 'There is no observation at this time. The view keeps the missing interval visible instead of interpolating a reading. Select a neighboring observation to inspect its exact values.' : `At ${time(state.sample)}, the example recorded ${series[state.group].map(m => `${m.name.toLowerCase()}: ${value(m)} ${m.unit}`).join('; ')}. These are synthetic observations, not a diagnosis. A useful next step is to compare the relevant signals under documented, similar operating conditions.`;
  else if (state.vehicle === 'diesel' && ['fault','compare'].includes(state.view)) answer = 'This diesel profile has no compatible captured evidence for this view. A selected profile is context, not a source of measurements. The petrol example is not carried into the diesel session.';
  else if (state.view === 'fault') answer = state.faultTab === 'stored' ? 'P0171 is the example’s stored lean-condition code for bank 1. The freeze frame is historical and has no supplied wall-clock event time. The code identifies a condition to investigate; it does not establish which part failed.' : `The ${state.faultTab} view ${state.faultTab === 'pending' ? 'has no codes in this single example reply' : 'has no established support evidence'}. Neither result establishes the absence of faults across the vehicle.`;
  else if (state.view === 'readiness') answer = 'Each monitor has its own support and completion state. An incomplete monitor has not completed its self-test; an unsupported one is unavailable. This summary cannot determine inspection eligibility without the applicable vehicle and local requirements.';
  return `<button class="text-button back-button" id="return">${icon('back')}Return to ${views.find(v=>v[0] === state.view)[1].toLowerCase()}</button>` +
    `<div class="chat-user">Help me understand this evidence.</div><div class="chat-label">${icon('chat')}GarageAid · scripted design example</div><p class="chat-answer">${answer}</p><div class="chat-evidence"><strong>Shared context</strong><p>${context}<br>${vehicleNames[state.vehicle]}<br>Evidence state: ${state.evidence}<br>Synthetic session ${sessionIds[state.vehicle]} · no upload or AI request</p></div>` +
    notice('The real app should retain this selected evidence and conversation through view changes and voice-provider fallback. This browser response is scripted.');
}

function render() {
  const title = vehicleNames[state.vehicle];
  $('#session-label').textContent = title;
  $('#evidence').value = state.evidence;
  $('#theme').textContent = document.body.classList.contains('dark') ? 'Light theme' : 'Dark theme';
  $('#theme').setAttribute('aria-pressed', String(document.body.classList.contains('dark')));
  document.querySelectorAll('[data-audience]').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.audience === state.audience)));
  $('#view-nav').innerHTML = views.map(([key,label]) => `<button class="nav-item" data-view="${key}" ${key === state.view ? 'aria-current="page"' : ''}>${icon(key)}${label}</button>`).join('');
  const contextText = { captured: 'Saved example · last successful sample 10:43:20', stale: 'Saved values · last read 12 minutes ago', disconnected: 'Connection lost · last success 10:43:20', unsupported: 'Requested data not supported by the example ECU', empty: 'No acquisition started · nothing read', mismatch: 'Decoder disagreement · interpretation held' };
  $('#context-strip').innerHTML = icon(state.evidence === 'disconnected' ? 'disconnect' : 'clock') + `<span>${contextText[state.evidence]}${state.monitoring ? ' · demo monitoring active' : ''}</span>${state.monitoring ? '<button class="text-button" id="stop-demo">Stop demo</button>' : ''}`;
  $('#context-strip').classList.toggle('error',state.evidence === 'mismatch');
  const note = notes[state.view];
  $('#note-title').textContent = note[0];
  $('#note-summary').textContent = note[1];
  $('#notes').innerHTML = `<dt>${note[2]}</dt><dd>${note[3]}</dd><dt>${note[4]}</dt><dd>${note[5]}</dd>`;
  $('#focus-label').textContent = `Selected: ${focusLabel()}`;
  $('#ask').disabled = state.chat;
  $('#ask').innerHTML = (state.chat ? 'Viewing evidence conversation' : 'Ask about this evidence') + icon('chat');
  const blocked = state.evidence === 'empty' || state.evidence === 'unsupported' || state.evidence === 'mismatch';
  if (state.chat) $('#content').innerHTML = chat();
  else if (blocked && state.view !== 'coverage') {
    const data = state.evidence === 'empty' ? ['No readings yet','Opening this view starts no read, microphone or upload. Explore the sample when you are ready.','Load captured example'] : state.evidence === 'unsupported' ? ['This data is not supported here','The requested example data is not advertised by this ECU. Other modules may have different support.','Review coverage'] : ['Interpretation needs review','The example phone/server decoders disagree. Preserve the original evidence; no preferred numeric result is shown.','Review source coverage'];
    $('#content').innerHTML = heading(views.find(v=>v[0] === state.view)[1], 'The evidence state comes before an interpretation.') + empty(data[0],data[1],'coverage',data[2],state.evidence === 'empty' ? 'obd' : 'info');
    if (state.evidence === 'empty') $('#content .primary').outerHTML = '<button class="primary" id="load-demo">Load captured example</button>';
  } else if (state.vehicle === 'ev' && state.view !== 'coverage') {
    $('#content').innerHTML = heading(views.find(v=>v[0] === state.view)[1], 'An electric-car profile requires its own applicable signal definitions.') + empty('No validated EV read path','Traction-battery, charging and energy data are conditional. This profile does not establish access, and combustion readings are not substituted.','coverage','Explore EV coverage','battery');
  } else $('#content').innerHTML = evidenceNotice() + ({overview, fault, signals, readiness, compare, costs, coverage}[state.view])();
  const next = new URL(location.href);
  ['view','vehicle','evidence','audience'].forEach(k => next.searchParams.set(k,state[k]));
  if (document.body.classList.contains('dark')) next.searchParams.set('theme','dark'); else next.searchParams.delete('theme');
  history.replaceState(null,'',next);
}

function setView(view) {
  state.view = view; state.chat = false; render();
  if (matchMedia('(max-width:760px)').matches) $('#draft').scrollIntoView({behavior:'instant',block:'start'});
}
document.addEventListener('click', event => {
  const b = event.target.closest('button'); if (!b) return;
  const d = b.dataset;
  if (d.view) { if (state.view === 'fault' && d.view === 'signals') state.group = 'fuel'; setView(d.view); }
  else if (d.audience) { state.audience = d.audience; render(); }
  else if (d.group) { state.group = d.group; render(); }
  else if (d.format) { state.format = d.format; render(); }
  else if (d.faultTab) { state.faultTab = d.faultTab; render(); }
  else if (d.comparison) { state.compareMode = d.comparison; render(); }
  else if (d.costMode) { state.costMode = d.costMode; render(); }
  else if (d.sample !== undefined) { state.sample = Number(d.sample); render(); }
  else if (b.id === 'theme') { document.body.classList.toggle('dark'); render(); }
  else if (b.id === 'ask') { state.chat = true; render(); }
  else if (b.id === 'return') { state.chat = false; render(); }
  else if (b.id === 'load-demo') { state.evidence = 'captured'; render(); }
  else if (b.id === 'source-detail') { state.sourceOpen = !state.sourceOpen; render(); }
  else if (b.id === 'monitor') { state.monitoring = !state.monitoring; render(); }
  else if (b.id === 'stop-demo') { state.monitoring = false; render(); }
  if (d.audience || d.group || d.format || d.faultTab || d.comparison || d.costMode || d.sample !== undefined) {
    const selector = d.audience ? `[data-audience="${d.audience}"]` : d.group ? `[data-group="${d.group}"]` : d.format ? `[data-format="${d.format}"]` : d.faultTab ? `[data-fault-tab="${d.faultTab}"]` : d.comparison ? `[data-comparison="${d.comparison}"]` : d.costMode ? `[data-cost-mode="${d.costMode}"]` : `[data-sample="${d.sample}"]`;
    $(selector)?.focus({preventScroll:true});
  }
});
$('#evidence').addEventListener('change', e => { state.evidence = e.target.value; state.chat = false; state.monitoring = false; render(); });
document.addEventListener('input', e => {
  if (e.target.id === 'sample') {
    const focused = document.activeElement === e.target;
    state.sample = Number(e.target.value); render();
    if (focused) $('#sample')?.focus({preventScroll:true});
  }
  if (e.target.id === 'price') {
    if (!e.target.validity.valid || e.target.value === '') { $('#cost-total').textContent = 'Enter a valid price'; return; }
    state.price = Number(e.target.value);
    if (state.costMode === 'complete' && state.evidence === 'captured') $('#cost-total').textContent = money();
  }
});
$('#brand-icon').innerHTML = icon('obd');
$('#app-icon').innerHTML = icon('obd');
let resizeTimer;
window.addEventListener('resize', () => {
  clearTimeout(resizeTimer);
  resizeTimer = setTimeout(() => { if (state.view === 'signals' && !state.chat) render(); }, 100);
});
render();
