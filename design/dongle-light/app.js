'use strict';
const $ = id => document.getElementById(id);
const key = 'garageaid-obd-light-v1';
const fresh = () => ({type:'classic', page:'type', selected:'', access:false, powered:false, checked:false, saved:false, history:[], host:'', port:'35000', baud:'115200', address:'', denied:false, unknown:false});
let state;
try { state = {...fresh(), ...JSON.parse(localStorage.getItem(key) || '{}')}; } catch { state = fresh(); }
const types = {
  classic:{name:'Bluetooth', detail:'ELM-compatible adapters', icon:'bluetooth', adapter:'ELM adapter', id:'AA:BB:CC:DD:3A:7F', profile:'Bluetooth Classic · SPP'},
  ble:{name:'Bluetooth LE', detail:'OBDLink CX only', icon:'bluetooth', adapter:'OBDLink CX', id:'AA:BB:CC:DD:8C:42', profile:'Bluetooth LE · OBDLink CX'},
  wifi:{name:'Wi-Fi', detail:'The adapter’s own network', icon:'wifi', adapter:'Wi-Fi OBD adapter', id:'Adapter network', profile:'Wi-Fi · TCP'},
  usb:{name:'USB cable', detail:'Supported FTDI adapters', icon:'usb', adapter:'FTDI serial adapter', id:'0403:6001 · Attachment /002/004', profile:'USB · FTDI serial'}
};
const paths = {back:'M19 12H5m6-6-6 6 6 6',close:'m6 6 12 12M6 18 18 6',bluetooth:'m7 7 10 10-5 4V3l5 4L7 17',wifi:'M3 8a15 15 0 0 1 18 0M6 12a10 10 0 0 1 12 0m-9 4a5 5 0 0 1 6 0m-3 4h.01',usb:'M12 21V3m-3 3 3-3 3 3M12 16l-6-4V9m6 3 6-4V5M4 7h4v2H4zM16 3h4v2h-4z',check:'m5 12 4 4L19 6',info:'M12 11v6m0-10h.01M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0'};
const icon = name => `<svg class="icon" viewBox="0 0 24 24" aria-hidden="true"><path d="${paths[name] || paths.info}"/></svg>`;
const esc = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const profile = () => types[state.type];
const isBt = () => ['classic','ble'].includes(state.type);
const save = () => { try { localStorage.setItem(key, JSON.stringify(state)); } catch { /* The guide remains usable without browser storage. */ } };
const details = (title, copy) => `<details class="details"><summary>${title}</summary><p>${copy}</p></details>`;
const hint = copy => `<div class="hint">${icon('info')}<p>${copy}</p></div>`;
const identity = () => `<div class="identity"><strong>${esc(state.selected || profile().adapter)}</strong><p>${esc(state.address || profile().id)}</p></div>`;
const field = (name,label,value,extra='') => `<label class="field" for="${name}">${label}</label><input id="${name}" data-field="${name}" type="text" value="${esc(value)}" ${extra}>`;
const choice = (id,title,detail,selected,kind) => `<button class="choice" role="radio" aria-checked="${selected}" data-choice="${id}">${icon(kind)}<span><strong>${esc(title)}</strong><small>${esc(detail)}</small></span><span class="radio" aria-hidden="true"></span></button>`;
function diagram() {
  return `<figure class="diagram"><svg viewBox="0 0 320 105" role="img" aria-label="Connect the adapter to the vehicle OBD port, then connect the phone"><g fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 28h58l-8 32H20zM24 38h3m8 0h3m8 0h3m8 0h3M26 49h3m8 0h3m8 0h3"/><path d="M76 45h32m-6-5 6 5-6 5"/><rect x="121" y="20" width="60" height="56" rx="8"/><path d="M133 32h36m-26 32h16M126 76v10h50V76"/><rect x="253" y="9" width="50" height="82" rx="8"/><path d="M270 18h16m-13 62h10"/>${state.type === 'usb' ? '<path d="M187 45h60m-6-5 6 5-6 5"/>' : '<path d="M201 34a25 25 0 0 1 0 26m12-34a40 40 0 0 1 0 42m12-50a54 54 0 0 1 0 58"/>'}</g></svg><figcaption><span>OBD port</span><span>Adapter</span><span>Phone</span></figcaption></figure>`;
}
function sequence() {
  return state.type === 'wifi' ? ['type','plug','network','endpoint','review','done'] : state.type === 'usb' ? ['type','plug','devices','access','serial','review','done'] : ['type','plug','access','devices','pair','review','done'];
}
function go(page) {
  state.history.push(state.page); state.page = page; save(); render(); $('screen').focus(); window.scrollTo({top:0,behavior:'instant'});
}
function back() {
  if ($('help-sheet').open) return $('help-sheet').close();
  if ($('os-prompt').open) return $('os-prompt').close();
  if (!state.history.length) return;
  state.page = state.history.pop(); save(); render(); $('screen').focus();
}
function render() {
  const p = profile();
  let title='', copy='', content='', action='Continue', disabled=false;
  const seq = sequence();
  const index = Math.max(0,seq.indexOf(state.page));
  $('step-label').textContent = state.page === 'done' ? 'Connection settings saved' : `Step ${index+1} of ${seq.length-1} · ${['type','plug'].includes(state.page) ? 'Set up your adapter' : p.name}`;
  $('preview-screen').value=state.page==='handoff'?'done':state.page;
  $('progress').setAttribute('aria-valuenow',Math.min(100,Math.round(index/(seq.length-1)*100)));
  $('progress').firstElementChild.style.width = `${Math.max(4,index/(seq.length-1)*100)}%`;
  $('back').disabled = !state.history.length;
  switch(state.page) {
    case 'type':
      title='How does it connect?'; copy='Choose your adapter’s connection. I’ll take you through the rest.';
      content=`<div class="choices" role="radiogroup" aria-label="Adapter connection">${Object.entries(types).map(([id,t])=>choice(id,t.name,t.detail,id===state.type,t.icon)).join('')}</div>`;
      break;
    case 'plug':
      title='Plug in your adapter'; copy='Find the OBD port, usually below the steering wheel. Park safely and follow the adapter’s ignition instructions.';
      content=diagram()+hint(state.type==='usb'?'Connect it to your phone with a USB data cable. Use a phone USB adapter if needed.':'Keep the phone near the powered adapter.');
      content+=details('Before you continue',state.type==='classic'?'If your model has a Pair button, follow its manual to enter pairing mode just before scanning. Never guess a PIN or hold a reset button.':state.type==='ble'?'OBDLink CX has no Pair button. Close other OBD apps that might be using it.':state.type==='wifi'?'Find the network name, IPv4 address and TCP port in your adapter’s manual. There is no universal adapter address.':'Your phone must support USB accessories. Only supported FTDI serial bridges are selectable; a USB bridge match does not prove vehicle compatibility.');
      action='Adapter is plugged in'; break;
    case 'access':
      title=state.denied?'Access is still needed':state.access?(isBt()?'Turn on Bluetooth':'USB access allowed'):(isBt()?'Allow nearby devices':'Allow this USB adapter');
      copy=state.denied?'Your place is saved. Allow access in Android settings, then come back.':state.access?'GarageAid needs Bluetooth on to find your adapter.':'Android will ask for access to '+(isBt()?'find and connect to the adapter you choose.':'the selected USB device.');
      content=state.type==='usb'?identity():`<div class="identity"><strong>${state.access?'Nearby devices allowed':'Nearby devices'}</strong><p>${state.powered?'Bluetooth on':state.access?'Bluetooth is off':'Permission not yet allowed'}</p></div>`;
      content+=details('Why this access?',isBt()?'Access lets GarageAid discover and connect to your chosen adapter. On Android 11, scanning needs Location permission and Location services; GarageAid does not derive your location. Permissions, scanning and pairing are separate.':'Android grants access to this exact attached USB device. Reconnecting may require choosing the device and allowing access again.');
      action=state.denied?'Open app permissions':state.type==='usb'?'Allow USB access':state.access?'Enable Bluetooth':'Allow nearby devices'; break;
    case 'devices':
      title='Choose your adapter';
      copy=state.scanned?(state.empty?'Nothing found yet. Check power and the adapter’s pairing instructions.':'Select the device you recognize.'):(state.type==='usb'?'Check the devices attached to your phone.':'Scan when your adapter is ready to be found.');
      if(state.scanned&&!state.empty) {
        content=`<div class="choices" role="radiogroup" aria-label="Found adapters">${choice('device',p.adapter,p.id,state.selected===p.adapter,p.icon)}</div>`;
        content+=hint(state.type==='usb'?'Attached USB device · access is checked next.':'Found in the last completed scan · not yet '+(state.type==='ble'?'checked':'paired')+'.');
      } else content=diagram();
      content+=details('Adapter not listed?',state.type==='usb'?'Check the USB data cable and phone accessory support. FTDI 0403:6001 and 0403:6015 are supported; cameras, composite devices and other serial chips are not.':'Check power and model-specific pairing mode, then scan again. A paired device or previous scan result does not prove it is nearby. Names alone do not prove compatibility.')+(state.scanned?'<button class="text-button" data-action="scan">'+(state.type==='usb'?'Refresh devices':'Scan again')+'</button>':'');
      if(isBt()) content+=details('Enter a known Bluetooth address',field('address','Bluetooth address',state.address,'maxlength="17" placeholder="AA:BB:CC:DD:EE:FF"')+'<button class="text-button" data-action="manual">Use this address</button><p>Manual entry does not verify proximity or compatibility.</p>');
      action=state.scanned&&!state.empty?'Use selected adapter':state.type==='usb'?'Find attached devices':'Scan for adapters';
      disabled=state.scanned&&!state.empty&&!state.selected; break;
    case 'pair':
      title=state.unknown?'Check what happened':state.checked?'Adapter checked':state.type==='ble'?'Connect your CX':'Pair with your adapter';
      copy=state.unknown?'The last pairing result is uncertain. Check its status before doing anything else.':state.checked?'Phone-side setup is ready to review. Your vehicle has not been tested.':state.type==='ble'?'I’ll check its Bluetooth LE service. Android may also ask you to pair.':'Android will handle pairing. Use the PIN from your adapter’s instructions if asked.';
      content=identity()+details('What happens next?',state.type==='ble'?'Only the OBDLink CX FFF0 service with FFF1 notifications and FFF2 writes is supported here. CX has no physical Pair button. Other BLE profiles and J1850 are unsupported.':'This uses Bluetooth Classic Serial Port Profile (SPP). Pairing connects your phone to the adapter; it does not establish vehicle communication.');
      action=state.unknown?'Check pairing status':state.checked?'Review settings':state.type==='ble'?'Connect selected CX':'Pair selected adapter'; break;
    case 'network':
      title='Join the adapter’s Wi-Fi'; copy='Open Android Wi-Fi settings and select the network named in your adapter’s manual.';
      content=diagram()+hint('Android may say “No internet”. Stay connected to the adapter network.'); action='Open Wi-Fi settings'; break;
    case 'endpoint':
      title='Add its network address'; copy='Use the IPv4 address and TCP port in your adapter’s manual.';
      content=field('host','Adapter IPv4 address',state.host,'inputmode="decimal" placeholder="From the adapter manual" maxlength="15"')+field('port','TCP port',state.port,'inputmode="numeric" maxlength="5"')+details('About these settings','The app starts with port 35000; your adapter may differ. IPv4 uses four numbers from 0 to 255. The port must be 1–65535. You can edit these later in OBD settings.');
      action='Review settings'; break;
    case 'serial':
      title='Check the serial speed'; copy='Choose the speed documented for your USB adapter.';
      content='<label class="field" for="baud">Serial speed</label><select id="baud" data-field="baud">'+['9600','38400','57600','115200','230400'].map(n=>`<option ${n===state.baud?'selected':''} value="${n}">${n} baud</option>`).join('')+'</select>'+details('About this setting','The app starts at 115200 baud. Confirm against your adapter’s manual. The supported serial profile uses 8N1 without flow control. Change it later in OBD settings.');
      action='Use this speed'; break;
    case 'review':
      title='Everything look right?'; copy='Save these connection settings on your phone. You can change them later in OBD settings.';
      content=`<dl class="summary"><div><dt>Connection</dt><dd>${esc(p.profile)}</dd></div><div><dt>Adapter</dt><dd>${esc(state.selected||p.adapter)}</dd></div><div><dt>${state.type==='wifi'?'Network address':state.type==='usb'?'Serial speed':'Bluetooth address'}</dt><dd>${esc(state.type==='wifi'?state.host+':'+state.port:state.type==='usb'?state.baud+' baud':state.address||p.id)}</dd></div></dl>`+hint('Vehicle communication hasn’t been tested. Saving won’t start a reading.');
      action='Save connection settings'; break;
    case 'done':
      title='Adapter settings saved'; copy='Next, check whether your vehicle responds. Start that test when you’re ready.';
      content=identity()+hint('No vehicle readings have been taken or sent.'); action='Continue to vehicle test'; break;
    case 'handoff':
      title='Ready for a vehicle test';copy='This is the handoff to Vehicle & readings. The test starts only when you choose Test vehicle connection there.';
      content=hint('The clickable draft ends here. No ECU request or upload was made.');action='Back to saved settings';break;
    default: state.page='type'; return render();
  }
  $('screen').innerHTML=(state.page==='done'?`<div class="success">${icon('check')}</div>`:'')+`<h2>${title}</h2><p class="lead">${copy}</p>${content}<p class="error" id="validation" role="alert"></p>`;
  $('next').textContent=action; $('next').disabled=disabled;
  if(state.page==='handoff') { $('step-label').textContent='Vehicle & readings · Separate task'; $('progress').setAttribute('aria-valuenow','100'); $('progress').firstElementChild.style.width='100%'; }
  save();
}
function scan() {
  state.scanned=true;state.empty=$('scenario').value==='empty';state.selected='';save();render();
  $('announcement').textContent=state.empty?'No example devices found':'One example adapter found';
}
let pendingPrompt=null;
function prompt(title,copy,accept,label='Allow in preview') {
  $('os-title').textContent=title;$('os-copy').textContent=copy;$('allow').textContent=label;
  pendingPrompt=accept;$('os-prompt').showModal();
}
function next() {
  switch(state.page) {
    case 'type': return go('plug');
    case 'plug': return go(state.type==='wifi'?'network':state.type==='usb'?'devices':'access');
    case 'access':
      return prompt(state.type==='usb'?'Allow USB device access?':state.denied?'App permissions':state.access?'Turn on Bluetooth?':'Allow nearby devices?',state.type==='usb'?'GarageAid would access the selected FTDI USB attachment.':state.denied?'In the native app, allow access in Android settings, then return to this step.':state.access?'Android asks before enabling Bluetooth.':'GarageAid would find and connect to your selected adapter.',()=>{
        state.denied=false;
        if(state.type==='usb'){state.access=true;return go('serial');}
        if(!state.access){state.access=true;save();return render();}
        state.powered=true;state.scanned=false;return go('devices');
      },state.denied?'Access allowed · return':'Allow in preview');
    case 'devices': if(!state.scanned||state.empty)return scan(); if(state.selected)return go(state.type==='usb'?'access':'pair');return;
    case 'pair':
      if(state.unknown){state.unknown=false;state.checked=true;save();render();return;}
      if(state.checked)return go('review');
      return prompt(state.type==='ble'?'Connect OBDLink CX?':'Pair selected adapter?',`Selected: ${state.selected}. Follow Android’s pairing prompt and your adapter’s instructions. No PIN is guessed by this draft.`,()=>{
        if($('scenario').value==='unknown'){state.unknown=true;save();render();}else{state.checked=true;go('review');}
      },state.type==='ble'?'CX checked in preview':'Paired in preview');
    case 'network': return prompt('Android Wi-Fi settings','Select the network from your adapter’s manual. This preview does not inspect or change your network.',()=>{state.selected=profile().adapter;go('endpoint');},'I joined the adapter network');
    case 'endpoint': {
      const octets=state.host.trim().split('.');
      if(octets.length!==4||!octets.every(n=>/^\d{1,3}$/.test(n)&&Number(n)<=255)||!/^\d+$/.test(state.port)||Number(state.port)<1||Number(state.port)>65535){$('validation').textContent='Check the IPv4 address and port against your adapter’s manual.';return;}
      return go('review');
    }
    case 'serial':return go('review');
    case 'review':state.saved=true;return go('done');
    case 'done':return go('handoff');
    case 'handoff':return go('done');
  }
}
const localTopics = () => [
  ['What do I do here?',({type:'Choose the connection printed on your adapter or in its manual. Bluetooth LE here supports OBDLink CX only.',plug:'Locate the OBD socket under the driver’s dashboard. Follow your vehicle and adapter instructions for ignition and power. Do not force the connector.',access:'Allow the contextual Android access request. Denial keeps your choices; use app permissions to recover.',devices:'Scan explicitly, then choose the identity you recognize. A previous scan or pairing does not prove the adapter is nearby.',pair:'Pair only the selected adapter. Follow its documented PIN instructions. If the result is uncertain, check status before another attempt.',network:'Open Android Wi-Fi settings, join your adapter’s network, then return.',endpoint:'Enter the documented IPv4 address and TCP port. There is no universal adapter address.',serial:'Confirm the serial speed in your adapter’s manual. The initial app value is 115200 baud.',review:'Review the transport, identity and connection values. Save applies this draft; it does not test the vehicle.',done:'Configuration is saved. Vehicle testing, ECU reads and sending evidence stay separate.',handoff:'The native Vehicle & readings workspace owns testing and reading. This draft ends at that handoff.'})[state.page]],
  ['My adapter isn’t showing up','Check its power, connection type and model-specific pairing instructions. Close another OBD app if it is using the adapter. Scan again only when ready.'],
  ['Will I lose my progress?','Your choices stay in this browser on this device. Back and Help preserve them. Returning does not repeat permission requests, scans, pairing or saving.']
];
function help() {
  $('local-help').innerHTML=localTopics().map(([q,a])=>`<details class="faq"><summary>${q}</summary><p>${a}</p></details>`).join('');
  $('ai-mode').textContent=$('offline').checked?'AI unavailable. The local instructions above still work; your place is kept.':'Ask about this step. Answers here are scripted examples, not a live AI model.';
  $('question-form').hidden=$('offline').checked;$('answer').textContent='';$('help-sheet').showModal();
}
$('screen').addEventListener('click',event=>{
  const row=event.target.closest('[data-choice]');
  if(row){
    if(row.dataset.choice==='device'){state.selected=profile().adapter;state.address='';}
    else if(row.dataset.choice!==state.type){const history=state.history;state={...fresh(),history,type:row.dataset.choice};}
    save();render();$('screen').querySelector(`[data-choice="${row.dataset.choice}"]`)?.focus();return;
  }
  const action=event.target.closest('[data-action]')?.dataset.action;
  if(action==='scan')scan();
  if(action==='manual'){
    if(!/^([0-9A-F]{2}:){5}[0-9A-F]{2}$/i.test(state.address)){$('validation').textContent='Enter six pairs, such as AA:BB:CC:DD:EE:FF.';return;}
    state.selected='Manually entered adapter';state.checked=false;go('pair');
  }
});
$('screen').addEventListener('input',event=>{if(event.target.dataset.field){state[event.target.dataset.field]=event.target.value;state.saved=false;save();}});
$('screen').addEventListener('change',event=>{if(event.target.dataset.field){state[event.target.dataset.field]=event.target.value;save();}});
$('screen').addEventListener('keydown',event=>{
  const radio=event.target.closest('[role=radio]');if(!radio||!['ArrowDown','ArrowUp','ArrowLeft','ArrowRight'].includes(event.key))return;
  event.preventDefault();const rows=[...radio.parentElement.querySelectorAll('[role=radio]')];const delta=['ArrowDown','ArrowRight'].includes(event.key)?1:-1;rows[(rows.indexOf(radio)+delta+rows.length)%rows.length].click();
});
$('next').addEventListener('click',next);$('back').innerHTML=icon('back');$('back').addEventListener('click',back);$('help').addEventListener('click',help);
document.querySelector('[data-close]').innerHTML=icon('close');
document.querySelector('[data-close]').addEventListener('click',()=>$('help-sheet').close());
$('allow').addEventListener('click',()=>{const accept=pendingPrompt;pendingPrompt=null;$('os-prompt').close();accept?.();save();});
$('deny').addEventListener('click',()=>{pendingPrompt=null;$('os-prompt').close();if(state.page==='access'){state.denied=true;save();render();}});
$('os-prompt').addEventListener('cancel',()=>{pendingPrompt=null;});
$('question-form').addEventListener('submit',event=>{event.preventDefault();$('answer').textContent='Example assistant reply: '+localTopics()[0][1]+' You stay in control of the next action.';});
$('offline').addEventListener('change',()=>{if($('help-sheet').open){$('help-sheet').close();help();}});
$('dark').addEventListener('change',()=>document.body.classList.toggle('dark',$('dark').checked));
$('large').addEventListener('change',()=>document.body.classList.toggle('large',$('large').checked));
$('reset').addEventListener('click',()=>{state=fresh();$('scenario').value='normal';save();render();window.scrollTo({top:0,behavior:'instant'});});
if(!types[state.type])state=fresh();
function preview(page,type=state.type) {
  if(![...$('preview-screen').options].some(o=>o.value===page))return;
  if(['network','endpoint'].includes(page))type='wifi';
  if(page==='serial')type='usb';
  if(page==='pair'&&!['classic','ble'].includes(type))type='classic';
  state={...fresh(),type:types[type]?type:'classic',page,history:page==='type'?[]:['type']};
  if(!['type','plug','devices'].includes(page)) { state.selected=profile().adapter; }
  if(['pair','review','done','serial'].includes(page)) { state.access=true;state.powered=true; }
  if(['review','done'].includes(page)) { state.host='192.168.0.10';state.checked=true; }
  if(page==='done')state.saved=true;
  if(page==='devices'){state.scanned=true;}
  save();render();
}
$('preview-screen').addEventListener('change',()=>{preview($('preview-screen').value);window.scrollTo({top:0,behavior:'instant'});});
const query=new URLSearchParams(location.search);
if(query.has('screen'))preview(query.get('screen'),query.get('type')||'classic');
if(query.get('theme')==='dark'){$('dark').checked=true;document.body.classList.add('dark');}
if(query.get('text')==='large'){$('large').checked=true;document.body.classList.add('large');}
render();
if(query.get('prompt')==='1'&&['access','pair','network'].includes(state.page))next();
