const paths={
  back:'m14 5-7 7 7 7M7 12h14',next:'m9 5 7 7-7 7',check:'m5 12 4 4L19 6',close:'m6 6 12 12M18 6 6 18',
  bluetooth:'m7 7 10 10-5 4V3l5 4L7 17',wifi:'M3 8a15 15 0 0 1 18 0M6 12a10 10 0 0 1 12 0M9 16a5 5 0 0 1 6 0M12 20v-.1',
  usb:'M12 21V3m-3 3 3-3 3 3M12 16l-6-4V8m6 5 6-4V6M4 6h4v3H4zM16 3h4v3h-4z',
  obd:'M5 4h14l3 12-5 5H7l-5-5zM7 9v5M12 9v5M17 9v5',phone:'M7 2h10a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2M10 18h4',
  shield:'m12 3 8 3v6c0 5-8 9-8 9s-8-4-8-9V6zM8 12l3 3 5-6',search:'M21 21l-5-5M18 10a8 8 0 1 1-16 0 8 8 0 0 1 16 0',
  play:'m8 4 12 8-12 8z',stop:'M5 5h14v14H5z',refresh:'M20 11a8 8 0 1 0-2 7M20 4v7h-7',
  settings:'M9 3h6l1 4 4 1v8l-4 1-1 4H9l-1-4-4-1V8l4-1zM15 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0',
  mic:'M9 5a3 3 0 0 1 6 0v7a3 3 0 0 1-6 0zM5 10v2a7 7 0 0 0 14 0v-2M12 19v3M8 22h8',
  pin:'M9 3h6v5l3 5v2H6v-2l3-5zM12 15v7',help:'M9 9a3 3 0 1 1 5 2c-2 1-2 2-2 3M12 17v.1M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0',
  car:'m4 10 2-6h12l2 6M3 10h18v8H3zM6 18v2M18 18v2M6 14h2M16 14h2',
  folder:'M3 5h6l2 2h10v13H3z',edit:'m15 4 5 5M4 16 16 4a2 2 0 0 1 4 4L8 20H4z',
  plus:'M12 5v14M5 12h14', meter:'M3 17a9 9 0 1 1 18 0M7 17h10m-5 0 4-6', battery:'M7 6h10v15H7zM10 3h4',
  moon:'M20 14a8 8 0 0 1-10-10A9 9 0 1 0 20 14',sun:'M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1 1M18 18l1 1M5 19l1-1M18 6l1-1M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0',
};
const icon=(name,extra='')=>`<svg class="icon ${extra}" viewBox="0 0 24 24" aria-hidden="true"><path d="${paths[name]||paths.obd}"/></svg>`;
const escape=value=>String(value).replace(/[&<>"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const button=(glyph,label,action,primary=false,disabled=false)=>`<button class="icon-button${primary?' primary':''}" data-action="${action}" aria-label="${escape(label)}" title="${escape(label)}"${disabled?' disabled':''}>${icon(glyph)}</button>`;
const row=(glyph,title,detail,target)=>`<a class="row" href="#${target}">${icon(glyph)}<span><strong>${title}</strong>${detail?`<small>${detail}</small>`:''}</span>${icon('next','chevron')}</a>`;
const actionRow=(glyph,title,detail,action,disabled=false)=>`<button class="row" data-action="${action}" ${disabled?'disabled':''}>${icon(glyph)}<span><strong>${title}</strong>${detail?`<small>${detail}</small>`:''}</span>${icon('next','chevron')}</button>`;
const notice=(copy,error=false)=>`<div class="notice${error?' error':''}" role="status">${copy}</div>`;
const facts=values=>`<dl class="facts">${values.filter(x=>x[1]).map(([k,v])=>`<div><dt>${k}</dt><dd>${escape(v)}</dd></div>`).join('')}</dl>`;
const disclosure=(title,copy)=>`<details><summary>${title}</summary>${copy}</details>`;
const task=(title,detail,glyph,label,action,disabled=false)=>`<div class="primary-task"><div><strong>${title}</strong>${detail?`<small>${detail}</small>`:''}</div>${button(glyph,label,action,true,disabled)}</div>`;
const transports={classic:{name:'Bluetooth',detail:'ELM-compatible adapters',glyph:'bluetooth'},ble:{name:'Bluetooth LE',detail:'OBDLink CX only',glyph:'bluetooth'},tcp:{name:'Wi-Fi',detail:'The adapter’s own network',glyph:'wifi'},usb:{name:'USB cable',detail:'Supported FTDI adapters',glyph:'usb'}};
const screenGroups=[['Diagnostics',[['diagnostics','Diagnostics'],['registry','Workshop registry'],['overview','Adapter overview'],['details','Connection details'],['profiles','Supported adapters']]],['Connect',[['connection','Connection type'],['hardware','Plug in the adapter'],['access','Bluetooth access'],['devices','Choose a device'],['pair','Pair or connect'],['network','Wi-Fi network'],['endpoint','Network address'],['usb-access','USB access'],['serial','Serial speed']]],['Read',[['prepare','Test vehicle connection'],['test-result','ECU replies'],['read-plan','Read plan'],['snapshot','Saved snapshot'],['recovery','Connection recovery']]]];
const fresh=()=>({transport:'classic',adapter:'',address:'',host:'',port:'35000',baud:'115200',access:'needed',paired:false,usbAllowed:false,usbAttached:true,networkAcknowledged:false,scanned:false,device:null,configured:false,test:null,ecu:'',snapshot:null,empty:false,unknown:false,denied:false,pinned:false,car:'',error:'',run:null});
let s=fresh();
let appView='workshop';
let personal;
let registrations;
let selected;
let nextRegistration;
let registrationName='';
let fieldValues={};
let offline=false;
let helpStep='overview';
let systemChoice=null;
let timer=null;
const app=document.querySelector('#app');
const systemDialog=document.querySelector('#system-dialog');
const helpDialog=document.querySelector('#help-dialog');
const announce=copy=>{document.querySelector('#announcement').textContent=copy;};
const route=()=>location.hash.slice(1)||'diagnostics';
const adaptersPage=()=>appView==='workshop'?'registry':'overview';
const sequence=()=>s.transport==='tcp'?['connection','hardware','network','endpoint']:s.transport==='usb'?['connection','hardware','devices','usb-access','serial']:['connection','hardware','access','devices','pair'];
const connectionReady=()=>s.transport==='tcp'?s.networkAcknowledged&&validEndpoint():s.transport==='usb'?s.usbAttached&&s.usbAllowed&&!!s.device:s.access==='configured'&&s.paired&&!!s.device;
const currentFingerprint=()=>[s.transport,s.address,s.host,s.port,s.baud].join('|');
const sampleDevice=()=>s.transport==='usb'?{name:'FTDI USB serial device',address:'0403:6001 · Attachment 004'}:s.transport==='ble'?{name:'OBDLink CX',address:'C2:63:38:00:12:84'}:{name:'VEEPEAK',address:'A4:CF:12:08:6B:31'};
function exampleState(which) {
  const state=fresh();
  if(which!=='fresh') {
    state.device={name:'Veepeak',address:'A4:CF:12:08:6B:31'};
    Object.assign(state,{adapter:state.device.name,address:state.device.address,access:'configured',paired:true,configured:true});
  }
  if(which==='denied'){state.access='needed';state.denied=true;}
  if(which==='empty'){state.empty=true;state.scanned=true;state.device=null;state.adapter='';state.paired=false;}
  if(which==='unknown'){state.unknown=true;state.paired=false;}
  if(which==='failed')state.test={failed:true};
  if(which==='interrupted')state.snapshot={interrupted:true};
  state.example=which;
  return state;
}
function reset(which) {
  clearTimeout(timer);
  personal=exampleState(which);
  const bench={...fresh(),transport:'tcp',adapter:'Wi-Fi OBD adapter',host:'192.168.0.10',port:'35001',configured:true};
  const cable={...fresh(),transport:'usb',adapter:'FTDI USB serial device',address:'0403:6001 · Attachment 004',configured:true};
  registrations=which==='fresh'?[]:[
    {id:1,name:'Trolley Bluetooth',state:exampleState(which)},
    {id:2,name:'Bench Wi-Fi',state:bench},
    {id:3,name:'Service bay USB',state:cable},
  ];
  selected=registrations[0];
  nextRegistration=4;
  s=appView==='personal'?personal:(selected?.state||fresh());
  fieldValues={};
}
function switchAdapter(entry) {
  if(s.run)return;
  if(selected!==entry){
    selected=entry;
    s=entry.state;
    s.networkAcknowledged=false;
    s.usbAllowed=false;
    if(s.transport==='usb')s.device=null;
    invalidate();
  }
  go('overview');
}
function identity(name,detail,glyph,active=false) {
  return `<div class="identity">${icon(glyph,'identity-icon')}<div>${active?'<span class="active-label">In use</span>':''}<strong>${escape(name)}</strong>${detail?`<small>${escape(detail)}</small>`:''}</div></div>`;
}
function connectionIdentity(state) {
  if(state.transport==='tcp')return state.host?`${state.host}:${state.port}`:'';
  return state.address;
}
function go(page){s.error='';fieldValues={};if(route()===page)render(true);else location.hash=page;}
function invalidate(){s.test=null;s.ecu='';}
function selectTransport(kind){if(s.transport!==kind){s.transport=kind;s.device=null;s.adapter='';s.address='';s.paired=false;s.scanned=false;s.networkAcknowledged=false;s.usbAllowed=false;invalidate();}s.configured=true;s.error='';render();}
function choice(title,detail,selected,action,glyph='obd'){return `<button class="choice" role="radio" aria-checked="${selected}" data-action="${action}">${icon(glyph)}<span><strong>${title}</strong><small>${detail}</small></span><span class="radio" aria-hidden="true"></span></button>`;}
function accessButton(usb=false){
  const status=usb?(!s.usbAttached||!s.device?'Cannot verify access':s.usbAllowed?'Configured':'Access needed'):s.access==='configured'?'Configured':s.access==='unknown'?'Cannot verify access':'Access needed';
  const glyph={'Configured':'check','Access needed':'settings','Cannot verify access':'help'}[status];
  return `<button class="row access" data-action="${usb?'usb-permission':'bluetooth-permission'}" title="${usb?'Review Android access for the selected USB device':'Review Bluetooth access in Android'}">${icon(usb?'usb':'shield')}<span><strong>${usb?'Selected USB device':'Bluetooth access'}</strong><small class="state">${status}</small></span>${icon(glyph)}</button>`;
}
function hardwareDiagram(){return `<figure class="diagram" aria-label="OBD port to adapter to phone"><div>${icon('obd')}<span>OBD port</span></div><span class="wire"></span><div>${icon(s.transport==='usb'?'usb':'obd')}<span>${s.transport==='usb'?'Adapter + USB cable':'Adapter'}</span></div><span class="wire"></span><div>${icon('phone')}<span>Phone</span></div></figure>`;}
function validEndpoint(){const octets=s.host.split('.');return octets.length===4&&octets.every(x=>/^\d{1,3}$/.test(x)&&Number(x)<=255)&&/^\d{1,5}$/.test(s.port)&&Number(s.port)>0&&Number(s.port)<=65535;}
function validField(id,value){return id==='host'?/^\d{1,3}(\.\d{1,3}){3}$/.test(value)&&value.split('.').every(x=>Number(x)<=255):id==='port'?/^\d{1,5}$/.test(value)&&Number(value)>0&&Number(value)<=65535:/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/i.test(value);}
function field(id,label,value,type='text',copy=''){return `<label class="field" for="${id}">${label}<input id="${id}" name="${id}" value="${escape(fieldValues[id]??value)}" type="${type}"${id==='host'?' inputmode="decimal"':id==='port'?' inputmode="numeric"':''}${s.error?' aria-invalid="true" aria-describedby="form-error"':''}>${copy?`<span>${copy}</span>`:''}</label>`;}
function pageData(page){
  const t=transports[s.transport];
  const device=s.device;
  switch(page){
    case 'diagnostics':return {title:'Diagnostics',body:
      row('obd',appView==='workshop'?'Adapters':'Adapter',appView==='workshop'?selected?.name||'Register an adapter':s.adapter||'Connection settings and vehicle test',adaptersPage())+
      row('meter','Metrics','Live signals, graphs and recording','metrics')+
      row('folder','Saved readings','','saved-readings')};
    case 'metrics':return {title:'Metrics',body:'<p>Live signals, graphs and recording are outside this Adapter draft.</p>',back:'diagnostics'};
    case 'saved-readings':return {title:'Saved readings',body:s.snapshot?row('folder','Vehicle snapshot','','evidence'):'<p>No sample readings have been collected.</p>',back:'diagnostics'};
    case 'registry':{
      const current=selected;
      const other=registrations.filter(entry=>entry!==current);
      const summary=state=>[state.configured?transports[state.transport].name:'Choose connection type',connectionIdentity(state)].filter(Boolean).join(' · ');
      return {title:'Adapters',body:
        (s.run?row('play',s.run==='test'?'Resume vehicle test':'Resume reading','',s.run==='test'?'testing':'reading'):'')+
        (current?`<a href="#overview" class="active-adapter" aria-label="Open ${escape(current.name)}, in use">${identity(current.name,summary(current.state),transports[current.state.transport].glyph,true)}${icon('next','chevron')}</a>`:'<p class="lead">Register an adapter to use it again in Workshop.</p>')+
        (other.length?`<h2>Other adapters</h2>${other.map(entry=>actionRow(transports[entry.state.transport].glyph,escape(entry.name),escape(summary(entry.state)),`adapter-${entry.id}`,!!s.run)).join('')}`:'')+
        (s.run?notice('Stop the current operation before switching or registering an adapter.'):''),
        label:'Register adapter',action:'register',glyph:'plus',disabled:!!s.run,back:'diagnostics'};
    }
    case 'register':return {title:'Register adapter',body:'<p class="lead">Use a name that identifies the adapter in your workshop.</p>'+
      field('registration-name','Adapter name',registrationName,'text','For example, Lift 2 Bluetooth'),label:'Register adapter',action:'create-registration',glyph:'check',back:'registry'};
    case 'overview':{
      const back=appView==='workshop'?'registry':'diagnostics';
      if(!s.configured)return {title:'Connect an adapter',body:(appView==='workshop'&&selected?identity(selected.name,'','obd'):'')+Object.entries(transports).map(([id,x])=>actionRow(x.glyph,x.name,x.detail,`start-${id}`)).join('')+row('help','Supported adapters','','profiles'),back};
      const current=appView==='workshop'&&selected?selected.name:s.adapter||t.name;
      return {title:'Adapter',body:identity(current,[appView==='workshop'&&s.adapter?s.adapter:'',connectionIdentity(s)].filter(Boolean).join(' · '),t.glyph)+
        (s.run?row('play',s.run==='test'?'Current vehicle test':'Current reading','',s.run==='test'?'testing':'reading'):'')+
        row(t.glyph,'Connection',t.name,'details')+
        row('car','Test vehicle connection','','prepare'),back};
    }
    case 'connection':return {title:'Connection type',body:`<div role="radiogroup" aria-label="Adapter connection type">${Object.entries(transports).map(([id,x])=>choice(x.name,x.detail,s.transport===id,`transport-${id}`,x.glyph)).join('')}</div>`,next:'hardware',label:'Continue',back:'overview'};
    case 'hardware':return {title:'Plug in the adapter',body:hardwareDiagram()+`<ol class="steps"><li>Park safely and find the vehicle’s OBD port, usually below the steering wheel.</li><li>Plug in your adapter.${s.transport==='usb'?' Connect its USB data cable to your phone, using a USB adapter if needed.':''}</li><li>Follow the adapter’s instructions for ignition and power.</li></ol>`,next:s.transport==='tcp'?'network':s.transport==='usb'?'devices':'access',label:'Adapter is plugged in',back:'connection'};
    case 'access':return {title:'Bluetooth access',body:accessButton()+
      (s.denied?notice('Access was not allowed. Use the same access button to open Android settings; your choices are kept.',true):'<p>Nearby devices access lets GarageAid find and connect to supported adapters.</p>')+
      disclosure('Android 11', '<p>Discovery also requires Android Location permission and Location services. GarageAid does not derive your location.</p>'),next:'devices',label:'Choose adapter',disabled:s.access!=='configured',back:'hardware'};
    case 'devices':{
      const usb=s.transport==='usb';const sample=sampleDevice();
      const empty=usb?!s.usbAttached:s.empty;
      let body=usb?'<p class="lead">Choose the exact attached USB device.</p>':'';
      if(empty)body+=notice(usb?'No supported USB device is attached. Connect a supported adapter with a data cable, then refresh.':'No adapters were found. Check adapter power and pairing mode, then scan again.',true);
      if(!empty){
        if(!usb)body+=`<h2>${s.scanned?'Last completed scan':'Previously paired'}</h2>`;
        body+=`<div role="radiogroup" aria-label="Available adapters">${choice(sample.name,escape(sample.address)+(usb?' · Supported FTDI bridge':s.scanned?' · Compatibility unverified':' · Proximity unknown'),device?.address===sample.address,'select-device',t.glyph)}</div>`;
      }
      body+=task(usb?'Refresh attached devices':s.scanned?'Scan again':'Scan for adapters','',usb?'refresh':'search',usb?'Refresh devices':'Scan for adapters','scan');
      body+=disclosure('Adapter not listed?',`<p>${usb?'Only FTDI 0403:6001 and 0403:6015 bridges are supported. A bridge identity does not establish OBD compatibility. Disconnect identical bridges and reattach the intended device when idle.':'Use the adapter’s manual for power and pairing mode. Names and past scan results do not prove compatibility or proximity.'}</p>${usb?'':row('edit','Enter a known Bluetooth address','','address')}`);
      return {title:usb?'Choose USB device':'Choose your adapter',body,next:usb?'usb-access':'pair',label:'Use selected adapter',disabled:!device||empty,back:usb?'hardware':'access'};
    }
    case 'pair':return {title:s.unknown?'Review pairing status':s.transport==='ble'?'Connect OBDLink CX':'Pair with this adapter',body:
      facts([['Adapter',s.adapter||'Choose a device first'],['Bluetooth address',s.address]])+
      (s.unknown?notice('The previous result is unknown. Review Android’s current status before another attempt.',true):s.paired?notice(s.transport==='ble'?'The supported CX service was checked. Vehicle communication still needs a test.':'Android pairing is complete. Vehicle communication still needs a test.'):'')+
      task(s.unknown?'Review Android status':s.transport==='ble'?'Check CX service':'Pair selected adapter',s.transport==='ble'?'Opens the CX service; does not read the vehicle.':'Use the PIN from your adapter’s instructions if asked.',s.unknown?'settings':'bluetooth',s.unknown?'Review Android pairing status':s.transport==='ble'?'Check CX service':'Pair selected adapter','pair',!device||s.paired)+
      disclosure('Supported connection',`<p>${s.transport==='ble'?'OBDLink CX uses the FFF0 service, FFF1 notifications and FFF2 writes. It has no physical Pair button. Other BLE layouts and J1850 are unsupported.':'This connection uses Bluetooth Classic Serial Port Profile (SPP).'}</p>`),next:'overview',label:'Done',disabled:!s.paired||s.unknown,back:'devices'};
    case 'network':return {title:'Join the adapter’s Wi-Fi',body:actionRow('wifi','Android Wi-Fi settings','Select the network in your adapter’s manual','wifi-settings')+'<p>Android may report “No internet”. Stay connected to the adapter’s network.</p>'+
      task('I selected the adapter network',s.networkAcknowledged?'Acknowledged by you; association is not verified.':'Confirm after choosing the network in Android.','check','Confirm selected adapter network','ack-network',s.networkAcknowledged)+
      disclosure('Without internet','<p>AI may be unavailable on the adapter network. Local setup instructions remain available; accepted steps are kept.</p>'),next:'endpoint',label:'Enter network address',disabled:!s.networkAcknowledged,back:'hardware'};
    case 'endpoint':return {title:'Network address',body:'<p class="lead">Use the IPv4 address and TCP port in your adapter’s manual.</p>'+field('host','Adapter IPv4 address',s.host)+field('port','TCP port',s.port)+
      disclosure('About these settings','<p>The initial TCP port is 35000. It is not a detected endpoint; your adapter may use another port. These values do not select an Android network. Set them later in Connection details.</p>'),next:'overview',label:'Done',back:'network'};
    case 'usb-access':return {title:'USB access',body:facts([['Selected attachment',s.adapter||'No device selected'],['Device identity',s.address]])+accessButton(true)+'<p>Access is for this attachment and ends when it disconnects.</p>'+row('usb','Choose another device','','devices'),next:'serial',label:'Confirm serial speed',disabled:!s.usbAllowed||!s.usbAttached,back:'devices'};
    case 'serial':return {title:'Serial speed',body:'<p class="lead">Use the phone-to-adapter speed in your adapter’s manual.</p>'+`<label class="field" for="baud">Baud rate<select id="baud">${['115200','38400','9600'].map(x=>`<option${s.baud===x?' selected':''}>${x}</option>`).join('')}</select></label>`+
      '<p>115200 is the initial value. USB uses 8N1 without flow control. Set it later in Connection details.</p>',next:'overview',label:'Done',back:'usb-access'};
    case 'details':return {title:'Connection',body:row(t.glyph,'Connection type',t.name,'connection')+
      (s.transport==='tcp'?row('wifi','Adapter Wi-Fi network','','network')+row('edit','IPv4 address and TCP port',connectionIdentity(s),'endpoint'):s.transport==='usb'?row('usb','USB adapter',escape(s.adapter)||'Choose an attached device','devices')+row('settings','Serial speed',`${s.baud} baud`,'serial')+accessButton(true):row('bluetooth','Selected adapter',escape(s.adapter)||'Choose an adapter','devices')+row('edit','Bluetooth address',escape(s.address),'address')+accessButton())+
      row('help','Supported profile','','profiles'),back:'overview'};
    case 'address':return {title:'Bluetooth address',body:field('address','Bluetooth MAC address',s.address,'text','Six pairs, for example AA:BB:CC:DD:EE:FF')+'<p>Manual entry does not verify proximity or compatibility.</p>',label:'Pair adapter',next:'pair',back:'devices'};
    case 'profiles':return {title:'Supported adapters',body:facts([['Bluetooth','ELM-compatible Serial Port Profile (SPP)'],['Bluetooth LE','OBDLink CX only · FFF0 / FFF1 / FFF2. Other BLE layouts and J1850 are unsupported.'],['Wi-Fi','ELM-compatible TCP using the address and port in the adapter manual.'],['USB cable','FTDI 0403:6001 or 0403:6015 · 8N1 · no flow control. Cameras, composite devices and other serial chips are unsupported.']])+'<p>A supported connection profile does not establish compatibility with a particular vehicle or every installed controller.</p>',back:'details'};
    case 'prepare':return {title:'Test vehicle connection',body:row('car','Car',s.car?escape(s.car):'Optional · no car selected','car')+hardwareDiagram()+
      '<p>Park safely, power the adapter and follow the vehicle and adapter instructions for ignition.</p>'+disclosure('What the test does','<p>Opens a fresh adapter connection and requests ECU support. Received setup replies, including interrupted attempts, are saved locally. No upload or fault clearing.</p>')+
      (!connectionReady()?row('settings','Set up the adapter','','details'):''),label:'Test vehicle connection',action:'test',glyph:'play',disabled:!connectionReady(),back:'overview'};
    case 'testing':return {title:'Testing vehicle connection',body:`<p class="lead">${escape(s.adapter||t.name)}</p><div class="progress-track" role="progressbar" aria-label="Requesting ECU support"></div><p>Requesting ECU support replies…</p>`,label:'Stop test · keep received replies',action:'cancel-test',glyph:'stop',back:'prepare'};
    case 'test-result':{
      if(!s.test||s.test.failed)return {title:'Vehicle replies',body:notice('No current ECU support replies. Run an explicit vehicle test before selecting an ECU.',true)+row('car','Test vehicle connection','','prepare'),back:'prepare'};
      return {title:'Choose an ECU',body:'<p class="meta">Reported protocol · ISO 15765-4 CAN</p>'+`<div role="radiogroup" aria-label="Reported ECUs">${choice('ECU 7E8','Complete support reply received',s.ecu==='7E8','ecu-7E8')}</div>`+disclosure('About this result','<p>An ECU address identifies the reply source. It does not establish the identity of an installed controller or support for every vehicle system.</p>'),next:'read-plan',label:'Review read plan',disabled:!s.ecu,back:'prepare'};
    }
    case 'read-plan':return {title:'Read plan',body:s.ecu&&s.test&&!s.test.failed?facts([['Car',s.car||'Unassigned car'],['Source',`ECU ${s.ecu} · Protocol 6`]])+
      '<ul class="steps"><li>Supported live signals</li><li>Stored, pending and permanent fault replies</li><li>Supported freeze-frame and readiness replies</li></ul><p>One finite read, saved on this phone. No fault clearing or upload. Missing replies remain unknown.</p>':notice('Select an ECU from a current vehicle test first.',true)+row('car','Test vehicle connection','','prepare'),label:'Read and save on phone',action:'read',glyph:'play',disabled:!s.ecu||!s.test||s.test.failed||!connectionReady(),back:'test-result'};
    case 'reading':return {title:'Reading vehicle data',body:`<p class="meta">${escape(s.car||'Unassigned car')} · ${s.ecu?'ECU '+s.ecu:escape(s.adapter)}</p><div class="progress-track" role="progressbar" aria-label="Reading vehicle data"></div><p>Saving received replies on this phone…</p>`,label:'Stop reading · keep received replies',action:'cancel-read',glyph:'stop',back:'overview'};
    case 'snapshot':{
      if(!s.snapshot)return {title:'Saved snapshot',body:'<p>No snapshot has been collected in this preview session.</p>'+row('car','Test vehicle connection','','prepare'),back:'overview'};
      return {title:s.snapshot.interrupted?'Reading interrupted':'Snapshot saved',body:`<p class="meta">${escape(s.snapshot.car||'Unassigned car')} · ECU ${s.snapshot.ecu||'7E8'} · Saved locally</p>`+(s.snapshot.interrupted?notice('Received replies are kept. Missing replies remain unknown. A retry is a new explicit read.',true):'')+
        `<dl class="facts"><div><dt>Engine speed</dt><dd class="reading-value">812 rpm</dd></div><div><dt>Coolant temperature</dt><dd class="reading-value">86 °C</dd></div>${s.snapshot.interrupted?'':'<div><dt>Calculated engine load</dt><dd class="reading-value">18.4 %</dd></div>'}</dl><p class="source">Original replies · ECU ${s.snapshot.ecu||'7E8'} · Protocol 6 · Sample capture</p>`+
        row('folder','Inspect saved reading','Signals, fault evidence and original replies','evidence')+row('car','Run another vehicle test','','prepare'),back:'overview'};
    }
    case 'evidence':return {title:'Saved reading',body:facts([['Car',s.snapshot?.car||'Unassigned car'],['Source',`ECU ${s.snapshot?.ecu||'7E8'} · Protocol 6`],['Saved scope',s.snapshot?.interrupted?'Interrupted · received replies retained':'Engine speed, coolant and engine load']])+disclosure('Original reply example','<p>0105 → 7E8 03 41 05 7E</p><p>Coolant temperature: 86 °C.</p>'),back:'snapshot'};
    case 'recovery':return {title:'No vehicle reply',body:notice('The vehicle did not return a complete ECU support reply.',true)+facts([['Adapter',s.adapter||t.name],['Connection',t.name]])+
      '<ol class="steps"><li>Check adapter power and the cable or wireless connection.</li><li>Check ignition instructions for this vehicle and adapter.</li><li>Review adapter access, then run a new test when ready.</li></ol>'+row('settings','Review connection','','details'),label:'Return to vehicle test',next:'prepare',back:'overview'};
    case 'car':return {title:'Car for this reading',body:`<div role="radiogroup" aria-label="Optional car">${choice('No car selected','Read without a car profile',!s.car,'car-none','car')}${choice('Mitsubishi Montero · 2002','Saved car',!!s.car,'car-montero','car')}</div>`,next:'prepare',label:'Use this car context',back:'prepare'};
    case 'local-help':return {title:'Help with this adapter',body:localHelp()+actionRow('mic','Ask the assistant',offline?'Unavailable · local guidance still works':'Question about this setup step','help'),back:'overview'};
    default:return {title:'Adapter',body:row('obd','Open Adapter','','overview'),back:'overview'};
  }
}
function localHelp(){
  const p=helpStep;
  if(['network','endpoint'].includes(p))return '<p>Join the adapter’s network in Android, even if it has no internet. Enter only the IPv4 address and TCP port in its manual. There is no universal adapter address.</p>';
  if(['usb-access','serial'].includes(p)||s.transport==='usb')return '<p>Use a USB data cable and a supported FTDI bridge. Grant access only to the selected attachment. Confirm the documented serial speed; disconnecting ends USB access.</p>';
  if(['prepare','test-result','recovery','read-plan'].includes(p))return '<p>Pairing is separate from vehicle communication. Check power and ignition instructions, then start a vehicle test. Choose an ECU only from a complete support reply. Unknown replies do not establish zero faults.</p>';
  return '<p>Check adapter power and its manual’s pairing instructions. Bluetooth access, Android pairing and vehicle replies are separate states. Never guess a PIN. Your choices remain saved after denial or loss of AI access.</p>';
}
function showHelp(ask=false){helpStep=route();document.querySelector('#help-title').textContent=ask?'Ask about this step':'Help with this step';document.querySelector('#help-content').innerHTML=localHelp();document.querySelector('#ai-status').textContent=offline?'AI is unavailable. The same local instructions and controls remain available.':'This prototype uses a labeled example reply; it does not send your question to AI.';document.querySelector('#help-form').hidden=offline;document.querySelector('#help-dialog details').open=ask;document.querySelector('#answer').textContent='';helpDialog.showModal();}
function showSystem(title,copy,confirm,confirmLabel='Allow in preview',alternate='Not now'){
  systemChoice=confirm;document.querySelector('#system-title').textContent=title;document.querySelector('#system-content').innerHTML=copy;
  document.querySelector('#system-actions').innerHTML=`<button class="text-button" data-action="system-deny">${alternate}</button><button class="text-button" data-action="system-confirm">${confirmLabel}</button>`;systemDialog.showModal();
}
function startRun(kind){
  if(s.run){go(s.run==='test'?'testing':'reading');return;}
  const retained={car:s.car,ecu:s.ecu||'7E8',adapter:s.adapter,fingerprint:currentFingerprint()};
  clearTimeout(timer);s.run=kind;go(kind==='test'?'testing':'reading');
  timer=setTimeout(()=>{
    if(s.run!==kind)return;
    s.run=null;
    if(kind==='test'){
      if(currentFingerprint()!==retained.fingerprint||s.car!==retained.car){s.test=null;s.ecu='';render();announce('Connection or car changed. Run a new explicit test.');return;}
      s.test={failed:s.example==='failed'};s.ecu='';if(route()==='testing')go(s.test.failed?'recovery':'test-result');else render();
    } else{s.snapshot={...retained,interrupted:s.example==='interrupted'};if(route()==='reading')go('snapshot');else render();}
  },1500);
}
function doNext(){
  const page=route();const d=pageData(page);
  if(d.disabled)return;
  if(page==='endpoint'){
    const invalidHost=!validField('host',fieldValues.host??s.host);
    const invalidPort=!validField('port',fieldValues.port??s.port);
    if(invalidHost||invalidPort){
      s.error=invalidHost?'Enter an IPv4 address with four numbers from 0 to 255.':'Enter a TCP port from 1 to 65535.';
      render();
      document.querySelector(invalidHost?'#host':'#port').focus();
      return;
    }
  }
  if(page==='address'&&!validField('address',fieldValues.address??s.address)){s.error='Enter six hexadecimal pairs separated by colons.';render();document.querySelector('#address').focus();return;}
  if(page==='hardware'&&s.transport==='usb')s.usbAttached=true;
  if(d.next)go(d.next);
}
function handleAction(action){
  if(action.startsWith('start-')){selectTransport(action.slice(6));go('hardware');return;}
  if(action.startsWith('transport-')){selectTransport(action.slice(10));return;}
  if(action.startsWith('adapter-')){
    const entry=registrations.find(item=>String(item.id)===action.slice(8));
    if(entry)switchAdapter(entry);
    return;
  }
  switch(action){
    case 'register':
      if(!s.run){registrationName='';go('register');}
      break;
    case 'create-registration':{
      const name=registrationName.trim();
      if(!name||s.run)return;
      const entry={id:nextRegistration++,name,state:fresh()};
      registrations.push(entry);
      switchAdapter(entry);
      break;
    }
    case 'next':doNext();break;
    case 'theme':document.querySelector('#theme').click();break;
    case 'help':showHelp();break;
    case 'talk':showHelp(true);break;
    case 'close-help':helpDialog.close();break;
    case 'pin':s.pinned=!s.pinned;render();announce(s.pinned?'Adapter pinned in this preview.':'Adapter unpinned.');break;
    case 'bluetooth-permission':
      if(s.access==='configured'){
        showSystem('Android Bluetooth settings','<p>Nearby devices access is configured in this sample.</p>',render,'Return to GarageAid','Close');
      } else {
        showSystem(s.denied?'GarageAid app permissions':'Nearby devices','<p>Bluetooth access lets GarageAid discover and connect to supported adapters. No scan or pairing starts when you return.</p>',()=>{s.access='configured';s.denied=false;s.error='';render();});
      }
      break;
    case 'usb-permission':
      if(!s.usbAttached||!s.device){s.error='Connect the intended USB device and select its current attachment.';render();break;}
      if(s.usbAllowed){
        showSystem('Android USB settings','<p>GarageAid has access to the selected attachment in this sample.</p>',render,'Return to GarageAid','Close');
      } else {
        showSystem('Selected USB device',`<p>${escape(s.adapter)}<br>${escape(s.address)}</p><p>Allow GarageAid to access this attachment?</p>`,()=>{s.usbAllowed=true;render();});
      }
      break;
    case 'select-device':{const d=sampleDevice();if(s.device?.address!==d.address)invalidate();s.device=d;s.adapter=d.name;s.address=d.address;render();break;}
    case 'scan':s.scanned=true;render();announce(s.empty?'Scan completed. No adapters found.':'Sample inventory refreshed.');break;
    case 'pair':
      if(s.unknown)showSystem('Android Bluetooth status','<p>Review the selected adapter’s current pairing status. This example returns a paired device; it does not repeat the pairing request.</p>',()=>{s.unknown=false;s.paired=true;render();},'Return: paired','Keep result unknown');
      else if(s.transport==='ble')showSystem('Connect OBDLink CX','<p>Simulate a successful FFF0 / FFF1 / FFF2 service check. No ELM or vehicle commands are sent.</p>',()=>{s.paired=true;render();},'Return: service checked');
      else showSystem('Pair selected Bluetooth adapter',`<p>${escape(s.adapter)}<br>${escape(s.address)}</p><p>Use only the PIN in the adapter’s instructions.</p>`,()=>{s.paired=true;render();},'Return: paired');
      break;
    case 'wifi-settings':showSystem('Android Wi-Fi settings','<p>Select the adapter’s network using the name and credentials in its manual. Returning does not acknowledge or test the network automatically.</p>',()=>{render();},'Return to GarageAid','Cancel');break;
    case 'ack-network':s.networkAcknowledged=true;s.adapter='Wi-Fi OBD adapter';render();break;
    case 'test':if(connectionReady())startRun('test');break;
    case 'open-vehicle-test':go('prepare');break;
    case 'ecu-7E8':s.ecu='7E8';render();break;
    case 'read':if(s.test&&!s.test.failed&&s.ecu&&connectionReady())startRun('read');break;
    case 'cancel-test':clearTimeout(timer);s.run=null;s.test=null;go('prepare');announce('Test stopped. Any received setup replies are retained locally.');break;
    case 'cancel-read':clearTimeout(timer);s.run=null;s.snapshot={interrupted:true,car:s.car,ecu:s.ecu||'7E8',adapter:s.adapter};go('snapshot');break;
    case 'car-none':s.car='';invalidate();render();break;
    case 'car-montero':s.car='Mitsubishi Montero · 2002';invalidate();render();break;
    case 'system-deny':
      if(route()==='access'&&s.access!=='configured'){s.denied=true;s.access='needed';}
      systemChoice=null;systemDialog.close();render();break;
    case 'system-confirm':{const commit=systemChoice;systemChoice=null;systemDialog.close();if(commit)commit();break;}
  }
}
function render(focus=false){
  const page=route();
  if(appView==='personal'&&['registry','register'].includes(page)){
    history.replaceState(null,'','#overview');
    render(focus);
    return;
  }
  const d=pageData(page);const steps=sequence();const step=steps.indexOf(page);
  const activeControl=app.contains(document.activeElement)?document.activeElement.dataset.action:null;
  const footer=d.next||d.action?`<footer class="footer"><button class="task-button" data-action="${d.action||'next'}" ${d.disabled||page==='register'&&!registrationName.trim()?'disabled':''}>${icon(d.glyph||'next')}<span>${d.label}</span></button></footer>`:'';
  const toolbarTitle=['diagnostics','overview','registry','details'].includes(page)?d.title:'';
  const appToolbar=`<header class="app-bar">${d.back?`<a class="icon-button" href="#${d.back}" aria-label="Back" title="Back">${icon('back')}</a>`:''}<span class="app-name">${toolbarTitle}</span>${button('mic','Talk about this step','talk')}${button('pin',s.pinned?'Unpin page':'Pin page','pin')}</header>`;
  app.innerHTML=`<div class="status-bar" aria-hidden="true"><span>9:41</span><span class="status-icons">${icon('wifi')}${icon('battery')}</span></div>${appToolbar}<section id="app-main" class="content page-${escape(page)}" tabindex="-1" aria-labelledby="page-title"><div class="page-heading"><h1 id="page-title"${toolbarTitle?' class="sr-only"':''}>${d.title}</h1>${step>=0||page==='prepare'?button('help','Help with this step','help'):''}</div>${step>=0?`<div class="setup-position"><p>Connection setup · ${step+1} of ${steps.length}</p><progress value="${step+1}" max="${steps.length}" aria-label="Connection setup progress"></progress></div>`:''}${d.body}${s.error?`<p class="field-error" id="form-error" role="alert">${escape(s.error)}</p>`:''}</section>${footer}<div class="gesture" aria-hidden="true"></div>`;
  app.querySelector('[data-action="pin"]').classList.toggle('pinned',s.pinned);
  for(const link of document.querySelectorAll('#screen-index a')){if(link.hash.slice(1)===page)link.setAttribute('aria-current','page');else link.removeAttribute('aria-current');}
  const picker=document.querySelector('#screen-picker');picker.value=[...picker.options].some(option=>option.value===page)?page:'';
  document.querySelectorAll('[name="view"]').forEach(input=>{input.checked=input.value===appView;input.disabled=!!s.run;});
  if(focus){
    document.querySelector('#app-main').focus({preventScroll:true});
    if(window.innerWidth<=620)app.scrollIntoView({block:'start',behavior:'instant'});
    else window.scrollTo({top:0,behavior:'instant'});
  } else if(activeControl) {
    app.querySelector(`[data-action="${activeControl}"]`)?.focus({preventScroll:true});
  }
}
function renderIndex(){
  document.querySelector('#screen-index').innerHTML=['diagnostics',...(appView==='workshop'?['registry']:[]),'overview','details','prepare'].map(id=>{
    const label=screenGroups.flatMap(([,entries])=>entries).find(([key])=>key===id)[1];
    return `<a href="#${id}" data-preview="${id}">${label}${icon('next')}</a>`;
  }).join('');
  document.querySelector('#screen-picker').innerHTML='<option value="" disabled>Choose a screen</option>'+screenGroups.map(([group,entries])=>
    `<optgroup label="${group}">${entries.filter(([id])=>id!=='registry'||appView==='workshop').map(([id,label])=>`<option value="${id}">${label}</option>`).join('')}</optgroup>`).join('');
}
function jumpTo(page){
  clearTimeout(timer);s.run=null;
  if(['usb-access','serial'].includes(page)&&s.transport!=='usb'){selectTransport('usb');s.device=sampleDevice();s.adapter=s.device.name;s.address=s.device.address;}
  if(['network','endpoint'].includes(page)&&s.transport!=='tcp')selectTransport('tcp');
  if(['access','pair','address'].includes(page)&&!['classic','ble'].includes(s.transport))selectTransport('classic');
  if(page==='pair'&&!s.device){s.device=sampleDevice();s.adapter=s.device.name;s.address=s.device.address;}
  if(['test-result','read-plan'].includes(page)&&!s.test){s.test={failed:false};s.ecu=page==='read-plan'?'7E8':'';}
  if(page==='snapshot'&&!s.snapshot)s.snapshot={interrupted:false};
  go(page);
}
document.querySelector('#screen-index').addEventListener('click',event=>{const a=event.target.closest('[data-preview]');if(a){event.preventDefault();jumpTo(a.dataset.preview);}});
document.querySelector('#screen-picker').addEventListener('change',event=>jumpTo(event.target.value));
document.querySelector('.view-switch').addEventListener('change',event=>{
  if(s.run)return;
  appView=event.target.value;
  s=appView==='workshop'?(selected?.state||fresh()):personal;
  invalidate();
  renderIndex();
  go('diagnostics');
});
document.addEventListener('click',event=>{const action=event.target.closest('[data-action]')?.dataset.action;if(action)handleAction(action);});
app.addEventListener('input',event=>{
  const id=event.target.id;if(!['host','port','address'].includes(id))return;
  const value=id==='address'?event.target.value.toUpperCase():event.target.value.trim();
  fieldValues[id]=value;s.error='';
  if(validField(id,value)&&s[id]!==value){
    s[id]=value;s.configured=true;invalidate();
    if(id==='address'){s.device={name:'Adapter at known address',address:value};s.adapter=s.device.name;s.paired=false;}
    else if(s.transport==='tcp')s.adapter='Wi-Fi OBD adapter';
  }
});
app.addEventListener('input',event=>{
  if(event.target.id!=='registration-name')return;
  registrationName=event.target.value.slice(0,80);
  event.target.value=registrationName;
  app.querySelector('[data-action="create-registration"]').disabled=!registrationName.trim();
});
app.addEventListener('change',event=>{if(event.target.id==='baud'){if(s.baud!==event.target.value)invalidate();s.baud=event.target.value;s.configured=true;render();}});
app.addEventListener('keydown',event=>{
  if(event.key==='Enter'&&event.target.id==='registration-name'){handleAction('create-registration');return;}
  if(!['ArrowDown','ArrowUp','ArrowLeft','ArrowRight','Home','End'].includes(event.key))return;
  const choice=event.target.closest('[role="radio"]');if(!choice)return;
  const choices=[...choice.closest('[role="radiogroup"]').querySelectorAll('[role="radio"]')];
  const i=choices.indexOf(choice);const next=event.key==='Home'?0:event.key==='End'?choices.length-1:(i+(['ArrowDown','ArrowRight'].includes(event.key)?1:choices.length-1))%choices.length;
  const action=choices[next].dataset.action;event.preventDefault();handleAction(action);app.querySelector(`[data-action="${action}"]`)?.focus();
});
document.querySelector('#example').addEventListener('change',event=>{reset(event.target.value);go(({denied:'access',empty:'devices',unknown:'pair',failed:'recovery',interrupted:'snapshot'})[event.target.value]||adaptersPage());});
document.querySelector('#offline').addEventListener('change',event=>{offline=event.target.checked;announce(offline?'AI unavailable. Local setup and your accepted steps remain available.':'AI example mode available. No accepted action was repeated.');});
document.querySelector('#large').addEventListener('change',event=>{document.documentElement.style.setProperty('--scale',event.target.checked?'2':'1');document.body.classList.toggle('large',event.target.checked);});
document.querySelector('#restart').addEventListener('click',()=>{reset('saved');document.querySelector('#example').value='saved';go('diagnostics');});
document.querySelector('#theme').addEventListener('click',()=>{document.body.classList.toggle('dark');updateTheme();});
function updateTheme(){const dark=document.body.classList.contains('dark');document.querySelector('#theme').innerHTML=icon(dark?'sun':'moon');document.querySelector('#theme').setAttribute('aria-label',dark?'Use light theme':'Use dark theme');document.querySelector('#theme').title=dark?'Use light theme':'Use dark theme';}
document.querySelector('[data-action="close-help"]').innerHTML=icon('close');
document.querySelector('#help-form').addEventListener('submit',event=>{event.preventDefault();if(offline)return;document.querySelector('#answer').textContent='Example assistant reply: '+document.querySelector('#help-content').textContent;});
systemDialog.addEventListener('cancel',()=>{systemChoice=null;});
window.addEventListener('hashchange',()=>{s.error='';fieldValues={};render(true);});
const previewParams=new URLSearchParams(location.search);
if(previewParams.get('theme')==='dark')document.body.classList.add('dark');
if(previewParams.get('scale')==='2'){document.body.classList.add('large');document.querySelector('#large').checked=true;document.documentElement.style.setProperty('--scale','2');}
if(previewParams.get('view')==='personal')appView='personal';
const initialExample=[...document.querySelector('#example').options].find(x=>x.value===previewParams.get('example'))?.value||'saved';
document.querySelector('#example').value=initialExample;
reset(initialExample);
document.querySelector('.brand-mark').innerHTML=icon('obd');
renderIndex();updateTheme();render();
if(screenGroups.some(([,entries])=>entries.some(([id])=>id===previewParams.get('screen'))))jumpTo(previewParams.get('screen'));
