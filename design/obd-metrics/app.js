"use strict";

const $ = (selector) => document.querySelector(selector);
const icons = {
  tools: '<path d="m14 6 4-4 4 4-4 4-3-1-9 12-4-4 12-9z"/>',
  grid: '<rect x="3" y="3" width="7" height="7" rx="1.5"/><rect x="14" y="3" width="7" height="7" rx="1.5"/><rect x="3" y="14" width="7" height="7" rx="1.5"/><rect x="14" y="14" width="7" height="7" rx="1.5"/>',
  list: '<path d="M9 6h12M9 12h12M9 18h12M3 6h1M3 12h1M3 18h1"/>',
  warm: '<path d="M10 14.5V5a2 2 0 0 1 4 0v9.5a4 4 0 1 1-4 0ZM12 10v8M17 6h3M17 10h2"/>',
  air: '<path d="M3 8h12a3 3 0 1 0-3-3M3 12h16a3 3 0 1 1-3 3M3 16h7"/>',
  battery: '<rect x="2" y="6" width="18" height="12" rx="2"/><path d="M22 10v4M6 12h4M8 10v4M14 12h3"/>',
  dongle: '<rect x="5" y="7" width="14" height="13" rx="3"/><path d="M8 7V3h8v4M9 12h6M9 16h3"/>',
  moon: '<path d="M20 15.5A8.5 8.5 0 0 1 8.5 4 8.5 8.5 0 1 0 20 15.5Z"/>',
  sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5 19 19M5 19l1.5-1.5M17.5 6.5 19 5"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  arrow: '<path d="m9 6 6 6-6 6"/>',
  back: '<path d="m10 5-7 7 7 7M3 12h18"/>',
  info: '<circle cx="12" cy="12" r="9"/><path d="M12 11v6M12 7v.1"/>',
  play: '<path d="m8 5 11 7-11 7z"/>',
  stop: '<rect x="5" y="5" width="14" height="14" rx="1"/>',
  refresh: '<path d="M20 7v5h-5M4 17v-5h5M6 7a7 7 0 0 1 12-1l2 3M4 15l2 3a7 7 0 0 0 12-1"/>',
};
const icon = (name) => `<svg class="icon" viewBox="0 0 24 24" aria-hidden="true">${icons[name] || icons.info}</svg>`;
const escape = (value) => String(value).replace(/[&<>"']/g, c => ({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[c]));
const metrics = [
  ['rpm','Engine speed','rpm','010C','Engine',0],
  ['speed','Vehicle speed','km/h','010D','Engine',0],
  ['coolant','Coolant temperature','°C','0105','Temperatures',0],
  ['intake','Intake air temperature','°C','010F','Temperatures',0],
  ['ambient','Ambient air temperature','°C','0146','Temperatures',0],
  ['load','Calculated engine load','%','0104','Engine',1],
  ['absolute','Absolute engine load','%','0143','Engine',1],
  ['throttle','Throttle position','%','0111','Fuel & air',1],
  ['relative','Relative throttle','%','0145','Fuel & air',1],
  ['pedal','Accelerator pedal D','%','0149','Fuel & air',1],
  ['map','Intake manifold pressure','kPa','010B','Fuel & air',0],
  ['maf','Mass air flow','g/s','0110','Fuel & air',2],
  ['baro','Barometric pressure','kPa','0133','Fuel & air',0],
  ['stft1','Short-term fuel trim · B1','%','0106','Fuel trims',1],
  ['ltft1','Long-term fuel trim · B1','%','0107','Fuel trims',1],
  ['stft2','Short-term fuel trim · B2','%','0108','Fuel trims',1],
  ['ltft2','Long-term fuel trim · B2','%','0109','Fuel trims',1],
  ['timing','Ignition advance','°','010E','Engine',1],
  ['rail','Fuel rail gauge pressure','kPa','0123','Fuel & air',0],
  ['voltage','Control module voltage','V','0142','Electrical',1],
  ['fuel','Fuel level','%','012F','Counters',1],
  ['runtime','Engine run time','s','011F','Counters',0],
  ['warmups','Warm-ups since clearing','count','0130','Counters',0],
  ['milDistance','Distance with MIL on','km','0121','Counters',0],
].map(([id,name,unit,pid,group,precision]) => ({id,name,unit,pid,group,precision}));
const byId = Object.fromEntries(metrics.map(m => [m.id,m]));
const unsupported = new Set(['absolute','pedal','stft2','ltft2','rail','milDistance']);
const views = [
  ['selected','Selected metrics','grid'], ['browse','Choose metrics','list'],
  ['warmup','Warm-up','warm'], ['fuel','Fuel & air','air'], ['electrical','Electrical','battery'],
];
const descriptions = {
  selected: 'Your readings, arranged for the job. Choose a value or graph for each.',
  browse: 'Select from the app’s 24 standard OBD metrics. Availability varies by vehicle.',
  warmup: 'Follow temperatures and engine behavior through the same time window.',
  fuel: 'Read fuel trims alongside the air and load measurements that give them context.',
  electrical: 'See the voltage reported by the control module over time.',
};
let view = 'selected';
let previousView = 'selected';
let detailId = 'coolant';
let source = 'live';
let historySession = 'yesterday';
let scenario = 'snapshot';
let monitoring = false;
let reading = false;
let timer = null;
let toastTimer = null;
let selected = ['rpm','coolant','load','voltage','stft1','speed'];
let selectionDraft = [...selected];
let filter = 'all';
let search = '';
let cursors = {live:16,yesterday:16,morning:16};
const presentations = {coolant:'graph',stft1:'graph'};

function makeSamples(base, variant) {
  return Array.from({length:17}, (_,i) => {
    const drift = variant ? Math.sin(i*.6)*.5 : 0;
    return {time:base+i*30, values:{
      rpm:Math.round(1280-29*i+Math.sin(i*1.4)*18+drift*25), speed:0,
      coolant:i===8?null:Math.round(39+3.25*i+drift), intake:Math.round(23+i*.65+drift), ambient:24,
      load: Number((23-i*.3+Math.sin(i)*.4).toFixed(1)),
      throttle:Number((15.3-i*.12).toFixed(1)), relative:1.2,
      map:Math.round(34+Math.sin(i*.9)*2), maf:Number((5.8-i*.12+drift*.2).toFixed(2)), baro:100,
      stft1:Number((2.4+Math.sin(i*.8)*1.7+drift).toFixed(1)), ltft1:2.3,
      timing:Number((10+Math.sin(i)*2).toFixed(1)),
      voltage:i===0?12.4:i===1?9.8:Number((14.1+Math.sin(i)*.1).toFixed(1)),
      fuel:42.7, runtime:i*30, warmups:18,
    }};
  });
}
const sessions = {
  live: {label:'Example live session',date:'Today', samples:makeSamples(14*3600+30*60,0)},
  yesterday: {label:'Yesterday · 16:10–16:18',date:'Yesterday',samples:makeSamples(16*3600+10*60,1)},
  morning: {label:'Today · 09:12–09:20',date:'Today',samples:makeSamples(9*3600+12*60,0)},
};
function key() { return source==='live'?'live':historySession; }
function session() { return sessions[key()]; }
function sampleIndex() { return Math.min(cursors[key()],session().samples.length-1); }
function sample() { return session().samples[sampleIndex()]; }
function time(seconds, short=false) {
  const h = String(Math.floor(seconds/3600)%24).padStart(2,'0');
  const m = String(Math.floor(seconds/60)%60).padStart(2,'0');
  const s = String(Math.floor(seconds)%60).padStart(2,'0');
  return short?`${h}:${m}`:`${h}:${m}:${s}`;
}
function format(id,value) { return value == null?'—':Number(value).toLocaleString('en-US',{minimumFractionDigits:byId[id].precision,maximumFractionDigits:byId[id].precision}); }
function statusFor(id) {
  if (unsupported.has(id)) return 'unsupported';
  if (source==='live' && scenario==='empty') return 'empty';
  if (source==='live' && scenario==='partial' && id==='voltage') return 'failed';
  if (sample().values[id]==null) return 'gap';
  return 'value';
}
function valueFor(id) { return statusFor(id)==='value'?sample().values[id]:null; }
function historical() { return source==='history' || sampleIndex() < session().samples.length-1; }
function toast(message) {
  $('#toast').textContent=message; $('#toast').classList.add('visible');
  clearTimeout(toastTimer); toastTimer=setTimeout(()=>$('#toast').classList.remove('visible'),3500);
}
function navigate(next) {
  view=next;
  if (next==='browse') selectionDraft=[...selected];
  render(); window.scrollTo({top:0,behavior:'instant'}); $('#page-title').focus({preventScroll:true});
}
function metricMode(id) { return presentations[id] || 'current'; }
function chart(ids, options={}) {
  const samples=session().samples;
  const noData=source==='live' && scenario==='empty';
  const validIds=ids.filter(id=>!unsupported.has(id) && !(source==='live' && scenario==='partial' && id==='voltage'));
  const values=noData?[]:samples.flatMap(s=>validIds.map(id=>s.values[id])).filter(v=>v!=null);
  if (!values.length) return '<div class="no-value"><strong>No samples to graph</strong><p>This metric needs a recorded reading before a time graph can be drawn.</p></div>';
  const width=window.innerWidth<=780?340:window.innerWidth<=1100?360:480, height=options.large?270:188;
  const labelSize=Math.max(14,parseFloat(getComputedStyle(document.documentElement).fontSize)*.75);
  const left=Math.ceil(labelSize*4),right=16,top=Math.ceil(labelSize*1.3),bottom=Math.ceil(labelSize*2.2);
  let low=Math.min(...values), high=Math.max(...values);
  const pad=Math.max((high-low)*.16,byId[ids[0]].precision?0.5:2);
  low=Math.floor((low-pad)*10)/10; high=Math.ceil((high+pad)*10)/10;
  const first=samples[0].time,last=samples.at(-1).time;
  const x=t=>left+(t-first)/(last-first||1)*(width-left-right);
  const y=v=>height-bottom-(v-low)/(high-low)*(height-top-bottom);
  const grid=[0,.5,1].map(f=>{
    const value=low+(high-low)*f;
    const label=byId[ids[0]].precision?value.toFixed(1):Math.round(value);
    return `<line class="grid" x1="${left}" x2="${width-right}" y1="${y(value)}" y2="${y(value)}"/><text x="${left-9}" y="${y(value)+4}" text-anchor="end">${label}</text>`;
  }).join('');
  const paths=validIds.map((id,line)=>{
    let open=false;
    const d=samples.map(s=>{
      const value=s.values[id];
      if(value==null) { open=false; return ''; }
      const command=open?'L':'M';open=true;
      return `${command}${x(s.time).toFixed(1)},${y(value).toFixed(1)}`;
    }).join(' ');
    return `<path class="trace ${line?'secondary-trace':''}" d="${d}"/>`;
  }).join('');
  const cursorX=x(sample().time);
  const dots=validIds.map(id=>sample().values[id]==null?'':`<circle class="sample" cx="${cursorX}" cy="${y(sample().values[id])}" r="4.5"/>`).join('');
  const label=ids.map(id=>byId[id].name).join(' and ');
  return `<svg class="chart" viewBox="0 0 ${width} ${height}" role="img" aria-label="${escape(label)} time graph, ${time(first)} to ${time(last)}. Selected time ${time(sample().time)}. Gaps mean no sample.">
    ${grid}${paths}<line class="cursor" x1="${cursorX}" x2="${cursorX}" y1="${top}" y2="${height-bottom}"/>${dots}
    <text x="${left}" y="${height-7}">${time(first,true)}</text><text x="${(left+width-right)/2}" y="${height-7}" text-anchor="middle">${time((first+last)/2,true)}</text><text x="${width-right}" y="${height-7}" text-anchor="end">${time(last,true)}</text>
  </svg>`;
}
function missing(id) {
  const state=statusFor(id);
  const copy={
    unsupported:['Not supported','The example ECU does not expose this metric.'],
    empty:['Not read yet','Use Read once or Start monitoring to collect selected metrics.'],
    failed:['No reply','The last request failed. Retry a reading when the connection is available.'],
    gap:['No sample at this time','Move the time cursor to inspect a recorded sample. Values are not interpolated.'],
  }[state];
  return `<div class="no-value"><span class="unavailable-symbol" aria-hidden="true">—</span><strong>${copy[0]}</strong><p>${copy[1]}</p></div>`;
}
function metric(id,{large=false}={}) {
  const m=byId[id],mode=metricMode(id),state=statusFor(id);
  const isGraph=mode==='graph';
  const stale=source==='live' && ['stale','disconnected'].includes(scenario);
  const caption=historical()?`At ${time(sample().time)} · ${session().date}`:stale?'Last captured value · not live':`Captured at ${time(sample().time)}`;
  const body=isGraph && !['unsupported','empty','failed'].includes(state)
    ? `<div class="metric-plot">${chart([id],{large})}<div class="chart-caption"><span>${m.unit} · gaps = no sample</span><strong>${format(id,valueFor(id))} ${valueFor(id)!=null?m.unit:''}</strong></div></div>`
    : state!=='value'?missing(id):`<div class="metric-reading"><span class="reading-number">${format(id,valueFor(id))}</span><span class="reading-unit">${m.unit}</span></div><div class="reading-caption">${caption}</div>`;
  return `<article class="metric" data-metric="${id}" aria-label="${escape(m.name)}">
    <div class="metric-header"><button class="metric-name" data-detail="${id}" aria-label="Inspect ${escape(m.name)}">${m.name} ${icon('arrow')}</button>
      <div class="segmented metric-mode" role="group" aria-label="${escape(m.name)} presentation"><button data-mode="current" data-id="${id}" aria-pressed="${!isGraph}">Current</button><button data-mode="graph" data-id="${id}" aria-pressed="${isGraph}">Graph</button></div>
    </div>${body}
    <div class="metric-footer"><span>PID ${m.pid} · ECU 01</span><span>${state==='unsupported'?'Unsupported':state==='failed'?'Read failed':state==='gap'?'Missing sample':historical()?'Historical sample':stale?'Stale · 1 min 24 s old':`Sample ${time(sample().time)}`}</span></div>
  </article>`;
}
function timeline(id='time-cursor') {
  const samples=session().samples;
  return `<div class="timeline"><label for="${id}">Inspect all metrics at</label><output for="${id}">${time(sample().time)}</output><input id="${id}" data-cursor type="range" min="0" max="${samples.length-1}" step="1" value="${sampleIndex()}" aria-valuetext="${time(sample().time)}"><div class="timeline-ends"><span>${time(samples[0].time)}</span><span>${time(samples.at(-1).time)}</span></div></div>`;
}
function renderNavigation() {
  $('#navigation').innerHTML=views.map(([id,label,symbol],i)=>`${i===2?'<p class="nav-section">Focused views</p>':''}<button class="nav-item" data-view="${id}" ${view===id?'aria-current="page"':''}>${icon(symbol)}${label}</button>`).join('');
  $('#mobile-view').innerHTML=views.map(([id,label])=>`<option value="${id}" ${view===id?'selected':''}>${label}</option>`).join('')+(view==='detail'?'<option value="detail" selected>Metric detail</option>':'');
}
function renderSource(preserveCursor=false) {
  $('#source-live').setAttribute('aria-pressed',source==='live');
  $('#source-history').setAttribute('aria-pressed',source==='history');
  $('#source-context').innerHTML=source==='history'
    ?`<div class="history-picker"><label for="session-picker">Saved session</label><select id="session-picker">${['yesterday','morning'].map(id=>`<option value="${id}" ${historySession===id?'selected':''}>${sessions[id].label}</option>`).join('')}</select></div>`
    :`<div class="source-meta"><strong>${monitoring?'Monitoring':reading?'Reading selected metrics…':'Snapshot · not monitoring'}</strong><br>VEEPEAK · ECU 01 · ${time(sessions.live.samples.at(-1).time)}</div>`;
  if(preserveCursor && source==='history') {
    $('#time-controls output').textContent=time(sample().time);
    const cursor=$('#time-controls [data-cursor]');
    cursor.value=sampleIndex();cursor.setAttribute('aria-valuetext',time(sample().time));
    return;
  }
  $('#time-controls').innerHTML=source==='history'
    ?`${timeline()}<div class="historical-label">Saved evidence · Current shows the value at the cursor, Graph shows the session with the same cursor.</div>`
    :historical()?`<div class="historical-label">Inspecting ${time(sample().time)} in the live session. <button data-latest>Return to latest</button></div>`:'';
}
function renderStatus() {
  let html='';
  if(monitoring) html=`<div class="status-message monitor-banner">${icon('play')}<div><strong>Monitoring live metrics</strong><p>${source==='history'?'Viewing saved evidence; live monitoring continues.':'Demo updates every 2 seconds.'}</p></div><button class="danger" data-stop>Stop monitoring</button></div>`;
  if(source==='live') {
    const states={
      stale:['warning','Readings are stale','Last reply was 1 min 24 s ago. Read again to refresh; these are retained values.'],
      disconnected:['error','Dongle disconnected','Showing the last captured readings. Reconnect the dongle, then retry.'],
      partial:['warning','Control module voltage did not reply','Other metrics are retained. A missing reply is not a zero-volt reading.'],
      empty:['','No readings in this session','Choose metrics, then explicitly start a read. Opening a view does not collect data.'],
    };
    if(states[scenario]) { const [className,title,body]=states[scenario]; html+=`<div class="status-message ${className}">${icon('info')}<div><strong>${title}</strong><p>${body}</p></div></div>`; }
    if(reading) html+=`<div class="status-message">${icon('refresh')}<div><strong>Reading selected metrics…</strong><p>The previous capture stays visible until the new replies arrive.</p></div></div>`;
  }
  $('#status').innerHTML=html;
}
function selectedView() {
  if(!selected.length) return '<div class="empty-view"><h2>Choose the metrics you need</h2><p>Add a few readings for the job, then choose a current value or time graph for each.</p><button class="primary" data-view="browse">Choose metrics</button></div>';
  return `<div class="section-heading"><div><h2>${selected.length} selected metrics</h2><p>${historical()?'All readings share the selected historical time.':'Switch each metric independently. Tap its name for source and sample details.'}</p></div></div><div class="metric-grid">${selected.map(id=>metric(id)).join('')}</div>`;
}
function fact(label,value) { return `<div class="fact-row"><span>${label}</span><strong>${value}</strong></div>`; }
function warmupView() {
  const at=id=>valueFor(id)==null?'No sample':`${format(id,valueFor(id))} ${byId[id].unit}`;
  return `<div class="focus-layout"><section class="focus-chart" aria-label="Temperature comparison"><h2>Temperatures together</h2><div class="legend"><span><i class="legend-line"></i>Coolant</span><span><i class="legend-line second"></i>Intake air</span></div>${chart(['coolant','intake'],{large:true})}<p class="explanation">°C · same scale · the break is a missing reply, not a temperature drop.</p></section><aside class="focus-aside"><h3>At ${time(sample().time)}</h3>${fact('Coolant',at('coolant'))}${fact('Intake air',at('intake'))}${fact('Engine speed',at('rpm'))}${fact('Run time',at('runtime'))}<p>A rising temperature trace shows change over time. It does not verify the thermostat, fan or cooling system.</p></aside></div><section class="metric-section"><div class="section-heading"><h2>Warm-up metrics</h2></div><div class="metric-grid">${['coolant','intake','rpm','runtime'].map(id=>metric(id)).join('')}</div></section>`;
}
function fuelView() {
  const trim=id=>{
    const v=valueFor(id), extent=v==null?0:Math.min(Math.abs(v)/10*50,50);
    return `<div class="trim-row"><div class="trim-name">${id==='stft1'?'Short-term':'Long-term'}<small>Bank 1 · %</small></div><div class="trim-track"><span class="trim-bar" style="left:${v<0?50-extent:50}%;width:${extent}%"></span></div><strong class="trim-value">${v==null?'—':`${v>0?'+':''}${format(id,v)}%`}</strong></div>`;
  };
  return `<div class="focus-layout"><section class="focus-chart"><h2>Fuel trim by bank</h2><p class="explanation">At ${time(sample().time)} · zero is the reference</p><div class="trim-comparison">${trim('stft1')}${trim('ltft1')}</div><div class="axis-caption"><span>−10%</span><span>0</span><span>+10%</span></div><div class="availability">Bank 2: not supported by this example ECU.</div></section><aside class="focus-aside"><h3>Read with context</h3>${fact('Engine load',valueFor('load')==null?'No sample':`${format('load',valueFor('load'))}%`)}${fact('Mass air flow',valueFor('maf')==null?'No sample':`${format('maf',valueFor('maf'))} g/s`)}${fact('Manifold pressure',valueFor('map')==null?'No sample':`${format('map',valueFor('map'))} kPa`)}<p>Positive trim means fuel is being added relative to the ECU baseline. These bars show direction and magnitude, without a pass/fail threshold.</p></aside></div><section class="metric-section"><div class="section-heading"><h2>Fuel & air metrics</h2></div><div class="metric-grid">${['stft1','ltft1','maf','map','load','stft2'].map(id=>metric(id)).join('')}</div></section>`;
}
function electricalView() {
  const available=!(source==='live' && ['empty','partial'].includes(scenario));
  return `<div class="focus-layout"><section class="focus-chart"><h2>Control module voltage</h2><p class="explanation">V · reported by the ECU, not measured at the battery terminals</p>${chart(['voltage'],{large:true})}<p class="explanation">${available?'Example session events: key on 12.4 V, cranking 9.8 V, then running around 14.1 V.':'No voltage event values are available in this state.'}</p></section><aside class="focus-aside"><h3>Measurement limits</h3>${fact('Source','PID 0142 · ECU 01')}${fact('Battery health','Not measured')}${fact('Battery current','Not available')}<p>Voltage alone cannot establish battery health or charging performance. Event labels in this draft are illustrative.</p></aside></div><section class="metric-section"><div class="section-heading"><h2>Electrical context</h2></div><div class="metric-grid">${['voltage','rpm'].map(id=>metric(id)).join('')}</div></section>`;
}
function renderCatalogRows() {
  const found=metrics.filter(m=>(filter==='all'||!unsupported.has(m.id)) && `${m.name} ${m.pid} ${m.group}`.toLowerCase().includes(search.toLowerCase()));
  let group='';
  const sorted=[...found].sort((a,b)=>a.group.localeCompare(b.group));
  $('#catalog-rows').innerHTML=sorted.map(m=>{
    const heading=group===m.group?'':`<h2 class="catalog-group">${m.group}</h2>`;group=m.group;
    return `${heading}<div class="catalog-row"><label class="catalog-check"><input type="checkbox" id="select-${m.id}" data-select="${m.id}" ${selectionDraft.includes(m.id)?'checked':''} aria-label="Select ${escape(m.name)}"></label><label for="select-${m.id}" class="catalog-label"><span class="catalog-name">${m.name}</span><span class="catalog-meta">PID ${m.pid} · ${m.unit}</span></label><span class="catalog-state ${unsupported.has(m.id)?'':'available'}">${unsupported.has(m.id)?'Not supported':'Available in example'}</span></div>`;
  }).join('')||'<div class="empty-view"><h2>No matching metrics</h2><p>Try a metric name, group or PID, or switch to All metrics.</p><button data-clear-search>Clear search</button></div>';
  $('#catalog-count').textContent=`${found.length} shown · 18 of 24 available in the example ECU`;
  $('#selection-count').textContent=`${selectionDraft.length} metrics selected`;
  $('#apply-selection').textContent=`Show ${selectionDraft.length} metrics`;
}
function browseView() {
  return `<div class="catalog-tools"><div class="search-box"><label for="metric-search">Find a metric</label><input id="metric-search" type="search" placeholder="Name, group or PID" value="${escape(search)}" autocomplete="off"></div><div class="segmented catalog-filter" role="group" aria-label="Metric availability"><button data-filter="all" aria-pressed="${filter==='all'}">All 24</button><button data-filter="available" aria-pressed="${filter==='available'}">Available</button></div></div><p id="catalog-count" class="catalog-count"></p><div id="catalog-rows"></div><div class="catalog-footer"><span id="selection-count"></span><button class="secondary" data-select-available>Select available</button><button class="primary" id="apply-selection">Show metrics</button></div>`;
}
function detailView() {
  const m=byId[detailId];
  const samples=session().samples;
  const start=Math.max(0,Math.min(sampleIndex()-2,samples.length-5));
  const unavailable=unsupported.has(m.id) || (source==='live' && (scenario==='empty'||(scenario==='partial'&&m.id==='voltage')));
  return `<button class="detail-back button-content" data-back>${icon('back')}Back to ${escape(views.find(v=>v[0]===previousView)?.[1]||'metrics')}</button><div class="detail-grid"><div>${metric(detailId,{large:true})}<section class="detail-timeline"><h2>Inspect a sample</h2>${timeline('detail-cursor')}<p class="explanation">The cursor is shared across every metric and focused view. Missing replies remain gaps.</p></section></div><aside class="detail-source"><h2>Reading source</h2>${fact('Metric',`PID ${m.pid}`)}${fact('ECU','01 · example responder')}${fact('Unit',m.unit)}${fact('Session',source==='history'?session().label:'Example live session')}${fact('Sample time',time(sample().time))}<p>${unsupported.has(m.id)?'The example ECU does not expose this metric. It can remain selected without showing a fabricated reading.':'Values are retained as captured. No interpolation, health score or inferred normal range is added.'}</p></aside></div><section class="related"><h2>Nearby samples</h2><div class="table-scroll"><table class="sample-table"><thead><tr><th scope="col">Time</th><th scope="col">Reading</th><th scope="col">Evidence</th></tr></thead><tbody>${samples.slice(start,start+5).map((s,i)=>{const index=start+i;const value=unavailable?null:s.values[m.id];return `<tr class="${index===sampleIndex()?'selected-sample':''}"><td><button class="sample-button" data-sample="${index}" aria-label="Inspect sample at ${time(s.time)}">${time(s.time)}</button></td><td>${format(m.id,value)} ${value==null?'':m.unit}</td><td>${value==null?'No sample':'Captured reply'}</td></tr>`;}).join('')}</tbody></table></div></section>`;
}
function renderAcquisition() {
  $('#acquisition').hidden=view==='browse';
  if(view==='browse') { $('#acquisition').innerHTML=''; return; }
  const offline=scenario==='disconnected';
  $('#acquisition').innerHTML=`<div class="acquisition-label"><strong>${monitoring?'Monitoring live metrics':source==='history'?'Viewing saved evidence':'Read selected metrics'}</strong><p>${monitoring?'Demo updates every 2 seconds. Changing views keeps monitoring active.':source==='history'?'History is read-only. No dongle request is made.':'Opening a view or changing its display does not start a read.'}</p></div><div class="acquisition-actions">${monitoring?`<button class="danger button-content" data-stop>${icon('stop')}Stop monitoring</button>`:source==='history'?'<button class="secondary" data-return-live>Return to live session</button>':`<button class="outline button-content" data-read ${reading||offline||!selected.length?'disabled':''}>${icon('refresh')}${reading?'Reading…':'Read once'}</button><button class="primary button-content" data-start ${reading||offline||!selected.length?'disabled':''}>${icon('play')}Start monitoring</button>${offline?'<button class="secondary" data-reconnect>Reconnect demo</button>':''}`}</div>`;
}
function render() {
  renderNavigation();
  $('#page-title').textContent=view==='detail'?byId[detailId].name:views.find(v=>v[0]===view)[1];
  $('#page-description').textContent=view==='detail'?'One metric, with its source and recorded samples.':descriptions[view];
  $('#page-action').innerHTML=view==='selected'?`<button class="secondary button-content" data-view="browse">${icon('plus')}Choose metrics</button>`:view==='browse'?'<button data-cancel-selection>Cancel</button>':'';
  renderSource();renderStatus();
  const renderers={selected:selectedView,browse:browseView,warmup:warmupView,fuel:fuelView,electrical:electricalView,detail:detailView};
  $('#content').innerHTML=renderers[view]();
  if(view==='browse') renderCatalogRows();
  renderAcquisition();
}
function stopMonitoring(notify=true) {
  monitoring=false;clearInterval(timer);timer=null;
  if(notify) toast('Demo monitoring stopped. Captured readings are retained.');
}
function appendSample() {
  const samples=sessions.live.samples,last=samples.at(-1), step=samples.length;
  const values={...last.values,rpm:Math.round(810+Math.sin(step*1.3)*19),coolant:91,load:Number((18.4+Math.sin(step)*.7).toFixed(1)),stft1:Number((2.3+Math.sin(step*.8)*1.7).toFixed(1)),voltage:14.1,runtime:last.values.runtime+2};
  const following=cursors.live===samples.length-1;
  samples.push({time:last.time+2,values});
  if(following) cursors.live=samples.length-1;
  if(source==='live' && view!=='browse') render();
  else if(source==='live') {renderSource();renderAcquisition();}
}
function updateCursor(value) {
  cursors[key()]=Number(value);
  renderSource(true);
  if(view==='detail') {
    const template=document.createElement('template');template.innerHTML=detailView();
    for(const selector of ['.metric','.detail-source','.related']) {
      $('#content').querySelector(selector).replaceWith(template.content.querySelector(selector));
    }
    const input=$('#detail-cursor');input.value=sampleIndex();input.setAttribute('aria-valuetext',time(sample().time));
    $('.detail-timeline output').textContent=time(sample().time);
  } else {
    const renderers={selected:selectedView,warmup:warmupView,fuel:fuelView,electrical:electricalView};
    if(renderers[view]) $('#content').innerHTML=renderers[view]();
  }
}
document.addEventListener('click',e=>{
  const button=e.target.closest('button');
  if(!button||button.disabled) return;
  if(button.dataset.view) return navigate(button.dataset.view);
  if(button.dataset.mode) {
    const id=button.dataset.id;presentations[id]=button.dataset.mode;
    const y=window.scrollY; render(); window.scrollTo({top:y,behavior:'instant'});
    const active=$(`[data-metric="${id}"] [data-mode="${presentations[id]}"]`);active?.focus({preventScroll:true});
    $(`[data-metric="${id}"]`)?.classList.add('presentation-change');return;
  }
  if(button.dataset.detail) { previousView=view==='detail'?previousView:view; detailId=button.dataset.detail; navigate('detail'); return; }
  if(button.hasAttribute('data-back')) return navigate(previousView);
  if(button.id==='source-live'||button.hasAttribute('data-return-live')) {source='live';render();return;}
  if(button.id==='source-history') {source='history';render();return;}
  if(button.hasAttribute('data-latest')) {cursors.live=sessions.live.samples.length-1;render();return;}
  if(button.hasAttribute('data-start')) {
    monitoring=true;scenario='snapshot';$('#scenario').value=scenario;
    appendSample();timer=setInterval(appendSample,2000);render();toast('Demo monitoring started. All readings remain synthetic.');return;
  }
  if(button.hasAttribute('data-stop')) {stopMonitoring();render();return;}
  if(button.hasAttribute('data-read')) {
    reading=true;render();setTimeout(()=>{appendSample();reading=false;scenario='snapshot';$('#scenario').value=scenario;render();toast('Example capture complete. No real dongle was contacted.');},750);return;
  }
  if(button.hasAttribute('data-reconnect')) {scenario='snapshot';$('#scenario').value=scenario;render();toast('Demo connection restored. Use Read once or Start monitoring.');return;}
  if(button.dataset.filter) { filter=button.dataset.filter; render(); return; }
  if(button.hasAttribute('data-select-available')) {selectionDraft=metrics.filter(m=>!unsupported.has(m.id)).map(m=>m.id);renderCatalogRows();return;}
  if(button.id==='apply-selection') {selected=[...selectionDraft];navigate('selected');toast('Metric selection updated. No read was started.');return;}
  if(button.hasAttribute('data-cancel-selection')) return navigate('selected');
  if(button.hasAttribute('data-clear-search')) {search='';$('#metric-search').value='';renderCatalogRows();$('#metric-search').focus();return;}
  if(button.dataset.sample) {cursors[key()]=Number(button.dataset.sample);render();return;}
  if(button.id==='theme') {
    const dark=document.body.classList.toggle('dark');button.setAttribute('aria-pressed',dark);button.setAttribute('aria-label',`Use ${dark?'light':'dark'} theme`);button.innerHTML=icon(dark?'sun':'moon');
  }
});
document.addEventListener('change',e=>{
  if(e.target.id==='mobile-view') return navigate(e.target.value);
  if(e.target.id==='session-picker') {historySession=e.target.value;render();return;}
  if(e.target.id==='scenario') {stopMonitoring(false);scenario=e.target.value;render();return;}
  if(e.target.dataset.select) {
    const id=e.target.dataset.select;
    selectionDraft=e.target.checked?[...selectionDraft,id]:selectionDraft.filter(v=>v!==id);
    renderCatalogRows();$(`[data-select="${id}"]`)?.focus({preventScroll:true});
  }
});
document.addEventListener('input',e=>{
  if(e.target.id==='metric-search') {search=e.target.value;renderCatalogRows();return;}
  if(e.target.hasAttribute('data-cursor')) {
    updateCursor(e.target.value);
  }
});
$('.app-brand').addEventListener('click',e=>{e.preventDefault();navigate('selected');});
$('#brand-icon').innerHTML=icon('tools');$('#dongle-icon').innerHTML=icon('dongle');$('#theme').innerHTML=icon('moon');
const initial=location.hash.slice(1);
if(views.some(v=>v[0]===initial)) view=initial;
render();
new ResizeObserver(entries=>{
  const height=Math.ceil(entries[0].target.getBoundingClientRect().height);
  document.documentElement.style.setProperty('--reading-controls-height',`${height}px`);
}).observe($('#acquisition'));
