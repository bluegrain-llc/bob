const icons = {
  car:'<path d="M5 16H3v-4l2-2 2-4h10l2 4 2 2v4h-2M7 16h10M7 17v2H4v-3m16 0v3h-3v-2M5 11h14M6 14h1m10 0h1"/>',
  bike:'<circle cx="5.5" cy="16" r="3.5"/><circle cx="18.5" cy="16" r="3.5"/><path d="m5.5 16 4-7 4 7h-8m8 0 3.5-7 1.5 7M15 6h2l1.5 3M8 9h3"/>',
  database:'<ellipse cx="12" cy="5" rx="8" ry="3"/><path d="M4 5v14c0 1.7 3.6 3 8 3s8-1.3 8-3V5M4 12c0 1.7 3.6 3 8 3s8-1.3 8-3"/>',
  runs:'<path d="M3 12h4l3-7 4 14 3-7h4"/>',
  list:'<rect x="5" y="4" width="14" height="17" rx="2"/><path d="M9 4V2h6v2M9 13l2 2 4-4"/>',
  book:'<path d="M4 19a2 2 0 0 1 2-2h14V3H6a2 2 0 0 0-2 2v14Zm0 0a2 2 0 0 0 2 2h14"/><path d="M8 7h7m-7 4h5"/>',
  chevron:'<path d="m9 6 6 6-6 6"/>',
  back:'<path d="M20 12H4m6-6-6 6 6 6"/>',
  launch:'<path d="m9 5 11 7-11 7V5Z"/><path d="M5 6v12"/>',
  spark:'<path d="M12 2 14 9l7 3-7 2-2 8-2-8-7-2 7-3 2-7ZM20 3v4m-2-2h4"/>',
  finger:'<path d="M4 8a8 8 0 0 1 16 0M7 11V9a5 5 0 0 1 10 0v3m-7 8c2-3 2-7 2-11m3 12c2-3 3-6 3-8M4 12c0 3-.2 5-1 7m4-6c0 3-.3 5-1 7"/>',
  calendar:'<rect x="3" y="5" width="18" height="16" rx="2"/><path d="M7 3v4m10-4v4M3 10h18m-13 5h3m3 0h2"/>',
  drop:'<path d="M12 3C8 8 5 12 5 15a7 7 0 1 0 14 0c0-3-3-7-7-12Z"/><path d="M9 15a3 3 0 0 0 3 3"/>',
  zap:'<path d="m13 2-9 12h7l-1 8 10-12h-8l1-8Z"/>',
  layers:'<path d="m12 3 9 5-9 5-9-5 9-5zm-9 9 9 5 9-5M3 16l9 5 9-5"/>',
  wrench:'<path d="M21 6a5 5 0 0 1-6.6 6.6l-7.2 7.2a2.1 2.1 0 0 1-3-3l7.2-7.2A5 5 0 0 1 18 3l-3 3 3 3 3-3Z"/>',
  gauge:'<path d="M4 18a9 9 0 1 1 16 0H4Zm8-2 4-5M6 13h1m5-5v1m6 4h1"/>',
  wheel:'<circle cx="12" cy="12" r="9"/><circle cx="12" cy="12" r="3"/><path d="M12 3v6m7 9-5-4M5 18l5-4"/>',
  shield:'<path d="M12 22s7-3 7-9V5l-7-3-7 3v8c0 6 7 9 7 9Z"/><path d="m9 12 2 2 4-4"/>',
  file:'<path d="M6 3h8l4 4v14H6zM14 3v5h4M9 12h6m-6 4h6"/>',
  pulse:'<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M5 12h4l2-4 2 8 2-4h4"/>',
  cost:'<rect x="3" y="6" width="18" height="12" rx="2"/><path d="M7 12h1m8 0h1"/><circle cx="12" cy="12" r="2"/>',
  check:'<circle cx="12" cy="12" r="9"/><path d="m8 12 3 3 5-6"/>',
  half:'<circle cx="12" cy="12" r="9"/><path d="M12 3a9 9 0 0 1 0 18V3Z" fill="currentColor" stroke="none"/>',
  missing:'<circle cx="12" cy="12" r="9"/><path d="M12 7v5m0 4h.01"/>',
  clock:'<circle cx="12" cy="12" r="9"/><path d="M12 7v6l3 2"/>',
  ext:'<path d="M13 4h7v7m0-7-9 9m7 0v6H5V6h6"/>',
  search:'<circle cx="10.5" cy="10.5" r="6"/><path d="m15 15 5 5"/>',
  plus:'<path d="M12 5v14M5 12h14"/>',
  close:'<path d="m6 6 12 12M18 6 6 18"/>',
  square:'<rect x="5" y="5" width="14" height="14" rx="2"/>',
  info:'<circle cx="12" cy="12" r="9"/><path d="M12 11v5m0-8h.01"/>'
};
const icon = (name, small=false) => '<svg class="icon'+(small?' small':'')+'" aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round">'+icons[name]+'</svg>';
const brandIcon = '<svg class="brand-mark" aria-hidden="true" viewBox="0 0 48 48"><path fill="#2458D5" d="M0 0h48v48H0z"/><path fill="#fff" d="M36,15L32,19C30,16 27,14 24,14A10,10 0,1 0,33.2 28H24V22H40V25A16,16 0,1 1,36 15Z"/></svg>';
const labels = {active:"Active", inactive:"Inactive", api:"API only", reference:"Reference only", verified:"Verified", partial:"Partial", missing:"Missing", review:"Needs review", running:"Running", pending:"Queued", conflict:"Conflict", canceled:"Canceled", failed:"Failed", na:"Not applicable"};
const coverageIcons = {verified:"check",partial:"half",missing:"missing",conflict:"missing",review:"clock",running:"clock",pending:"clock",canceled:"square",na:"square",failed:"missing"};
const nav = [["vehicles","car","Vehicle onboarding"],["sources","database","Sources"],["runs","runs","Runs"],["review","list","Review queue"]];
const app = document.querySelector("#app");
const dialog = document.querySelector("#dialog");
const notice = document.querySelector("#notice");
const esc = value => String(value ?? "").replace(/[&<>"']/g, c=>({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"}[c]));
const badge = (type, text=labels[type]) => '<span class="badge '+type+'">'+esc(text)+'</span>';
const coverage = type => '<span class="coverage '+type+'">'+icon(coverageIcons[type] || "info",true)+esc(labels[type] || type)+'</span>';
const button = (text, action, options={}) => '<button type="button" class="button '+(options.style || "")+'" data-action="'+action+'" '+(options.attrs || "")+'>'+(options.icon?icon(options.icon,true):"")+esc(text)+'</button>';
let sources = {};
const state = {
  page:"vehicles", vehicle:null, stage:"wiring", filter:"all", inspectMobile:false,
  vehicles:[], runs:[], staff:null, local:false, ai:false, raw:false, repairUploadLimit:0, documentUploadLimit:0,
  listQuery:"", type:"all", sourceFilter:"all", onlyVehicle:"", progress:null, progressError:""
};
let toastTimer;
let dialogStart;
let progressRead=0;
let busy=0;
const vehicle = () => state.vehicles.find(record=>record.id===state.vehicle);
const vehicleTitle = record => [record.year,record.make,record.model].join(" ");
function vehicleConditions(record) {
  const variant=record.repair_variant || {};
  const labels=[["engine","Engine"],["generation","Generation"],["transmission","Transmission"],
    ["drivetrain","Drivetrain"],["body","Body"],["ecu","ECU"]];
  const values=labels.filter(([field])=>variant[field]).map(([field,label])=>label+" "+variant[field]);
  for(const [name,code] of Object.entries(variant.production || {})) values.push(name+" "+code);
  if(record.build_date) values.push("Built "+record.build_date);
  return values;
}
const vehicleLabel = record => [vehicleTitle(record),...vehicleConditions(record)].join(" · ");
const releaseLabel = record => record.release ? "Release "+record.release : "Not published";
const stagesFor = record => state.progress?.vehicle===record.id ? state.progress.stages : record.stages;
const selectedStage = () => stagesFor(vehicle()).find(stage=>stage.id===state.stage);
const eligibleIn = (stage, method) => method==="AI" ? stage.can_fetch : stage.can_fetch || stage.manual_sources.length;
const titleFor = page => page==="detail" ? "Vehicle onboarding" : nav.find(v=>v[0]===page)?.[2] || "Backoffice";
const can = role => state.staff?.roles.some(r=>r===role || r==="admin");
const stageName = (id,run) => state.vehicles.find(v=>v.id===run.vehicle)?.stages.find(s=>s.id===id)?.name || id;
const runLabel = run => run.created+" UTC";
const runId = run => run.id.slice(0,8);
const endpoint = (id, stage, action) => "/api/runs/"+encodeURIComponent(id)+"/stages/"+encodeURIComponent(stage)+"/"+action;
const vehicleRuns = () => state.progress?.vehicle===state.vehicle ? state.progress.runs : state.runs.filter(run=>run.vehicle===state.vehicle);
const findRun = id => vehicleRuns().find(run=>run.id===id) || state.runs.find(run=>run.id===id);
const pagePaths={vehicles:"/onboarding",sources:"/sources",runs:"/runs",review:"/review"};
function readPageURL() {
  const scoped=location.pathname.match(/^\/onboarding\/([a-z0-9-]+)$/);
  if(scoped) {
    state.page="detail";
    state.vehicle=scoped[1];
  } else {
    state.page=Object.keys(pagePaths).find(page=>pagePaths[page]===location.pathname) || "vehicles";
  }
  state.onlyVehicle=state.page==="runs"?new URLSearchParams(location.search).get("vehicle") || "":"";
  if(state.onlyVehicle) state.vehicle=state.onlyVehicle;
  state.stage="wiring";
  state.filter="all";
  state.inspectMobile=false;
}
function pageURL() {
  if(state.page==="detail") return pagePaths.vehicles+"/"+encodeURIComponent(state.vehicle);
  if(state.onlyVehicle) return pagePaths.runs+"?vehicle="+encodeURIComponent(state.onlyVehicle);
  return pagePaths[state.page];
}
const inProgress = job => ["queued","running"].includes(job.status);
const openJob = job => inProgress(job) || job.status==="review";
const reviewed = job => Array.isArray(job.result?.accepted);
const readyToPublish = run => run.jobs.some(job=>job.status==="review") &&
  run.jobs.every(job=>!inProgress(job) && (job.status!=="review" || reviewed(job)));

function currentWork() {
  const stages=new Map();
  for (const run of vehicleRuns()) {
    for (const job of run.jobs) {
      const previous=stages.get(job.stage);
      const newer=previous && ((job.updated || run.created)>(previous.job.updated || previous.run.created) ||
        ((job.updated || run.created)===(previous.job.updated || previous.run.created) && BigInt(job.event_seq || 0)>BigInt(previous.job.event_seq || 0)));
      if (!previous || (openJob(job) && !openJob(previous.job)) || (openJob(job)===openJob(previous.job) && newer)) {
        stages.set(job.stage,{run,job});
      }
    }
  }
  return stages;
}
function jobBadge(run,job) {
  if(job.status==="published") return badge("verified","Published");
  if(job.status==="queued") return badge("pending");
  if(job.status==="review" && readyToPublish(run)) return badge("verified","Ready to publish");
  if(job.status==="review" && reviewed(job)) return badge("partial","Reviewed");
  return badge(job.status);
}
function stageProgress(stage,work) {
  if(work) return jobBadge(work.run,work.job);
  if(state.progress?.vehicle!==state.vehicle) return badge("inactive","Unknown");
  if(!eligibleIn(stage,"Manual") && !repairSources(stage).length) return badge("inactive","Unavailable");
  return badge("inactive","Not started");
}
function jobActions(run,job) {
  const attrs='data-id="'+esc(run.id)+'" data-stage="'+esc(job.stage)+'"';
  const controls=[];
  if(job.status==="review") controls.push(button(reviewed(job)?"Inspect review":"Review evidence","review-run",{attrs,style:"small tonal"}));
  if(job.status==="published" && job.repair_gaps) controls.push(button("View coverage gaps","review-run",{attrs,style:"small tonal"}));
  if(job.status==="review" && readyToPublish(run) && can("reviewer")) controls.push(button("Publish release","release",{attrs,style:"small primary"}));
  if(can("operator") && openJob(job)) controls.push(button("Cancel stage","cancel-stage",{attrs,style:"small"}));
  if(job.can_resume_original) controls.push(button("Re-upload original file","resume-repair-file",{attrs,style:"small tonal"}));
  if(can("operator") && ["failed","canceled"].includes(job.status) && job.retryable) controls.push(button("Retry stage","retry",{attrs,style:"small tonal"}));
  controls.push(button("Activity","stage-events",{attrs,icon:"clock",style:"small"}));
  return '<div class="section-actions job-actions">'+controls.join("")+'</div>';
}


async function request(path, body, binary=false) {
  const options={credentials:"same-origin"};
  if (body!==undefined) {
    options.method="POST"; options.headers={"Content-Type":binary?"application/octet-stream":"application/json"};
    options.body=binary?body:JSON.stringify(body);
  }
  const response=await fetch(path,options);
  if (response.status===204) return null;
  const payload=await response.json().catch(()=>null);
  if (!response.ok) {
    if (response.status===401) state.staff=null;
    const error=new Error(payload?.error || "The backoffice could not complete the request.");
    error.existingVehicle=payload?.vehicle;
    throw error;
  }
  return payload;
}
async function refresh() {
  const data=await request("/api/workspace");
  state.staff=data.staff;
  sources=data.sources;
  state.vehicles=data.vehicles;
  state.runs=data.runs;
  state.ai=data.ai_configured;
  state.raw=data.raw_configured;
  state.repairUploadLimit=data.repair_upload_limit;
  state.documentUploadLimit=data.document_upload_limit;
  if(!vehicle()) {
    state.onlyVehicle="";
    if(state.page==="detail") state.page="vehicles";
    state.vehicle=state.vehicles[0]?.id;
  }
  if(state.vehicle && (state.page==="detail" || state.onlyVehicle)) await refreshProgress();
}
async function refreshProgress() {
  const id=state.vehicle;
  const read=++progressRead;
  try {
    const progress=await request("/api/vehicles/"+encodeURIComponent(id)+"/onboarding");
    if(read!==progressRead || id!==state.vehicle) return false;
    const changed=!!state.progressError || JSON.stringify(progress)!==JSON.stringify(state.progress);
    state.progress=progress;
    sources=progress.sources;
    state.progressError="";
    return changed;
  } catch(error) {
    if(read!==progressRead || id!==state.vehicle) return false;
    const changed=state.progressError!==error.message || !state.staff;
    state.progressError=error.message;
    return changed;
  }
}
function progressNotice() {
  return state.progressError?'<div class="notice-box error progress-alert" role="status"><span>Could not refresh onboarding progress. '+esc(state.progressError)+'</span>'+button("Refresh","refresh-progress",{style:"small"})+'</div>':"";
}
function renderProgress() {
  const focused=document.activeElement;
  const actionName=focused?.dataset.action;
  const id=focused?.dataset.id;
  const stage=focused?.dataset.stage;
  const value=focused?.dataset.value;
  render();
  if(!focused || focused===document.body) return;
  const match=focused.id?document.getElementById(focused.id):actionName && [...app.querySelectorAll("[data-action]")].find(el=>
    el.dataset.action===actionName && el.dataset.id===id && el.dataset.stage===stage && el.dataset.value===value);
  (match && !match.disabled?match:document.querySelector('[data-action="stage"][aria-pressed="true"]') || document.querySelector("#workspace"))?.focus({preventScroll:true});
}
async function action(actionFn) {
  try { await actionFn(); }
  catch (error) {
    if(!state.staff && !dialog.open) render();
    if(dialog.open) {
      const block=dialog.querySelector(".dialog-content");
      let alert=block.querySelector(".server-error");
      if(!alert) {alert=document.createElement("p");alert.className="notice-box error server-error";alert.role="alert";block.append(alert);}
      alert.textContent=error.message;
      alert.scrollIntoView({block:"nearest"});
    } else toast(error.message);
  }
}
function toast(message) {
  clearTimeout(toastTimer);
  notice.textContent = message;
  toastTimer = setTimeout(()=>{ notice.textContent=""; },4600);
}

function shell(content) {
  const selected = state.page==="detail" ? "vehicles" : state.page;
  const crumb = state.page==="detail"
    ? '<span>Vehicle onboarding</span>'+icon("chevron",true)+'<strong>Vehicle record</strong>'
    : '<strong>'+esc(titleFor(state.page))+'</strong>';
  return '<div class="shell"><aside class="rail"><div class="brand">'+brandIcon+'<div><span class="brand-word">GarageAid</span><span class="brand-sub">Backoffice</span></div></div>'
    +'<nav aria-label="Backoffice">'+nav.map(([id,glyph,name])=>'<button class="rail-link" data-action="nav" data-page="'+id+'"'+(id===selected?' aria-current="page"':'')+'>'+icon(glyph)+esc(name)+'</button>').join("")+'</nav>'
    +'<div class="rail-footer"><a class="rail-link" href="https://github.com/bluegrain-llc/bob/issues/163" target="_blank" rel="noopener">'+icon("book")+'Project plan'+icon("ext",true)+'</a></div></aside>'
    +'<div class="main"><header class="topbar"><div class="crumbs">'+crumb+'</div><div class="mobile-nav"><select class="select-input" id="mobile-nav" aria-label="Backoffice sections">'+nav.map(([id,,name])=>'<option value="'+id+'"'+(id===selected?' selected':'')+'>'+esc(name)+'</option>').join("")+'</select></div><div class="top-actions"><span class="draft-label">Staff workspace</span><button class="avatar" type="button" aria-label="Staff account" data-action="account">GA</button></div></header><main id="workspace" class="workspace" tabindex="-1">'+content+'</main></div></div>';
}

function heading(title, description="", action="") {
  return '<div class="subpage"><div><h1>'+esc(title)+'</h1>'+(description?'<p>'+esc(description)+'</p>':"")+'</div>'+action+'</div>';
}

function stageTable(list,work) {
  if (!list.length) return '<div class="empty"><h3>No stages match this filter</h3>'+button("Show all stages","filter",{attrs:'data-value="all"'})+'</div>';
  return '<div class="table-scroll"><table class="stage-table"><thead><tr><th scope="col">Information stage</th><th scope="col">Progress</th><th scope="col">Coverage</th><th scope="col" class="stage-access">Source access</th><th scope="col"><span class="skip">Details</span></th></tr></thead><tbody>'
    +list.map(stage=>'<tr class="stage-row" data-stage="'+stage.id+'" data-selected="'+(state.stage===stage.id)+'"><td><button class="row-button" data-action="stage" data-id="'+stage.id+'" aria-pressed="'+(state.stage===stage.id)+'" aria-controls="stage-inspector">'+icon(stage.icon,true)+'<span class="stage-title">'+esc(stage.name)+'</span></button><span class="stage-note">'+esc(stage.detail)+'</span></td><td>'+stageProgress(stage,work.get(stage.id))+'</td><td>'+coverage(stage.coverage)+'</td><td class="stage-access">'+badge(stage.access)+'</td><td>'+icon("chevron",true)+'</td></tr>').join("")
    +'</tbody></table></div>';
}

function sourceItem(key) {
  const s=sources[key];
  const name=s.url?'<a href="'+esc(s.url)+'" target="_blank" rel="noopener" class="source-name">'+esc(s.name)+icon("ext",true)+'</a>':'<span class="source-name">'+esc(s.name)+'</span>';
  const readiness=s.readiness && sourceReadiness[s.readiness.status];
  return '<li>'+name+'<div class="source-access">'+badge(s.status)+(s.mode==="API only" ? badge("api") : s.mode==="Reference only" && s.status!=="reference"?badge("reference"):"")+(readiness?badge(...readiness):"")+'</div><p class="source-copy">'+esc(s.reason)+'</p></li>';
}

function repairSources(stage) {
  return stage.can_import ? stage.sources.filter(id=>{
    const routes=sources[id]?.repair_routes;
    return routes?.file || routes?.api;
  }) : [];
}

function repairAttempt(job) {
  return [job?.operation, job?.result?.document_id, job?.result?.document_revision && "Revision "+job.result.document_revision]
    .filter(Boolean).join(" · ");
}

function publishedDocuments(stage) {
  const documents=state.progress?.vehicle===state.vehicle?state.progress.documents:vehicle().published;
  return (documents || []).filter(record=>record.stage===stage && record.document);
}

function inspector(stage,work) {
  function list(title,entries,glyph) {
    return entries.length?'<section class="inspector-section"><h3>'+title+'</h3><ul class="checks">'+entries.map(entry=>'<li>'+icon(glyph,true)+'<span>'+esc(entry)+'</span></li>').join("")+'</ul></section>':"";
  }
  const job=work?.job;
  const run=work?.run;
  const canStart=(!job || !openJob(job)) && can("operator");
  const engine=vehicle().repair_variant?.engine;
  const importOffered=canStart && repairSources(stage).length>0;
  const canImport=importOffered && !!engine;
  const canStartManual=canStart && eligibleIn(stage,"Manual");
  const attempt=repairAttempt(job);
  const repairSource=stage.sources.find(id=>sources[id]?.mode==="Import" && sources[id]?.stage===stage.id);
  const needsImportSource=stage.can_import && canStart && engine && !importOffered;
  const lastUpdate=job?.updated?'<span>Updated '+esc(job.updated)+' UTC</span>':"";
  const failed=job && ["failed","canceled"].includes(job.status);
  const documents=publishedDocuments(stage.id);
  const evidence=stage.verified.filter(title=>!documents.some(record=>record.title===title));
  return '<aside id="stage-inspector" class="stage-sheet inspector" aria-labelledby="stage-title"><div class="inspector-head"><button type="button" class="tool-link mobile-return" data-action="return-stages">'+icon("back",true)+'Back to information stages</button><div class="inspector-title">'+icon(stage.icon)+'<h2 id="stage-title" tabindex="-1">'+esc(stage.name)+'</h2></div><div class="inspector-status">'+badge(stage.coverage)+badge(stage.access)+'<span class="priority">'+esc(stage.priority)+'</span></div></div>'
    +'<section class="inspector-section stage-progress"><h3>Stage progress</h3>'+stageProgress(stage,work)
    +(job?'<div class="job-meta"><span>'+esc((job.operation?"Import":run.method)+" · Run "+runId(run))+'</span>'+(sources[job.source_id]?'<span>'+esc(sources[job.source_id].name)+'</span>':"")+lastUpdate+(job.attempts?'<span>Attempt '+esc(job.attempts)+'</span>':"")+'</div>'
      +(attempt?'<p>'+esc(attempt)+'</p>':"")
      +(job.result?.error?'<p class="notice-box error stage-error">'+esc(job.result.error)+'</p>':"")
      +(failed && !job.retryable && job.restart_reason?'<p class="stage-restart">'+esc(job.restart_reason)+'</p>':"")
      +jobActions(run,job):"")
    +(canImport || canStartManual?'<div class="section-actions">'
      +(canImport?button(stage.id==="procedures"?"Import procedure":"Import document","start-repair-import",{icon:"launch",style:"small tonal"}):"")
      +(canStartManual?button(job?"Start new run":"Start this stage","start-stage",{icon:"launch",style:canImport?"small":"small tonal"}):"")
      +'</div>':"")
    +(importOffered && !engine?'<p class="notice-box warning">Confirm the engine and register an exact vehicle before importing.</p>'
      +button("Add exact vehicle","add-repair-scope",{style:"small tonal"}):"")
    +'</section>'+list("Missing information",stage.gaps,"square")+list("Available evidence",evidence,"check")
    +(documents.length?'<section class="inspector-section"><h3>Published documents</h3><ul class="simple-list">'+
      documents.map(record=>'<li>'+button(record.title,"view-repair-document",{style:"small",attrs:'data-id="'+esc(record.document_run)+'"'})+'</li>').join("")+'</ul></section>':"")
    +'<section class="inspector-section"><h3>Sources</h3>'+(stage.sources.length?'<ul class="evidence-list">'+stage.sources.filter(key=>sources[key]).map(sourceItem).join("")+'</ul>':'<p>No source has been registered for this scope.</p>')
    +(needsImportSource?(repairSource?(can("admin")?button("Source permissions","source-policy",{style:"small",attrs:'data-id="'+esc(repairSource)+'"'}):'<p>Ask an admin to approve this vehicle’s repair source.</p>'):
      button("Register import source","register-repair-source",{style:"small tonal"})):"")+'</section>'
    +'<div class="inspector-foot"><button type="button" class="tool-link" data-action="source-nav">View source registry</button></div></aside>';
}

function detail() {
  const record=vehicle();
  const list=stagesFor(record);
  const work=currentWork();
  const release=state.progress?.vehicle===record.id?state.progress.release:record.release;
  const viewed=list.filter(stage=>{
    const job=work.get(stage.id)?.job;
    if(state.filter==="gaps") return !["verified","na"].includes(stage.coverage);
    if(state.filter==="active") return job && inProgress(job);
    if(state.filter==="action") return job && ["failed","review"].includes(job.status);
    return true;
  });
  let chosen=list.find(s=>s.id===state.stage && viewed.some(v=>v.id===s.id));
  if (!chosen) {chosen=viewed[0]; if (chosen) state.stage=chosen.id;}
  return '<button class="backlink" data-action="nav" data-page="vehicles">'+icon("back",true)+'All vehicles</button><section class="record" aria-label="Vehicle scope"><div><h1>'+esc(vehicleTitle(record))+'</h1><div class="record-context">'+icon(record.type==="Motorcycle"?"bike":"car",true)+'<span>'+esc(record.market)+'</span>'+[...vehicleConditions(record),...record.context].map(value=>'<span class="separator" aria-hidden="true"></span><span>'+esc(value)+'</span>').join("")+(release?badge("verified","Release "+release):"")+'</div></div><div class="actions">'
    +button("Start manually","manual",{icon:"launch",attrs:can("operator")?"":"disabled"})+button("Start with AI","ai",{icon:"spark",style:"primary",attrs:'id="start-ai"'+(state.ai && can("operator")?"":" disabled"),})+'</div></section>'
    +(!state.ai?'<p class="notice-box configure-ai">AI onboarding is unavailable until a Gemini key is configured.</p>':"")
    +progressNotice()+'<div class="workbench'+(state.inspectMobile?' mobile-inspect':'')+'"><section class="panel stage-panel" aria-labelledby="stages-title"><div class="panel-heading"><h2 id="stages-title">Onboarding stages</h2></div><div class="toolbar"><div class="filters" aria-label="Stage filter">'
    +[["all","All stages"],["active","In progress"],["action","Needs action"],["gaps","Coverage gaps"]].map(([id,text])=>'<button type="button" class="filter" data-action="filter" data-value="'+id+'" aria-pressed="'+(state.filter===id)+'">'+text+'</button>').join("")+'</div><button type="button" class="tool-link" data-action="vehicle-runs">'+icon("clock",true)+'Run history</button></div>'
    +stageTable(viewed,work)+'</section>'+(chosen?inspector(chosen,work.get(chosen.id)):"")+'</div>';
}

function vehicleListRows() {
  const query=state.listQuery.trim().toLowerCase();
  const list=state.vehicles.filter(record=>vehicleLabel(record).toLowerCase().includes(query)&&(state.type==="all"||record.type===state.type));
  if (!list.length) return '<div class="empty"><h3>No matching vehicles</h3><p>Change the search or choose a different vehicle type.</p>'+button("Clear filters","clear-filters")+'</div>';
  return '<div class="table-scroll"><table class="list-table"><thead><tr><th scope="col">Vehicle</th><th scope="col">Market</th><th scope="col">Type</th><th scope="col">App coverage</th><th scope="col"></th></tr></thead><tbody>'
    +list.map(record=>'<tr class="list-row"><td><button class="row-button" data-action="vehicle" data-id="'+record.id+'">'+icon(record.type==="Motorcycle"?"bike":"car",true)+esc(vehicleLabel(record))+'</button></td><td>'+esc(record.market)+'</td><td>'+esc(record.type)+'</td><td>'+badge(record.release?"verified":"inactive",releaseLabel(record))+'</td><td class="list-action">'+icon("chevron",true)+'</td></tr>').join("")+'</tbody></table></div>';
}
function vehicleList() {
  return heading("Vehicle onboarding","",can("operator")?button("Add vehicle","add",{style:"primary",icon:"plus"}):"")+'<section class="panel" aria-label="Vehicle list"><div class="list-toolbar"><div class="input-with-icon find">'+icon("search",true)+'<input class="text-input" id="vehicle-search" type="search" aria-label="Search vehicles" placeholder="Search make, model or year" value="'+esc(state.listQuery)+'"></div><select id="vehicle-type" class="select-input" aria-label="Vehicle type"><option value="all">All vehicle types</option><option value="Car" '+(state.type==="Car"?"selected":"")+'>Cars</option><option value="Motorcycle" '+(state.type==="Motorcycle"?"selected":"")+'>Motorcycles</option><option value="Light truck" '+(state.type==="Light truck"?"selected":"")+'>Light trucks</option></select></div><div id="vehicle-list">'+vehicleListRows()+'</div></section>';
}

const sourceReadiness = {
  no_connector: ["inactive","Connector missing"],
  inactive: ["inactive","Inactive"],
  no_cache_bucket: ["inactive","Cache bucket missing"],
  untested: ["pending","Test required"],
  failed: ["failed","Test failed"],
  awaiting_confirmation: ["review","Confirm test"],
  ready: ["verified","Ready to serve"],
  scheduled: ["pending","Run to verify"],
  collected: ["review","Evidence collected"],
  collection_failed: ["failed","Collection failed"],
  published: ["verified","Verified publication"]
};
function readinessCell(s) {
  const r=s.readiness;
  if(!r) return "—";
  const [style,label]=sourceReadiness[r.status];
  const scope=state.vehicles.find(record=>record.id===r.vehicle_id);
  const details=[scope && vehicleLabel(scope),r.tested_at && r.tested_at.slice(0,10)].filter(Boolean);
  return badge(style,label)+
    (details.length?'<span class="secondary-line">'+esc(details.join(" · "))+'</span>':"")+
    (r.error?'<span class="secondary-line">'+esc(r.error)+'</span>':"");
}
function sourceActions(key,s) {
  const actions=[];
  const attrs='data-id="'+esc(key)+'"';
  if(can("admin")) actions.push(button("Permissions","source-policy",{style:"small",attrs}));
  if(state.raw && s.status==="active" && s.retain_raw) actions.push(button("Archive file","raw",{style:"small",attrs}));
  if(s.mode==="API only" && s.status==="active") {
    const r=s.readiness;
    if(can("admin") && ["untested","failed","awaiting_confirmation","ready"].includes(r?.status))
      actions.push(button(r.tested_at?"Retest":"Test API","source-test",{style:"small",attrs}));
    if(can("operator") && r?.status==="ready")
      actions.push(button("Look up vehicle","source-lookup",{style:"small",attrs}));
  }
  return actions.length?'<div class="section-actions source-actions">'+actions.join("")+'</div>':"";
}
function sourceRegistry() {
  const list = Object.entries(sources).filter(([,s])=> state.sourceFilter==="all" || (state.sourceFilter==="api"?s.mode==="API only":state.sourceFilter==="reference"?s.mode==="Reference only":s.status===state.sourceFilter));
  return heading("Sources","",can("operator")?button("Register source","add-source",{style:"primary",icon:"plus"}):"")+'<section class="panel" aria-label="Source registry"><div class="list-toolbar"><select id="source-filter" class="select-input" aria-label="Filter sources">'
    +[["all","All sources"],["active","Active"],["inactive","Inactive"],["api","API only"],["reference","Reference only"]].map(([id,label])=>'<option value="'+id+'"'+(id===state.sourceFilter?' selected':'')+'>'+label+'</option>').join("")+'</select></div>'
    +'<div class="table-scroll"><table class="list-table source-registry-table"><thead><tr><th scope="col">Source</th><th class="source-registry-detail" scope="col">Availability</th><th class="source-registry-detail" scope="col">Access</th><th class="source-registry-detail" scope="col">Readiness</th><th scope="col">Use and limits</th></tr></thead><tbody>'
    +list.map(([key,s])=>{
      const name=s.url?'<a class="source-name" href="'+esc(s.url)+'" target="_blank" rel="noopener">'+esc(s.name)+icon("ext",true)+'</a>':'<span class="source-name">'+esc(s.name)+'</span>';
      const availability=badge(s.status);
      const access=s.mode==="API only"?badge("api"):esc(s.mode);
      const readiness=readinessCell(s);
      const compact='<div class="source-registry-summary"><div class="source-access">'+availability+access+'</div>'+(s.readiness?readiness:"")+'</div>';
      return '<tr id="src-'+esc(key)+'"><td>'+name+compact+'</td><td class="source-registry-detail">'+availability+'</td><td class="source-registry-detail">'+access+'</td><td class="source-registry-detail">'+readiness+'</td><td>'+esc(s.reason)+sourceActions(key,s)+'</td></tr>';
    }).join("")+'</tbody></table></div></section>';
}

function runsPage() {
  const list=state.onlyVehicle?vehicleRuns():state.runs;
  const header=heading("Runs",state.onlyVehicle?vehicleLabel(vehicle()):"",state.onlyVehicle?button("Back to vehicle","detail",{icon:"back"}):"")+(state.onlyVehicle?progressNotice():"");
  if (!list.length) return header+'<section class="panel empty"><h3>No runs</h3><p>Start an information stage from a vehicle record.</p></section>';
  return header+'<section class="panel"><div class="table-scroll"><table class="list-table"><thead><tr><th scope="col">Run</th><th scope="col">Vehicle and stage</th><th scope="col">Status</th><th scope="col">Actions</th></tr></thead><tbody>'
    +list.flatMap(run=>run.jobs.map(job=>{
      const target=state.vehicles.find(v=>v.id===run.vehicle);
      const attempt=repairAttempt(job);
      return '<tr><td>'+esc(runId(run))+'<span class="secondary-line">'+esc((job.operation?"Import":run.method)+" · "+runLabel(run))+'</span></td><td>'+esc(target?vehicleLabel(target):"Vehicle")+'<span class="secondary-line">'+esc(stageName(job.stage,run))+'</span>'+
        (attempt?'<span class="secondary-line">'+esc(attempt)+'</span>':"")+'</td><td>'+jobBadge(run,job)+(job.result?.error?'<span class="secondary-line">'+esc(job.result.error)+'</span>':"")+(!job.retryable && job.restart_reason && ["failed","canceled"].includes(job.status)?'<span class="secondary-line">'+esc(job.restart_reason)+'</span>':"")+'</td><td>'+jobActions(run,job)+'</td></tr>';
    })).join("")+'</tbody></table></div></section>';
}

function reviewPage() {
  const waiting=state.runs.filter(run=>run.jobs.some(job=>job.status==="review"));
  return heading("Review queue","Inspect candidate evidence before a release.")+(waiting.length?'<div class="review-layout"><div class="stack">'+waiting.map(run=>{
    const record=state.vehicles.find(v=>v.id===run.vehicle);
    const jobs=run.jobs.filter(j=>j.status==="review");
    const ready=readyToPublish(run);
    return '<section class="panel box"><h2>'+esc(vehicleLabel(record))+'</h2><p>'+esc(runId(run)+" · "+run.method)+'</p><ul class="simple-list">'+jobs.map(job=>'<li class="section-actions">'+esc(stageName(job.stage,run))+' '+(Array.isArray(job.result?.accepted)?badge("verified","Reviewed"):badge("review"))+' '+button("Inspect evidence","review-run",{attrs:'data-id="'+run.id+'" data-stage="'+job.stage+'"',style:"small"})+'</li>').join("")+'</ul><div class="section-actions review-actions">'
      +button("Publish partial release","release",{style:"primary small",attrs:'data-id="'+run.id+'"'+(ready && can("reviewer")?"":" disabled")})+'</div></section>';
    }).join("")+'</div><section class="panel box"><h3>Partial releases</h3><p>Missing evidence stays visible in the vehicle’s coverage.</p></section></div>':'<section class="panel empty"><h3>Nothing waiting for review</h3><p>Completed stage runs show up here so staff can check their evidence.</p>'+button("View runs","nav",{attrs:'data-page="runs"'})+'</section>');
}

function signin() {
  return '<main class="signin" id="workspace"><section class="panel signin-panel">'+brandIcon+'<h1>GarageAid Backoffice</h1><p>Sign in with an approved staff Google account.</p>'+
    (state.local?button("Open local development session","local-auth",{style:"primary"}):'<a class="button" href="/auth/google">Continue with Google</a>')+'</section></main>';
}
function render() {
  if (!state.staff) {app.innerHTML=signin();return;}
  if (!vehicle() && state.page==="detail") state.page="vehicles";
  const pages={detail,vehicles:vehicleList,sources:sourceRegistry,runs:runsPage,review:reviewPage};
  app.innerHTML=shell(pages[state.page]());
}

function showDialog(title, content, footer, dismiss="Cancel") {
  if (!dialog.open) dialogStart=document.activeElement;
  dialog.innerHTML='<div class="dialog-head"><h2 id="dialog-title">'+esc(title)+'</h2><button type="button" class="button icon-button small" data-action="close" aria-label="Close dialog">'+icon("close",true)+'</button></div><div class="dialog-content">'+content+'</div><div class="dialog-foot">'+button(dismiss,"close")+footer+'</div>';
  if (!dialog.open) dialog.showModal();
  dialog.querySelector("input:not([disabled]), textarea, select, .dialog-foot .primary")?.focus();
}
function closeDialog(restore=true) {
  if (dialog.open) dialog.close();
  if (restore && dialogStart?.isConnected) dialogStart.focus();
}
dialog.addEventListener("cancel",event=>{event.preventDefault();closeDialog();});

let prepared;
function startDialog(method, stageId) {
  const variants=stagesFor(vehicle());
  const selected=variants.find(stage=>stage.id===stageId);
  const work=currentWork();
  const stageOpen=stage=>work.has(stage.id) && openJob(work.get(stage.id).job);
  const runnableStage=stage=>eligibleIn(stage,method) && !stageOpen(stage);
  const initial=selected && runnableStage(selected) ? selected.id : "";
  const content='<p>'+esc(vehicleLabel(vehicle())+" · "+vehicle().market)+'</p>'
    +(method==="AI"?'<label class="field">Request for AI<textarea id="ai-request" placeholder="Check recall campaigns for this vehicle."></textarea></label>':"")
    +'<fieldset id="requested-stages"><legend>Information stages</legend>'+variants.map(stage=>{
      const runnable=runnableStage(stage);
      return '<label><input type="checkbox" name="stage" value="'+stage.id+'" '+((initial===stage.id || (method==="AI" && stage.id==="recalls" && runnable))?"checked ":"")+(runnable?"":"disabled")+'><span>'+esc(stage.name)+(runnable?"":" "+(stageOpen(stage)?stageProgress(stage,work.get(stage.id)):badge(stage.access)))+'</span></label>';
    }).join("")+'</fieldset><label class="field" id="vin-field">VIN <small>Required for an automated identity lookup</small><input class="text-input" id="vin" maxlength="17" autocomplete="off"></label>'
    +(method==="Manual"?'<details id="manual-evidence"><summary>Add source evidence</summary><div class="stack manual-fields"><label class="field">Information stage<select class="select-input" id="entry-stage"><option value="">Choose a stage</option>'+variants.filter(stage=>stage.manual_sources.length && !stageOpen(stage)).map(stage=>'<option value="'+stage.id+'"'+(initial===stage.id?' selected':'')+'>'+esc(stage.name)+'</option>').join("")+'</select></label><label class="field">Approved source<select class="select-input" id="entry-source"></select></label><label class="field">Title<input class="text-input" id="entry-title" maxlength="160"></label><label class="field">Evidence<textarea id="entry-text" maxlength="16000"></textarea></label><label class="field">Citation URL<input class="text-input" id="entry-citation" type="url" maxlength="2048"></label><label class="field">Procedure steps <small>One per line for a guided procedure</small><textarea id="entry-steps" maxlength="16000"></textarea></label></div></details>':"");
  showDialog(method==="AI"?"Start with AI":"Start manually",content,button(method==="AI"?"Review run plan":"Start run","prepare",{style:"primary",attrs:'data-method="'+method+'"'}));
  syncManualSources();
}

function syncManualSources(){
  const field=dialog.querySelector("#entry-stage");
  if(!field) return;
  const metadata=stagesFor(vehicle()).find(stage=>stage.id===field.value);
  dialog.querySelector("#entry-source").innerHTML=(metadata?.manual_sources || []).map(id=>'<option value="'+esc(id)+'">'+esc(sources[id].name)+'</option>').join("");
}
async function prepareRun(method) {
  const stages=[...dialog.querySelectorAll('input[name="stage"]:checked')].map(element=>element.value);
  const vin=dialog.querySelector("#vin").value.trim().toUpperCase();
  const prompt=dialog.querySelector("#ai-request")?.value.trim() || "";
  const title=dialog.querySelector("#entry-title")?.value.trim() || "";
  const text=dialog.querySelector("#entry-text")?.value.trim() || "";
  const citation=dialog.querySelector("#entry-citation")?.value.trim() || "";
  const entryStage=dialog.querySelector("#entry-stage")?.value;
  let entry;
  if (title || text || citation) {
    if (!entryStage || !title || !text || !citation) throw new Error("Enter a stage, title, evidence, and citation URL.");
    const source_id=dialog.querySelector("#entry-source").value;
    entry={stage:entryStage,source_id,title,text,citation,steps:dialog.querySelector("#entry-steps").value.split("\n").map(s=>s.trim()).filter(Boolean)};
    if(!stages.includes(entryStage)) stages.push(entryStage);
  }
  if(!stages.length) throw new Error("Choose at least one available stage.");
  const missing=stagesFor(vehicle()).filter(stage=>stages.includes(stage.id) && entry?.stage!==stage.id &&
    (!stage.can_fetch || (stage.id==="identity" && vin.length!==17)));
  if(missing.length) throw new Error("Add evidence or VIN for "+missing.map(stage=>stage.name).join(", ")+".");
  prepared={id:crypto.randomUUID(),method,stages,vin,entry,vehicle:state.vehicle};
  if(method==="Manual") return launchPrepared();
  const result=await request("/api/ai/plan",{vehicle:state.vehicle,request:prompt,stages,vin_set:vin.length===17});
  prepared.stages=result.stages;
  const chosen=stagesFor(vehicle()).filter(stage=>prepared.stages.includes(stage.id));
  const omitted=stagesFor(vehicle()).filter(stage=>!stage.can_fetch || stages.includes(stage.id) && !prepared.stages.includes(stage.id));
  showDialog("Review AI run",'<p>'+esc(vehicleLabel(vehicle())+" · "+vehicle().market)+'</p><dl class="preflight"><div><dt>Stages</dt><dd>'+chosen.map(stage=>esc(stage.name)).join(", ")+'</dd></div><div><dt>Sources</dt><dd>'+chosen.map(stage=>esc(stage.id==="identity"?"NHTSA vPIC":"NHTSA campaign data")).join(", ")+'</dd></div><div><dt>Skipped</dt><dd>'+esc(omitted.map(s=>s.name).join(", ") || "None")+'</dd></div></dl>',button("Start AI run","launch",{style:"primary",icon:"spark"}));
}
async function launchPrepared() {
  await request("/api/runs",prepared);
  await refresh();
  closeDialog(false);
  state.filter="all";
  selectStage(prepared.stages[0]);
  toast("Run queued.");
}

function importDialog() {
  const stage=selectedStage();
  const procedure=stage.id==="procedures";
  const options=repairSources(stage).map(id=>'<option value="'+esc(id)+'">'+esc(sources[id].name)+'</option>').join("");
  showDialog(procedure?"Import repair procedure":"Import "+stage.name.toLowerCase(),'<p>'+esc(vehicleLabel(vehicle())+" · "+vehicle().market)+'</p>'
    +'<form id="repair-import-form" class="stack" data-vehicle="'+esc(state.vehicle)+'" data-stage="'+esc(stage.id)+'" data-run="'+crypto.randomUUID()+'">'
    +'<label class="field">Source<select class="select-input" id="repair-source" name="source_id" required>'+options+'</select></label>'
    +'<label class="field">'+(procedure?"Operation code":"Subject code")+'<input class="text-input" name="operation" maxlength="100" placeholder="'+(procedure?"head-gasket":"power-distribution")+'" required></label>'
    +'<label class="field">Delivery<select class="select-input" id="repair-delivery" name="delivery" required></select></label>'
    +repairFileField("Approved JSON file",stage.id)+'</form>',
    '<button type="submit" class="button primary" form="repair-import-form">Start import</button>');
  syncRepairDelivery(true);
}

function resumeRepairFile(id,stage) {
  const run=findRun(id);
  const job=run?.jobs.find(item=>item.stage===stage);
  if(!job?.can_resume_original) throw new Error("Refresh the run before re-uploading its original file.");
  const record=state.vehicles.find(item=>item.id===run.vehicle);
  showDialog("Re-upload original file",'<p>'+esc(vehicleLabel(record))+'</p>'
    +'<dl class="preflight"><div><dt>Source</dt><dd>'+esc(sources[job.source_id].name)+'</dd></div>'
    +'<div><dt>Operation</dt><dd>'+esc(job.operation)+'</dd></div></dl>'
    +'<form id="repair-import-form" class="stack" data-vehicle="'+esc(run.vehicle)+'" data-stage="'+esc(stage)+'" data-run="'+esc(run.id)+'">'
    +'<input type="hidden" name="source_id" value="'+esc(job.source_id)+'">'
    +'<input type="hidden" name="operation" value="'+esc(job.operation)+'">'
    +'<input type="hidden" name="delivery" value="approved_import_file">'
    +repairFileField("Original JSON file",stage,true)+'</form>',
    '<button type="submit" class="button primary" form="repair-import-form">Re-upload original</button>');
}

function repairFileField(label,stage,required=false) {
  return '<label class="field" id="repair-file-field">'+esc(label)
    +'<input id="repair-file" name="file" type="file" accept=".json,application/json"'+(required?" required":"")+'>'
    +'<small>Up to '+esc(repairUploadSize(stage))+'</small></label>';
}

function repairUploadLimit(stage) {
  return stage==="procedures"?state.repairUploadLimit:state.documentUploadLimit;
}

function repairUploadSize(stage) {
  const bytes=repairUploadLimit(stage);
  return bytes%1024===0?(bytes/1024).toLocaleString()+" KiB":bytes.toLocaleString()+" bytes";
}

function syncRepairDelivery(changeSource) {
  const source=dialog.querySelector("#repair-source");
  const delivery=dialog.querySelector("#repair-delivery");
  if(changeSource) {
    const routes=sources[source.value].repair_routes;
    delivery.innerHTML=(routes.file?'<option value="approved_import_file">Approved file</option>':"")
      +(routes.api?'<option value="authorized_api_response">Authorized API</option>':"");
  }
  const upload=delivery.value==="approved_import_file";
  dialog.querySelector("#repair-file-field").hidden=!upload;
  const file=dialog.querySelector("#repair-file");
  file.required=upload;
  file.disabled=!upload;
  if(!upload || changeSource) file.value="";
}

async function startRepairImport(form,values,submitter) {
  const upload=values.delivery==="approved_import_file";
  const file=values.file;
  const stage=form.dataset.stage;
  if(upload && (!file?.size || file.size>repairUploadLimit(stage))) throw new Error("Select an approved JSON file up to "+repairUploadSize(stage)+".");
  const query=new URLSearchParams({
    id:form.dataset.run,vehicle:form.dataset.vehicle,source_id:values.source_id,
    operation:values.operation,delivery:values.delivery,stage
  });
  busy++;
  const label=submitter.textContent;
  submitter.disabled=true;
  submitter.textContent=upload?"Uploading…":"Starting…";
  try {
    const {status,archive_restored}=await request("/api/repair-imports?"+query,upload?file:new Blob(),true);
    await refresh();
    closeDialog(false);
    if(state.page!=="detail" || state.vehicle!==form.dataset.vehicle) await openVehicle(form.dataset.vehicle);
    state.filter="all";
    selectStage(stage);
    if(archive_restored) toast("Original archive available.");
    else if(status==="queued") toast("Repair import queued.");
  } finally {
    busy--;
    if(submitter.isConnected) {
      submitter.disabled=false;
      submitter.textContent=label;
    }
  }
}

function tighteningDetails(step) {
  const units={newton_metre:"N·m",pound_foot:"lb·ft",pound_inch:"lb·in",kilogram_force_metre:"kgf·m",degree:"°"};
  return (step?.torque || []).map(sequence=>'<details><summary>'+esc(sequence.fastener+" · "+sequence.location)+'</summary><ol>'+
    sequence.passes.map(pass=>{
      const measurement=String(pass.value)+(pass.max_value===undefined?"":"–"+pass.max_value);
      return '<li>'+esc((pass.action==="tighten"?"Tighten":"Loosen")+" to "+measurement+" "+units[pass.unit])+
        (pass.fastener_order.length?'<div>'+esc(pass.fastener_order.join(" → "))+'</div>':"")+'</li>';
    }).join("")+'</ol></details>').join("");
}

function documentDetails(record) {
  const doc=record.document;
  if(!doc) return "";
  const assets=doc.assets.map(asset=>{
    const url=asset.download?.replace(/^\/v1\/vehicle-information\//,"/api/vehicles/") || asset.url;
    return '<li><a href="'+esc(url)+'" target="_blank" rel="noopener noreferrer">'+esc(asset.title)+'</a></li>';
  });
  const sections=doc.sections.map(section=>'<details><summary>'+esc(section.title)+'</summary><p>'+esc(section.text)+'</p></details>');
  const pins=doc.pins.map(pin=>'<li>'+esc([pin.connector,pin.terminal,pin.function,pin.wire_color].filter(Boolean).join(" · "))+'</li>');
  const tests=doc.diagnostic_tests.map(test=>'<li><strong>'+esc(test.instruction)+'</strong><dl><dt>Conditions</dt><dd>'+esc(test.conditions)+'</dd><dt>Expected result</dt><dd>'+esc(test.expected_result)+'</dd></dl></li>');
  return (assets.length?'<h3>Files and links</h3><ul>'+assets.join("")+'</ul>':"")
    +sections.join("")
    +(pins.length?'<h3>Connector terminals</h3><ul>'+pins.join("")+'</ul>':"")
    +(tests.length?'<h3>Diagnostic tests</h3><ol>'+tests.join("")+'</ol>':"")
    +tighteningDetails({torque:doc.tightening});
}

function repairReviewSummary(record) {
  const procedure=record.procedure;
  if(!procedure) return "";
  const engine=procedure.applicability[record.applicability_index]?.variant?.engine;
  return (engine?'<div><dt>Engine</dt><dd>'+esc(engine)+'</dd></div>':"")
    +(procedure.provenance.original_oem?'<div><dt>OEM</dt><dd>'+esc(procedure.provenance.original_oem)+'</dd></div>':"")
    +(procedure.warnings.length?'<div><dt>Warnings</dt><dd><ul>'+procedure.warnings.map(warning=>'<li>'+esc(warning.text)+'</li>').join("")+'</ul></dd></div>':"");
}

async function inspectRun(id,stage) {
  const run=findRun(id);
  const {result,can_publish,editable}=await request(endpoint(id,stage,"review"));
  const record=state.vehicles.find(v=>v.id===run.vehicle);
  const options=result?.records || [];
  const lines=options.map((record,index)=>'<li class="candidate"><label class="candidate-choice"><input type="checkbox" name="accept" value="'+index+'" '+(result.accepted?.includes(index)?'checked ':'')+(!can("reviewer") || !can_publish?'disabled':'')+'><strong>'+esc(record.title)+'</strong></label><dl class="candidate-fields"><div><dt>Evidence</dt><dd>'+esc(record.text)+'</dd></div><div><dt>Source</dt><dd><a href="'+esc(record.citation)+'" target="_blank" rel="noopener">'+esc(record.attribution)+'</a></dd></div>'+repairReviewSummary(record)+'</dl>'
    +(record.steps?.length?'<ol>'+record.steps.map((step,offset)=>'<li>'+esc(step)+tighteningDetails(record.procedure?.steps?.[offset])+'</li>').join("")+'</ol>':"")
    +(record.procedure?'<details><summary>Structured applicability and procedure</summary><pre class="source-result" tabindex="0" aria-label="Structured procedure">'+esc(JSON.stringify(record.procedure,null,2))+'</pre></details>':"")
    +documentDetails(record)+'</li>');
  const gaps=result?.gaps || [];
  const diagnostics=result?.repair?.gaps || [];
  const attempt=repairAttempt(run.jobs.find(job=>job.stage===stage));
  showDialog(editable?"Review candidate evidence":"Repair coverage gaps",'<p>'+esc(vehicleLabel(record)+" · "+stageName(stage,run))+'</p>'
    +(attempt?'<p>'+esc(attempt)+'</p>':"")
    +(lines.length?'<ul class="simple-list">'+lines.join("")+'</ul>':diagnostics.length?"":'<p>No candidate records. You can review this stage as a gap.</p>')
    +(lines.length && !can_publish?'<p class="notice-box warning">This source permits staff review. Ask an admin to verify publication rights before accepting a record.</p>':"")
    +(diagnostics.length?'<div class="notice-box warning">'+(editable?'<strong>Coverage gaps</strong>':"")+'<ul class="simple-list">'+diagnostics.map(gap=>
      '<li>'+(gap.field?'<strong>'+esc(gap.field)+'</strong><br>':"")+esc(gap.reason)+" "+esc(gap.next_action)+
      (gap.citation?' <a href="'+esc(gap.citation)+'" target="_blank" rel="noopener">Source citation</a>':"")+'</li>').join("")+'</ul></div>':"")+
    (gaps.length?'<div class="notice-box warning"><strong>Still missing</strong><ul>'+gaps.map(gap=>'<li>'+esc(gap)+'</li>').join("")+'</ul></div>':""),
    editable && can("reviewer")?button("Save review","approve",{style:"primary",attrs:'data-id="'+id+'" data-stage="'+stage+'"'}):"",editable?"Cancel":"Close");
}

const eventLabels={queued:"Queued",running:"Started",resumed:"Resumed",review:"Evidence ready for review",reviewed:"Review saved",failed:"Failed",canceled:"Canceled",retried:"Retry queued",published:"Published"};
async function showStageEvents(id,stage) {
  const run=findRun(id);
  const {events}=await request(endpoint(id,stage,"events"));
  const entries=events.map(event=>'<li><div><strong>'+esc(eventLabels[event.event] || event.event)+'</strong><span>'+esc(event.at)+' UTC</span></div>'+(event.message?'<p>'+esc(event.message)+'</p>':"")+'</li>').join("");
  showDialog("Stage activity",'<p>'+esc(stageName(stage,run)+" · Run "+runId(run))+'</p>'+
    (entries?'<ol class="activity-list">'+entries+'</ol>':'<p>No activity was recorded for this stage.</p>'),"","Close");
}
function confirmCancel(id,stage) {
  const run=findRun(id);
  const job=run.jobs.find(item=>item.stage===stage);
  showDialog("Cancel stage",'<p>'+esc(stageName(stage,run)+" · Run "+runId(run))+'</p><p>'+
    (job.status==="review"?"Canceling removes the candidate evidence and any saved review for this attempt.":"Canceling stops this stage from producing candidate evidence.")+'</p>',
    button("Cancel stage","cancel-run",{style:"primary",attrs:'data-id="'+esc(id)+'" data-stage="'+esc(stage)+'"'}),"Keep stage");
}

function showRelease(id) {
  const run=findRun(id);
  showDialog("Publish partial release",'<p>'+esc(vehicleLabel(state.vehicles.find(v=>v.id===run.vehicle)))+'</p><div class="notice-box">Only accepted, licensed records are published. Missing and inactive stages stay visible.</div>',button("Publish release","publish",{style:"primary",attrs:'data-id="'+id+'"'}));
}
const repairPermissions=[["procedure_file","Approved files"],["procedure_api","Authorized API"]];
const retentionPermissions=[["retain_raw","Retain source files"],["retain_derived","Retain normalized records"],["publish","Publish reviewed records"]];
function sourcePolicy(id){
  const s=sources[id];
  const connectorApproval=s.repair_connector_configured===true?
    '<label><input type="checkbox" name="approve_repair_api_connector"> Approve the replacement repair API connector</label>':
    s.repair_connector_configured===false?'<p>Install a repair API connector to restore imports.</p>':"";
  const rawSetup=s.retain_raw && !state.raw?'<p>Configure the private evidence bucket to retain originals.</p>':"";
  const approvedImports=s.mode==="Import" && s.repair_routes?
    '<fieldset><legend>Approved repair imports</legend>'+repairPermissions.map(([key,label])=>
      '<label><input type="checkbox" name="'+key+'" '+(s[key]?"checked":"")+'> '+label+'</label>').join("")+connectorApproval+rawSetup+'</fieldset>':"";
  const permissions=s.mode==="API only"
    ? '<label class="field">Approved cache lifetime in hours<input class="text-input" id="source-cache-hours" type="number" min="0" max="168" step="1" required value="'+s.cache_hours+'"><small>Use 0 for live lookups. Enter a duration only if the agreement permits caching.</small></label>'
    : s.mode==="Reference only" ? ""
    : '<fieldset><legend>Permitted uses</legend>'+retentionPermissions.map(([key,label])=>'<label><input type="checkbox" name="'+key+'" '+(s[key]?"checked":"")+'> '+label+'</label>').join("")+'</fieldset>';
  showDialog("Source permissions",'<p>'+esc(s.name)+'</p><label class="field">Availability<select class="select-input" id="source-status"><option value="inactive">Inactive</option><option value="active" '+(s.status==="active"?"selected":"")+'>Active</option></select></label><label class="field">License or agreement<textarea id="source-license" maxlength="2000">'+esc(s.license)+'</textarea></label>'+permissions+approvedImports,
    button("Save permissions","save-policy",{style:"primary",attrs:'data-id="'+esc(id)+'" data-revision="'+esc(s.revision)+'"'}));
}
function sourceLookupDialog(id, test){
  const source=sources[id];
  const candidates=state.vehicles.filter(record=>!source.vehicle || record.id===source.vehicle);
  const options=candidates.map(record=>'<option value="'+esc(record.id)+'" '+(state.vehicle===record.id?"selected":"")+'>'+esc(vehicleLabel(record)+" · "+record.market+(record.context.length?" · "+record.context.join(", "):""))+'</option>').join("");
  const context=test?'<p>Run a live request. Review the result before allowing staff lookups.</p>':"";
  showDialog(test?"Test source API":"Look up vehicle",'<p>'+esc(source.name)+'</p>'+context+(options?'<label class="field">Vehicle<select class="select-input" id="source-vehicle">'+options+'</select></label>':'<p>Add a vehicle before using this source.</p>'),
    options?button(test?"Run test":"Look up","run-source-request",{style:"primary",attrs:'data-id="'+esc(id)+'" data-operation="'+(test?"test":"lookup")+'"'}):"");
}
async function runSourceRequest(element){
  const {id,operation}=element.dataset;
  const vehicle=dialog.querySelector("#source-vehicle").value;
  element.disabled=true;
  element.textContent=operation==="test"?"Testing…":"Looking up…";
  try {
    const result=await request("/api/sources/"+encodeURIComponent(id)+"/"+operation,{vehicle});
    if(operation==="test") {
      await refresh();
      renderProgress();
    }
    if(!dialog.open || !element.isConnected) return;
    const payload=JSON.stringify(result.data,null,2);
    const location=result.served_from==="cache"?"Cached response":"Live provider response";
    const cacheNote={stored:"Saved to the private cache.",provider_policy:"The provider’s response policy prevented caching.",unavailable:"The cache was unavailable."}[result.cache_status];
    showDialog(location,'<p>'+esc(sources[id].name+" · "+vehicleLabel(state.vehicles.find(record=>record.id===vehicle)))+'</p>'+
      (cacheNote?'<p>'+esc(cacheNote)+'</p>':"")+
      '<pre class="source-result" tabindex="0" aria-label="API response">'+esc(payload)+'</pre>',
      result.test_id?button("Confirm test","save-source-confirmation",{style:"primary",attrs:'data-id="'+esc(id)+'" data-test="'+esc(result.test_id)+'"'}):"","Done");
  } catch (error) {
    if(operation==="test") {
      await refresh().catch(()=>{});
      renderProgress();
    }
    throw error;
  } finally {
    element.disabled=false;
    element.textContent=operation==="test"?"Run test":"Look up";
  }
}
function archiveDialog(id){
  showDialog("Archive source file",'<p>'+esc(sources[id].name)+'</p><label class="field">Original source file<input id="raw-file" type="file"></label><small>The private archive accepts files up to 8 MiB.</small>',button("Archive file","save-raw",{style:"primary",attrs:'data-id="'+id+'"'}));
}

function sourceDialog(repair=false) {
  const record=vehicle();
  const scope=stagesFor(record).filter(stage=>!repair || stage.can_import);
  const selected=state.stage;
  showDialog(repair?"Register import source":"Register source",'<form id="source-form" class="stack"><label class="field">Source name<input class="text-input" name="name" maxlength="70" required></label><label class="field">Source URL<input class="text-input" name="url" type="url" placeholder="https://…" required></label><label class="field">Access mode<select class="select-input" name="mode"><option>Reference only</option><option'+(repair?" selected":"")+'>Import</option><option>API only</option><option>Manual entry</option></select></label><label class="field">Information stage <small>'+esc(vehicleLabel(record))+'</small><select class="select-input" name="stage"><option value="">Source registry only</option>'+scope.map(stage=>'<option value="'+stage.id+'"'+(selected===stage.id?" selected":"")+'>'+esc(stage.name)+'</option>').join("")+'</select></label><label class="field">Notes on permitted use<textarea name="reason" maxlength="220" placeholder="Record the scope, rights or approval needed."></textarea></label><div class="notice-box">New sources start inactive until their permitted uses are reviewed.</div></form>','<button type="submit" class="button primary" form="source-form">Save source</button>');
}

function addDialog(record) {
  const types=["Car","Motorcycle","Light truck"].map(type=>'<option '+(record?.type===type?"selected":"")+'>'+type+'</option>').join("");
  showDialog(record?"Add exact vehicle":"Add vehicle",'<form id="vehicle-form" class="stack"'+(record?' data-repair-stage="'+esc(state.stage)+'"':"")+'>'
    +'<div class="field-grid"><label class="field">Make<input class="text-input" name="make" maxlength="80" required value="'+esc(record?.make)+'"></label>'
    +'<label class="field">Model<input class="text-input" name="model" maxlength="80" required value="'+esc(record?.model)+'"></label></div>'
    +'<div class="field-grid"><label class="field">Model year<input class="text-input" name="year" type="number" min="1885" max="2100" required value="'+esc(record?.year)+'"></label>'
    +'<label class="field">Vehicle type<select class="select-input" name="type">'+types+'</select></label></div>'
    +'<label class="field">Market<input class="text-input" name="market" value="'+esc(record?.market || "United States")+'" maxlength="80" required></label>'
    +'<label class="field">Configuration <small>Optional</small><input class="text-input" name="config" maxlength="100"></label>'
    +'<div class="field-grid"><label class="field">Confirmed engine code<input class="text-input" name="engine" maxlength="100" '+(record?"required":"")+'><small>Required for repair imports</small></label>'
    +'<label class="field">Confirmed transmission code<input class="text-input" name="transmission" maxlength="100"></label></div>'
    +'<label class="field">Confirmed build date<input class="text-input" name="build_date" type="date"></label>'
    +'<details><summary>Equipment and production codes</summary><div class="field-grid">'
    +[["generation","Generation"],["drivetrain","Drivetrain code"],["body","Body code"],["ecu","ECU code"]].map(([key,label])=>
      '<label class="field">'+label+'<input class="text-input" name="'+key+'" maxlength="100"></label>').join("")
    +'</div><label class="field">Production conditions <small>One confirmed name=code per line</small><textarea name="production" maxlength="3200"></textarea></label></details></form>',
    '<button type="submit" class="button primary" form="vehicle-form">Save vehicle</button>');
}

function navigate(page, focus=true) {
  state.page=page;
  if (page!=="runs") state.onlyVehicle="";
  if(pageURL()!==location.pathname+location.search) history.pushState(null,"",pageURL());
  render();
  window.scrollTo(0,0);
  if (focus) document.querySelector("#workspace")?.focus({preventScroll:true});
}
async function openVehicle(id) {
  if(state.vehicle!==id) {
    state.progress=null;
    state.progressError="";
  }
  state.vehicle=id;
  state.stage="wiring";
  state.filter="all";
  state.inspectMobile=false;
  navigate("detail");
  if(await refreshProgress() && state.page==="detail" && !dialog.open) renderProgress();
}
function selectStage(id) {
  state.stage=id;
  const compact=window.matchMedia("(max-width:880px)").matches;
  state.inspectMobile=compact;
  render();
  if(compact) {
    document.querySelector("#stage-title")?.focus({preventScroll:true});
    document.querySelector("#stage-inspector")?.scrollIntoView({block:"start"});
  } else {
    document.querySelector('[data-action="stage"][data-id="'+id+'"]')?.focus({preventScroll:true});
  }
}

const actions = {
  nav:element=>{state.onlyVehicle="";state.sourceFilter="all";navigate(element.dataset.page);},
  vehicle:element=>openVehicle(element.dataset.id),
  "open-existing-vehicle":async element=>{
    const stage=element.dataset.stage;
    closeDialog(false);
    await refresh();
    await openVehicle(element.dataset.id);
    if(stage) selectStage(stage);
  },
  stage:element=>selectStage(element.dataset.id),
  filter:element=>{state.filter=element.dataset.value;state.inspectMobile=false;render();document.querySelector('[data-action="filter"][data-value="'+state.filter+'"]')?.focus({preventScroll:true});},
  manual:()=>startDialog("Manual"),
  ai:()=>startDialog("AI"),
  "start-stage":()=>startDialog("Manual",state.stage),
  "start-repair-import":importDialog,
  "view-repair-document":element=>{
    const record=publishedDocuments(state.stage).find(value=>value.document_run===element.dataset.id);
    if(!record) throw new Error("Refresh the vehicle’s published documents.");
    showDialog(record.title,'<p>'+esc(record.text)+'</p><p><a href="'+esc(record.citation)+'" target="_blank" rel="noopener noreferrer">'+
      esc(record.attribution)+'</a> · '+esc(record.document.provenance.revision)+'</p>'+documentDetails(record),"","Close");
  },
  "resume-repair-file":element=>resumeRepairFile(element.dataset.id,element.dataset.stage),
  "add-repair-scope":()=>addDialog(vehicle()),
  "register-repair-source":()=>sourceDialog(true),
  "source-nav":()=>{const stage=selectedStage();state.sourceFilter=stage.access==="api"?"api":stage.access==="inactive"?"inactive":"all";navigate("sources");},
  detail:()=>navigate("detail"),
  "vehicle-runs":()=>{state.onlyVehicle=state.vehicle;navigate("runs");},
  "stage-events":e=>showStageEvents(e.dataset.id,e.dataset.stage),
  "refresh-progress":async ()=>{await refreshProgress();renderProgress();},
  prepare:element=>prepareRun(element.dataset.method),
  launch:launchPrepared,
  close:()=>closeDialog(),
  add:()=>addDialog(),
  "add-source":()=>sourceDialog(),
  "source-policy":element=>sourcePolicy(element.dataset.id),
  "source-test":element=>sourceLookupDialog(element.dataset.id,true),
  "source-lookup":element=>sourceLookupDialog(element.dataset.id,false),
  "run-source-request":runSourceRequest,
  "save-source-confirmation":async element=>{
    await request("/api/sources/"+encodeURIComponent(element.dataset.id)+"/confirm",{test_id:element.dataset.test});
    await refresh();
    closeDialog(false);
    renderProgress();
    toast("Source test confirmed.");
  },
  raw:element=>archiveDialog(element.dataset.id),
  "save-raw":async element=>{
    const file=dialog.querySelector("#raw-file").files[0];
    if(!file || file.size>8388608) throw new Error("Select a file up to 8 MiB.");
    await request("/api/sources/"+element.dataset.id+"/raw",file,true);closeDialog();toast("Source file archived.");
  },
  "save-policy":async element=>{
    const id=element.dataset.id;
    const body={revision:Number(element.dataset.revision),status:dialog.querySelector("#source-status").value,license:dialog.querySelector("#source-license").value.trim()};
    const cache=dialog.querySelector("#source-cache-hours");
    if(cache && !cache.reportValidity()) return;
    body.cache_hours=cache?cache.valueAsNumber:0;
    for(const [name] of [...retentionPermissions,...repairPermissions]) body[name]=dialog.querySelector('[name="'+name+'"]')?.checked || false;
    if(dialog.querySelector('[name="approve_repair_api_connector"]')?.checked) body.approve_repair_api_connector=true;
    await request("/api/sources/"+id,body);await refresh();closeDialog(false);render();toast("Source permissions updated.");
  },
  "return-stages":()=>{state.inspectMobile=false;render();document.querySelector('[data-action="stage"][data-id="'+state.stage+'"]')?.focus();},
  "clear-filters":()=>{state.listQuery="";state.type="all";render();document.querySelector("#vehicle-search")?.focus();},
  "cancel-stage":e=>confirmCancel(e.dataset.id,e.dataset.stage),
  "cancel-run":async e=>{
    await request(endpoint(e.dataset.id,e.dataset.stage,"cancel"),{});
    await refresh();closeDialog();renderProgress();toast("Stage canceled.");
  },
  retry:async e=>{await request(endpoint(e.dataset.id,e.dataset.stage,"retry"),{});await refresh();renderProgress();toast("Stage queued.");},
  "review-run":element=>inspectRun(element.dataset.id,element.dataset.stage),
  approve:async e=>{
    const accept=[...dialog.querySelectorAll('[name="accept"]:checked')].map(input=>Number(input.value));
    await request(endpoint(e.dataset.id,e.dataset.stage,"review"),{accept});await refresh();closeDialog();renderProgress();toast("Stage review saved.");
  },
  release:element=>showRelease(element.dataset.id),
  publish:async e=>{
    const run=findRun(e.dataset.id);
    await request("/api/runs/"+run.id+"/publish",{});await refresh();closeDialog();
    if(state.page==="detail") renderProgress(); else await openVehicle(run.vehicle);
    toast("Partial release published.");
  },
  account:()=>showDialog("Staff account",'<p><strong>'+esc(state.staff.email || state.staff.subject)+'</strong></p><p>'+esc(state.staff.roles.join(", "))+'</p>',button("Sign out","signout",{style:"primary"})),
  signout:async ()=>{await request("/api/auth/logout",{});closeDialog(false);state.staff=null;render();},
  "local-auth":async ()=>{await request("/api/auth/local",{});await refresh();render();}
};
document.addEventListener("click",event=>{
  const active=event.target.closest("[data-action]");
  if(active && !active.disabled) {
    const perform=actions[active.dataset.action];
    if(perform) action(async ()=>{busy++;active.disabled=true;try{await perform(active);}finally{busy--;if(active.isConnected) active.disabled=false;}});
    return;
  }
  const row=event.target.closest("tr[data-stage]");
  if(row){selectStage(row.dataset.stage);return;}
  const vehicleRow=event.target.closest("tr.list-row");
  if(vehicleRow?.querySelector('[data-action="vehicle"]')) action(()=>openVehicle(vehicleRow.querySelector('[data-action="vehicle"]').dataset.id));
});
document.addEventListener("input",event=>{
  if(event.target.id==="vehicle-search"){
    state.listQuery=event.target.value;
    document.querySelector("#vehicle-list").innerHTML=vehicleListRows();
  }
});
document.addEventListener("change",event=>{
  if(event.target.id==="mobile-nav"){state.onlyVehicle="";navigate(event.target.value);}
  if(event.target.id==="vehicle-type"){state.type=event.target.value;document.querySelector("#vehicle-list").innerHTML=vehicleListRows();}
  if(event.target.id==="source-filter"){state.sourceFilter=event.target.value;render();document.querySelector("#source-filter").focus();}
  if(event.target.id==="entry-stage") syncManualSources();
  if(event.target.id==="repair-source" || event.target.id==="repair-delivery") syncRepairDelivery(event.target.id==="repair-source");
});
document.addEventListener("submit",event=>{
  if(!["vehicle-form","source-form","repair-import-form"].includes(event.target.id)) return;
  event.preventDefault();
  const form=event.target;
  const f=Object.fromEntries(new FormData(form));
  if(form.id==="repair-import-form") {
    if(event.submitter && !event.submitter.disabled) action(()=>startRepairImport(form,f,event.submitter));
    return;
  }
  action(async()=>{
    if(form.id==="source-form"){
      await request("/api/sources",{...f,vehicle:f.stage?state.vehicle:null,stage:f.stage||null,status:"inactive"});
      await refresh();closeDialog(false);state.sourceFilter="inactive";navigate("sources");toast("Source registered as inactive.");
    } else {
      const engine=f.engine.trim();
      const variant=Object.fromEntries(["engine","transmission","generation","drivetrain","body","ecu"]
        .map(key=>[key,f[key].trim()]).filter(([,value])=>value));
      const production=f.production.split("\n").map(line=>line.trim()).filter(Boolean).map(line=>{
        const separator=line.indexOf("=");
        const name=line.slice(0,separator).trim();
        const code=line.slice(separator+1).trim();
        if(separator<1 || !name || !code) throw new Error("Enter each production condition as name=code.");
        return [name,code];
      });
      if(new Set(production.map(([name])=>name.toLowerCase())).size!==production.length) {
        throw new Error("Enter each production condition once.");
      }
      if(production.length) variant.production=Object.fromEntries(production);
      if(Object.keys(variant).length && !engine) throw new Error("Enter the confirmed engine code with the vehicle conditions.");
      let result;
      try {
        result=await request("/api/vehicles",{id:"new",year:f.year,make:f.make.trim(),model:f.model.trim(),type:f.type,market:f.market.trim(),context:f.config.trim()?[f.config.trim()]:[],
          repair_variant:engine?variant:undefined,build_date:f.build_date || undefined});
      } catch(error) {
        if(!error.existingVehicle) throw error;
        showDialog("Vehicle already registered","<p>"+esc(error.message)+"</p>",
          button("Open vehicle","open-existing-vehicle",{style:"primary",
            attrs:'data-id="'+esc(error.existingVehicle)+'" data-stage="'+esc(form.dataset.repairStage)+'"'}));
        return;
      }
      await refresh();closeDialog(false);await openVehicle(result.id);
      if(form.dataset.repairStage) selectStage(form.dataset.repairStage);
      toast("Vehicle registered.");
    }
  });
});
window.addEventListener("popstate",()=>{
  closeDialog(false);
  readPageURL();
  if(state.staff && !vehicle()) {
    state.onlyVehicle="";
    if(state.page==="detail") state.page="vehicles";
  }
  render();
  if(state.staff && (state.page==="detail" || state.onlyVehicle)) {
    action(async()=>{if(await refreshProgress() && !dialog.open) renderProgress();});
  }
});
readPageURL();
(async()=>{
  try {
    state.local=(await request("/api/auth/config")).local;
    await refresh();
  }catch(error){if(state.staff) toast(error.message);}
  render();
})();
let polling=false;
let progressNeedsRender=false;
setInterval(async()=>{
  if(!state.staff || busy || polling || document.hidden || dialog.open || !["detail","runs","review"].includes(state.page)) return;
  const {page,onlyVehicle}=state;
  polling=true;
  try {
    if(page==="detail" || onlyVehicle) {
      const changed=await refreshProgress();
      if(state.page===page && state.onlyVehicle===onlyVehicle) {
        progressNeedsRender ||= changed;
        if(progressNeedsRender && !dialog.open && !busy) {
          progressNeedsRender=false;
          renderProgress();
        }
      }
    } else if(state.runs.some(run=>run.jobs.some(inProgress))) {
      const before=JSON.stringify(state.runs);
      await refresh();
      if(before!==JSON.stringify(state.runs) && state.page===page && !dialog.open && !busy) renderProgress();
    }
  } catch(error) {
    if(!state.staff) render();
  } finally {polling=false;}
},3000);
