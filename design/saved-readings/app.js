const paths = {
  back:'m14 5-7 7 7 7M7 12h14', next:'m9 5 7 7-7 7', filter:'M4 5h16l-6 7v7l-4 2v-9z',
  snapshot:'M5 3h10l4 4v14H5zM14 3v5h5M8 12h8M8 16h5',
  recording:'M4 4v16h17M7 15l4-5 4 3 5-7', car:'m4 10 2-6h12l2 6M3 10h18v8H3zM6 18v2M18 18v2M6 14h2M16 14h2',
  clock:'M12 8v5l3 2M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0',
  fault:'m12 3 10 18H2zM12 9v5M12 17v.1', check:'m5 12 4 4L19 6',
  frame:'M4 3h5M3 4v5M15 3h5v5M21 15v5h-5M9 21H4v-5M8 12h8M12 8v8',
  compare:'M5 4v16M19 4v16M2 7l3-3 3 3M16 17l3 3 3-3M10 8h4M10 12h4M10 16h4',
  info:'M12 11v6M12 7v.1M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0',
  moon:'M20 14a8 8 0 0 1-10-10A9 9 0 1 0 20 14',
  sun:'M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1 1M18 18l1 1M5 19l1-1M18 6l1-1M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0',
  money:'M18 7H9a3 3 0 0 0 0 6h6a3 3 0 0 1 0 6H6M12 3v18',
  trash:'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7M14 10v7',
};
const icon = (name,extra='') => `<svg class="icon ${extra}" viewBox="0 0 24 24" aria-hidden="true"><path d="${paths[name] || paths.info}"/></svg>`;
const escape = value => String(value).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const cars = {montero:{name:'Mitsubishi Montero',year:'2002'},camry:{name:'Toyota Camry',year:'2020'},unassigned:{name:'Unassigned car',year:''}};
const records = [
  {id:'montero-today',car:'montero',kind:'snapshot',date:'Dec 10, 2026',group:'Today · Dec 10',day:10,time:'10:42',state:'saved',summary:'2 stored codes · ECU 7E8',coverage:'7 of 7 requested replies saved',stored:2,permanent:1,coolant:86,rpm:812,trim:14.8},
  {id:'camry-recording',car:'camry',kind:'recording',date:'Dec 10, 2026',group:'Today · Dec 10',day:10,time:'09:18',lastTime:'09:24:32',state:'saved',summary:'4 metrics · 6 min 32 sec',coverage:'Recording stopped by you',duration:'6 min 32 sec',count:4,coolant:88,rpm:742,trim:2.3},
  {id:'unassigned',car:'unassigned',kind:'snapshot',date:'Dec 10, 2026',group:'Today · Dec 10',day:10,time:'08:05',state:'interrupted',summary:'3 of 7 requested replies saved',coverage:'Adapter disconnected before the read finished',stored:null,permanent:null,coolant:42,rpm:1204,trim:null},
  {id:'montero-recording',car:'montero',kind:'recording',date:'Dec 9, 2026',group:'Yesterday · Dec 9',day:9,time:'16:20',lastTime:'16:24:08',state:'saved',summary:'6 metrics · 4 min 08 sec',coverage:'Recording stopped by you',duration:'4 min 08 sec',count:6,coolant:84,rpm:798,trim:12.4},
  {id:'montero-before',car:'montero',kind:'snapshot',date:'Dec 8, 2026',group:'Dec 8, 2026',day:8,time:'14:12',state:'saved',summary:'1 stored code · ECU 7E8',coverage:'7 of 7 requested replies saved',stored:1,permanent:1,coolant:83,rpm:846,trim:11.2},
  {id:'camry-snapshot',car:'camry',kind:'snapshot',date:'Dec 8, 2026',group:'Dec 8, 2026',day:8,time:'11:30',state:'saved',summary:'No stored codes reported · ECU 7E8',coverage:'7 of 7 requested replies saved',stored:0,permanent:0,coolant:87,rpm:746,trim:1.6},
];
const defaults = () => ({car:'all',kind:'all',period:'all',state:'all'});
let filters = defaults();
let demo = 'records';
let listScroll = 0;
let comparison = '';
const app = document.querySelector('#app');
const dialog = document.querySelector('#filters');
const form = document.querySelector('#filter-form');
const announce = text => { document.querySelector('#announcement').textContent=text; };
const kindName = r => r.kind==='snapshot'?'Snapshot':'Recording';
const sampleTime = r => r.lastTime || r.time;
const route = () => location.hash.slice(1).split('/').filter(Boolean);
const go = hash => { location.hash=hash; };
const activeFilterCount = () => Object.values(filters).filter(x=>x!=='all').length;
function visibleRecords() {
  if(demo==='empty') return [];
  return records.filter(r=>(filters.car==='all'||r.car===filters.car)&&(filters.kind==='all'||r.kind===filters.kind)&&
    (filters.state==='all'||r.state===filters.state)&&(filters.period==='all'||(filters.period==='today'?r.day===10:r.day>=4)));
}
function filterText() {
  return [filters.car!=='all'?cars[filters.car].name:'',filters.kind!=='all'?(filters.kind==='snapshot'?'Snapshots':'Recordings'):'',
    filters.period!=='all'?(filters.period==='today'?'Today':'Last 7 days'):'',filters.state!=='all'?(filters.state==='saved'?'Saved':'Interrupted'):''].filter(Boolean).join(' · ');
}
function header(title,back='',filter=false,remove=false) {
  const backLabel=back==='diagnostics'?'Back to Diagnostics':back.endsWith('/signals')?'Back to Signals':back.startsWith('record/')?'Back to saved reading':'Back to Saved readings';
  return `<header class="app-bar"><button class="icon-button" data-go="${back}" aria-label="${backLabel}">${icon('back')}</button><h1 id="page-title" tabindex="-1">${title}</h1>${filter?`<button class="icon-button filter-button ${activeFilterCount()?'applied':''}" data-action="filter" aria-label="Filter saved readings${activeFilterCount()?`, ${activeFilterCount()} applied`:''}">${icon('filter')}</button>`:''}${remove?`<button class="icon-button" data-action="delete" aria-label="Delete saved reading" title="Delete saved reading">${icon('trash')}</button>`:''}</header>`;
}
function list() {
  const items=visibleRecords();
  let content='';
  if(activeFilterCount()) content+=`<div class="applied-filters"><p>${escape(filterText())}</p><button class="text-button" data-action="clear">Clear</button></div>`;
  if(!items.length) {
    content+=demo==='empty'?`<section class="empty">${icon('snapshot')}<h2>No saved readings yet</h2><p>Snapshots and metric recordings will appear here with the car and time they were saved.</p><p class="secondary-copy">Collect readings from Diagnostics. Opening this page never starts a read.</p><button class="outline-button" data-go="diagnostics">Back to Diagnostics</button></section>`:
      `<section class="empty">${icon('filter')}<h2>No readings match</h2><p>Try another car, reading type or date. Your saved records are still here.</p><button class="outline-button" data-action="clear">Clear filters</button></section>`;
  } else {
    let previous='';
    for(const r of items) {
      if(previous!==r.group) { if(previous) content+='</section>'; content+=`<section aria-label="${r.group}"><h2 class="date-heading">${r.group}</h2>`; previous=r.group; }
      const car=cars[r.car];
      content+=`<button class="reading-row" data-go="record/${r.id}">${icon(r.kind)}<span><span class="reading-title">${car.name}</span><span class="reading-meta">${car.year?car.year+' · ':''}${r.time} · ${kindName(r)}</span>${r.state==='interrupted'?`<span class="interrupted">${icon('info')}Interrupted</span>`:''}<span class="reading-summary">${r.summary}</span></span>${icon('next','chevron')}</button>`;
    }
    content+='</section>';
  }
  return header('Saved readings','diagnostics',true)+`<main id="main">${content}</main>`;
}
function context(r,compact=false) {
  const car=cars[r.car];
  return `<section class="record-context"><h2>${car.name}${car.year?' · '+car.year:''}</h2><p>${r.date} · ${r.time}</p>${compact?'':`<p class="record-kind">${kindName(r)} · ${r.state==='interrupted'?'Interrupted':'Saved'}${r.kind==='recording'?' · '+r.duration:''}</p>`}<div class="source-caption">${icon(r.kind)}<span>Original saved record · ECU 7E8</span></div></section>`;
}
function destination(name,detail,glyph,target) {
  return `<button class="destination" data-go="${target}">${icon(glyph)}<span><span class="destination-title">${name}</span><span class="destination-detail">${detail}</span></span>${icon('next','chevron')}</button>`;
}
function facts(rows) {
  return `<dl class="facts">${rows.map(([name,value])=>`<div class="fact"><dt>${escape(name)}</dt><dd>${escape(value)}</dd></div>`).join('')}</dl>`;
}
function note(text,attention=false) { return `<div class="notice ${attention?'attention':''}">${icon('info')}<p>${text}</p></div>`; }
function summary(r) {
  const root=`record/${r.id}/`;
  let body=context(r);
  if(r.state==='interrupted') body+=note('The adapter disconnected. Only 3 of 7 requested replies were saved. Missing replies remain unknown.',true);
  if(r.kind==='snapshot') {
    body+=destination('Fault evidence',r.stored===null?'Not captured':r.stored===0?'No stored, pending or permanent codes reported':`${r.stored} stored · 0 pending · ${r.permanent} permanent`,'fault',root+'faults');
    body+=destination('Freeze frames',r.stored?'1 saved frame · P0171':r.stored===null?'Not captured':'No freeze frame returned','frame',root+'freeze');
    body+=destination('Readiness',r.stored===null?'Not captured':'7 complete · 1 incomplete · 1 unsupported','check',root+'readiness');
  }
  body+=destination('Signals',r.kind==='recording'?`${r.count} metrics · Values, time graphs and sources`:'Saved values with original timestamps','recording',root+'signals');
  body+=destination('Compare readings',r.car==='unassigned'?'Car identity not recorded':'Compare with an earlier record for this car','compare',root+'comparison');
  body+=destination('Coverage',r.coverage,'info',root+'coverage');
  body+=destination('Running costs','Check which required inputs are available','money',root+'costs');
  if(r.kind==='recording') body+='<p class="list-note">Fault codes, freeze frames and readiness are captured in separate snapshots.</p>';
  return header('Saved reading','',false,true)+`<main id="main">${body}</main>`;
}
function signalsFor(r) {
  const values=[{id:'rpm',name:'Engine speed',request:'010C',value:r.rpm,unit:'rpm'},
    {id:'coolant',name:'Coolant temperature',request:'0105',value:r.coolant,unit:'°C'},
    {id:'trim',name:'Short-term fuel trim · Bank 1',request:'0106',value:r.trim,unit:'%'}];
  if(r.kind==='recording') values.push({id:'voltage',name:'Control module voltage',request:'0142',value:14.1,unit:'V'});
  if(r.count===6) values.push({id:'load',name:'Calculated load',request:'0104',value:19.2,unit:'%'},{id:'speed',name:'Vehicle speed',request:'010D',value:0,unit:'km/h'});
  return values;
}
function signalValue(s) { return s.value===null?'Not captured':`${s.value>0&&s.unit==='%'?'+':''}${s.value}`; }
function signals(r) {
  return `<div class="section-intro"><h2>Saved signals</h2><p>${r.kind==='recording'?'Last recorded values. Open a metric to inspect its saved time graph.':'Values from this snapshot. They do not update with the car.'}</p></div>`+
    signalsFor(r).map(s=>`<button class="signal-row" data-go="record/${r.id}/signals/${s.id}"><span><strong>${s.name}</strong><small>ECU 7E8 · ${sampleTime(r)}${r.kind==='recording'?' · Last sample':''}</small></span><span class="signal-value">${signalValue(s)}${s.value===null?'':`<small>${s.unit}</small>`}</span>${icon('next','chevron')}</button>`).join('');
}
function signalDetail(r,id) {
  const s=signalsFor(r).find(x=>x.id===id);
  if(!s) return note('This metric is not part of this saved record.');
  let body=`<div class="section-intro"><h2>${s.name}</h2><p>ECU 7E8 · PID ${s.request}</p></div><p class="metric-value">${signalValue(s)}${s.value===null?'':`<span>${s.unit}</span>`}</p><p class="sample-caption">${r.kind==='recording'?'Last saved sample':'Saved sample'} · ${r.date} · ${sampleTime(r)}</p>`;
  if(r.kind==='recording') {
    const offsets=[18,15,16,11,12,8,4,6,2,0];
    const step=s.id==='rpm'?4:s.id==='coolant'?-.2:s.id==='voltage'?.015:s.id==='speed'?0:.1;
    const samples=offsets.map(v=>Number((s.value+v*step).toFixed(s.unit==='rpm'?0:1)));
    const low=Math.min(...samples),high=Math.max(...samples),range=high-low;
    const positions=samples.map((v,i)=>[56+i*37,range?150-(v-low)/range*120:90]);
    const points=positions.map(p=>p.join(',')).join(' ');
    body+=`<svg class="chart" viewBox="0 0 420 210" role="img" aria-label="Illustrative saved ${s.name} samples over ${r.duration}; range ${low} to ${high} ${s.unit}; latest value ${s.value} ${s.unit}"><path class="grid" d="M56 30H390M56 90H390M56 150H390" fill="none"/><polyline points="${points}" fill="none" stroke="currentColor" stroke-width="2.5"/>${positions.map(([x,y])=>`<circle cx="${x}" cy="${y}" r="3" fill="currentColor"/>`).join('')}<text x="44" y="34" text-anchor="end">${high}</text><text x="44" y="154" text-anchor="end">${low}</text><text x="56" y="187">Start</text><text x="390" y="187" text-anchor="end">${r.duration}</text></svg><p class="sample-caption">Sample-data graph · ${s.unit} · ECU 7E8 · Saved window only</p>`;
  } else body+=note(s.value===null?'No value was saved for this request. Missing is not zero.':'This snapshot contains one observation. There is no time trend to display.');
  return body+`<details><summary>Source details</summary>${facts([['Request',s.request],['ECU','7E8'],['Protocol','ISO 15765-4 CAN'],['Observation',r.date+' · '+sampleTime(r)],['Origin','Illustrative adapter capture']])}</details>`;
}
function faults(r) {
  let body='<div class="section-intro"><h2>Reported fault codes</h2><p>Stored, pending and permanent replies stay separate.</p></div>';
  if(r.stored===null) return body+note('Fault-code replies were not saved before the connection ended. The fault state is unknown.');
  if(!r.stored) return body+facts([['Stored codes','None reported'],['Pending codes','None reported'],['Permanent codes','None reported']])+note('These saved replies do not establish the overall condition of the car.');
  const code=(id,title,state,frame=false)=>`<article class="code-record"><div class="code-head"><strong>${id}</strong><span>${state}</span></div><p>${title}</p><p class="sample-caption">ECU 7E8 · ${r.date} · ${r.time}</p>${frame?`<button class="text-button" data-go="record/${r.id}/freeze">Open saved freeze frame</button>`:''}</article>`;
  body+='<section class="evidence-group"><h3>Stored codes</h3>'+code('P0171','System too lean · Bank 1','Stored',true)+(r.stored>1?code('P0300','Random / multiple cylinder misfire detected','Stored'):'')+'</section>';
  body+='<section class="evidence-group"><h3>Pending codes</h3><p class="sample-caption">None reported in the saved reply.</p></section>';
  if(r.permanent) body+='<section class="evidence-group"><h3>Permanent codes</h3>'+code('P0171','System too lean · Bank 1','Permanent')+'</section>';
  return body+note('A code alone does not identify a failed part. Freeze frames show conditions at an earlier event.');
}
function freeze(r) {
  let body='<div class="section-intro"><h2>Freeze frame</h2><p>Conditions retained by the ECU at the fault event.</p></div>';
  if(!r.stored) return body+note(r.stored===null?'Freeze-frame replies were not captured.':'No freeze frame was returned in this saved snapshot.');
  return body+facts([['Associated code','P0171'],['ECU','7E8'],['Engine speed','812 rpm'],['Coolant temperature','86 °C'],['Short-term fuel trim','+14.8 %'],['Vehicle speed','Not captured']])+note(`Retrieved ${r.date} at ${r.time}. The time the fault event occurred was not reported. These values are separate from the snapshot's current signals.`);
}
function readiness(r) {
  const body='<div class="section-intro"><h2>Monitor completion</h2><p>Saved ECU reply · Support and completion are separate states.</p></div>';
  if(r.stored===null) return body+note('The readiness reply was not captured. Completion and support are unknown.');
  return body+facts([['Misfire','Complete'],['Fuel system','Complete'],['Comprehensive components','Complete'],['Catalyst','Complete'],['Heated catalyst','Unsupported'],['Evaporative system','Incomplete'],['Oxygen sensor','Complete'],['Oxygen sensor heater','Complete'],['EGR / VVT','Complete']])+note('Monitor completion does not establish inspection eligibility. This is the state at the saved observation time.');
}
function compare(r) {
  let body='<div class="section-intro"><h2>Compare saved readings</h2><p>Only records with the same original car and reading type are offered.</p></div>';
  const compatible=r.car==='unassigned'?[]:records.filter(x=>x.id!==r.id&&x.car===r.car&&x.kind===r.kind&&x.day<=r.day);
  if(!compatible.length) return body+note(r.car==='unassigned'?'The original car was not recorded. Unassigned readings may be from different cars, so they cannot be paired automatically.':'There is no earlier record of this type for this car.');
  if(!compatible.some(x=>x.id===comparison)) comparison=compatible[0].id;
  const previous=compatible.find(x=>x.id===comparison);
  body+=`<label for="comparison">Earlier reading</label><select id="comparison" class="comparison-select">${compatible.map(x=>`<option value="${x.id}" ${x.id===comparison?'selected':''}>${x.date} · ${x.time} · ${kindName(x)}</option>`).join('')}</select><p class="sample-caption">Matched source · ECU 7E8 · Same protocol and decoder</p>`;
  body+=`<table class="compare-table"><thead><tr><th scope="col">Observation</th><th scope="col">Earlier<small>${previous.time}</small></th><th scope="col">Selected<small>${r.time}</small></th></tr></thead><tbody><tr><td>Engine speed</td><td>${previous.rpm} rpm</td><td>${r.rpm} rpm</td></tr><tr><td>Coolant</td><td>${previous.coolant} °C</td><td>${r.coolant} °C</td></tr><tr><td>Fuel trim · B1</td><td>+${previous.trim} %</td><td>+${r.trim} %</td></tr></tbody></table>`;
  return body+note('Operating conditions have not been matched. A numerical difference does not establish a repair improvement.');
}
function coverage(r) {
  return '<div class="section-intro"><h2>What was saved</h2><p>Coverage describes this collection, not every system in the car.</p></div>'+facts([['Reading type',kindName(r)],['Collection state',r.state==='interrupted'?'Interrupted':'Saved'],['Saved scope',r.kind==='snapshot'?r.coverage:r.count+' selected metrics'],['Responding ECU','7E8'],['Protocol','ISO 15765-4 CAN'],['Origin','Illustrative adapter capture'],['Other controllers','Not established']])+note('A responding ECU and a saved car name do not establish compatibility with every module. Missing replies remain unknown.');
}
function costs() {
  return '<div class="section-intro"><h2>Running costs</h2><p>No supported running-cost calculation is available from this record.</p></div>'+facts([['Measured fuel / energy rate','Not available'],['Distance over the same interval','Not available'],['Price','Not supplied']])+note('A defensible estimate needs these inputs in compatible units. Missing data is never shown as zero cost.');
}
function diagnostics() {
  return header('Diagnostics')+`<main id="main"><div class="section-intro"><p>This draft focuses on Saved readings.</p></div>${destination('Saved readings','Snapshots, recordings and retained ECU evidence','snapshot','')}<p class="list-note">Read and monitor and Adapter remain separate tasks in the app.</p></main>`;
}
const titles={faults:'Fault evidence',freeze:'Freeze frame',readiness:'Readiness',signals:'Signals',comparison:'Compare readings',coverage:'Coverage',costs:'Running costs'};
function render(focus=false) {
  const parts=route();
  let content;
  if(parts[0]==='diagnostics') content=diagnostics();
  else if(parts[0]==='record') {
    const r=records.find(x=>x.id===parts[1]);
    if(!r) content=header('Saved reading')+'<main id="main">'+note('This sample record is unavailable. Return to Saved readings.')+'</main>';
    else if(!parts[2]) content=summary(r);
    else {
      const section=parts[2];
      const back=section==='signals'&&parts[3]?`record/${r.id}/signals`:`record/${r.id}`;
      const body=section==='signals'?(parts[3]?signalDetail(r,parts[3]):signals(r)):
        ({faults,freeze,readiness,comparison:compare,coverage,costs}[section]||costs)(r);
      content=header(parts[3]?signalsFor(r).find(x=>x.id===parts[3])?.name||'Signal':titles[section]||'Saved evidence',back)+`<main id="main">${context(r,true)}${body}</main>`;
    }
  } else content=list();
  app.innerHTML=`<div class="workspace">${content}</div>`;
  if(focus) { document.querySelector('#page-title').focus({preventScroll:true}); window.scrollTo(0,parts.length?0:listScroll); }
}
app.addEventListener('click',event=>{
  const link=event.target.closest('[data-go]');
  if(link) {
    if(!route().length) listScroll=window.scrollY;
    go(link.dataset.go);
    return;
  }
  const action=event.target.closest('[data-action]')?.dataset.action;
  if(action==='filter') {
    for(const key of Object.keys(filters)) form.elements[key].value=filters[key];
    dialog.showModal();
  } else if(action==='clear') { filters=defaults(); listScroll=0; render(); document.querySelector('[data-action="filter"]').focus(); announce(`${visibleRecords().length} saved records. Filters cleared.`); }
  else if(action==='delete') {
    const r=records.find(x=>x.id===route()[1]);
    if(!r) return;
    const car=cars[r.car];
    document.querySelector('#delete-context').textContent=`${car.name}${car.year?' · '+car.year:''} · ${r.date} · ${r.time} · ${kindName(r)}`;
    document.querySelector('#delete-reading').showModal();
  }
});
document.querySelector('#cancel-delete').addEventListener('click',()=>document.querySelector('#delete-reading').close());
document.querySelector('#confirm-delete').addEventListener('click',()=>{
  const index=records.findIndex(x=>x.id===route()[1]);
  if(index>=0) records.splice(index,1);
  comparison=''; document.querySelector('#delete-reading').close(); go('');
  announce('Sample reading deleted. Reload the draft to restore sample data.');
});
app.addEventListener('change',event=>{ if(event.target.id==='comparison') { comparison=event.target.value; render(); document.querySelector('#comparison').focus(); } });
form.addEventListener('submit',event=>{
  event.preventDefault();
  filters=Object.fromEntries(new FormData(form));
  listScroll=0; dialog.close(); render();
  document.querySelector('[data-action="filter"]').focus();
  announce(`${visibleRecords().length} saved records match the filters.`);
});
document.querySelector('#cancel-filters').addEventListener('click',()=>dialog.close());
document.querySelector('#reset-filters').addEventListener('click',()=>{ filters=defaults(); listScroll=0; dialog.close(); render(); document.querySelector('[data-action="filter"]').focus(); announce('Filters cleared.'); });
dialog.addEventListener('click',event=>{ if(event.target===dialog) { const rect=dialog.getBoundingClientRect(); if(event.clientX<rect.left||event.clientX>rect.right||event.clientY<rect.top||event.clientY>rect.bottom) dialog.close(); } });
const theme=document.querySelector('#theme');
function renderTheme() { const dark=document.body.classList.contains('dark'); theme.innerHTML=icon(dark?'sun':'moon'); theme.setAttribute('aria-label',dark?'Use light theme':'Use dark theme'); theme.title=theme.getAttribute('aria-label'); }
theme.addEventListener('click',()=>{ document.body.classList.toggle('dark'); renderTheme(); });
document.querySelector('#demo-state').addEventListener('change',event=>{ demo=event.target.value; filters=defaults(); if(location.hash) go(''); else render(true); });
window.addEventListener('hashchange',()=>render(true));
document.querySelector('.skip').addEventListener('click',event=>{ event.preventDefault(); const main=document.querySelector('#main'); main.tabIndex=-1; main.focus(); main.scrollIntoView(); });
renderTheme(); render();
