const paths={back:'<path d="m14 5-7 7 7 7M7 12h14"/>',arrow:'<path d="m9 5 7 7-7 7"/>',mic:'<rect x="9" y="2" width="6" height="13" rx="3"/><path d="M5 10v2a7 7 0 0 0 14 0v-2M12 19v3m-4 0h8"/>',pin:'<path d="M8 3h8m-7 0v6l-3 4v3h12v-3l-3-4V3M12 16v6"/>',record:'<circle cx="12" cy="12" r="8" fill="currentColor" stroke="none"/>',stop:'<rect x="5" y="5" width="14" height="14" rx="2"/>',check:'<circle cx="12" cy="12" r="9"/><path d="m7 12 3 3 7-7"/>',bluetooth:'<path d="m7 6 10 12-5 4V2l5 4L7 18"/>',bluetoothOff:'<path d="M12 8V2l5 4-3 3M7 18l3-3m2 2v5l5-4M3 3l18 18"/>',help:'<circle cx="12" cy="12" r="9"/><path d="M9.5 8a2.5 2.5 0 1 1 4 2c-1 .7-1.5 1-1.5 3m0 3v.1"/>',video:'<rect x="2" y="5" width="13" height="14" rx="2"/><path d="m15 9 7-4v14l-7-4"/>',car:'<path d="m4 10 2-6h12l2 6M3 10h18v8H3zM5 18v3m14-3v3M6 14h2m8 0h2"/>',obd:'<path d="M3 5h18v14H3zM7 9v6m5-6v6m5-6v6"/>',files:'<path d="M3 5h7l2 3h9v12H3z"/>',settings:'<path d="m9 3-1 3-3 1-2 5 2 5 3 1 1 3h6l1-3 3-1 2-5-2-5-3-1-1-3z"/><circle cx="12" cy="12" r="3"/>',clock:'<circle cx="12" cy="12" r="9"/><path d="M12 6v6l4 2"/>',save:'<path d="M4 3h13l3 3v15H4zM8 3v6h8V3M8 21v-7h8v7"/>',capture:'<path d="M3 7h5l2-3h4l2 3h5v14H3z"/><circle cx="12" cy="14" r="4"/>'};
const icon=n=>`<svg viewBox="0 0 24 24" aria-hidden="true">${paths[n]||paths.help}</svg>`;
const $=s=>document.querySelector(s);const screen=$('#screen');let page='home',stack=[],sim=0,delay=10,obd=null,video=null,bt=null,confirmDisconnect=false,feedbackTimer;const origin=Date.now();
const now=()=>origin+sim*60000;const active=x=>x&&['recording','monitoring','connecting','connected','saving','stopping'].includes(x.state);const visible=x=>x&&(active(x)||now()-x.ended<delay*60000);const ago=x=>`${Math.max(0,Math.floor((now()-x.ended)/60000))} min ago`;const titleCase=s=>s.charAt(0).toUpperCase()+s.slice(1);const titles={home:'Home',diagnostics:'Diagnostics',obd:'Read and monitor',capture:'Capture',video:'Video',bluetooth:'OBD adapter',settings:'Settings',appearance:'Appearance',retention:'Activity status bar',library:'Saved readings',voice:'Voice & helper',cars:'Cars',history:'Maintenance history'};
const routes={obd:'Home → Diagnostics → Read and monitor',bluetooth:'Home → Settings → OBD adapter',video:'Home → Capture → Video',retention:'Home → Settings → Appearance → Activity status bar'};
function row(go,i,title,detail){return `<button class="row" data-go="${go}">${icon(i)}<span class="row-copy"><strong>${title}</strong><small>${detail}</small></span><span class="chevron">${icon('arrow')}</span></button>`}
function action(id,label,kind=''){return `<button class="button ${kind}" data-action="${id}">${label}</button>`}
function status(i,title,detail,isRecording=false){return `<div class="status-block"><div class="status-heading ${isRecording?'recording':''}">${icon(i)}<span>${title}</span></div><p>${detail}</p></div>`}
function notify(message){clearTimeout(feedbackTimer);$('#feedback').textContent=message;$('#feedback').hidden=false;feedbackTimer=setTimeout(()=>$('#feedback').hidden=true,4500)}
function go(target){if(page==='video'&&video?.state==='recording'&&target!=='video'){video={state:'saved',ended:now()};notify('Video stopped and saved when leaving Capture.')}if(page===target)return;stack.push({page,scroll:screen.scrollTop});page=target;confirmDisconnect=false;render();screen.scrollTop=0}
function back(){if(!stack.length)return;const prior=stack.pop();if(page==='video'&&video?.state==='recording'){video={state:'saved',ended:now()};notify('Video stopped and saved when leaving Capture.')}page=prior.page;confirmDisconnect=false;render();screen.scrollTop=prior.scroll}
function item(type, activity) {
 const name = {obd: 'OBD data', video: 'Video', bluetooth: 'Bluetooth'}[type];
 const state = activity.state;
 const label = titleCase(state);
 const kind = {recording: 'running', connected: 'connected'}[state] ?? 'recent';
 const icons = {
  obd: {recording: 'record', saving: 'save', default: 'stop'},
  video: {default: 'video'},
  bluetooth: {connected: 'bluetooth', unknown: 'help', default: 'bluetoothOff'},
 }[type];
 return `<button class="activity-item ${kind}" data-go="${type}" aria-label="${name}, ${label}. Open ${titles[type]}.">${icon(icons[state] ?? icons.default)}<span><b>${name}</b><small>${label}</small></span></button>`;
}
function bar(){const entries=[['obd',obd],['video',video],['bluetooth',bt]].filter(([,x])=>visible(x));const bar=$('#activity-bar');bar.innerHTML=entries.map(([type,x])=>item(type,x)).join('');bar.classList.toggle('three',entries.length===3)}
function videoScreen() {
 const running = video?.state === 'recording';
 const saving = video?.state === 'saving';
 const savedFiles = video?.state === 'saved'
  ? row('library', 'files', 'Browse saved files', 'Open videos saved on this phone')
  : '';
 const actionButton = running
  ? action('stop-video', 'Stop recording', 'danger')
  : action('start-video', 'Start recording');

 return `<div class="viewfinder" role="group" aria-label="Camera preview">
   ${running ? '<time class="recording-time" datetime="PT18S" aria-label="18 seconds elapsed">00:18</time>' : ''}
   ${saving ? '<progress aria-label="Saving video"></progress>' : '<span class="focus-mark" aria-hidden="true"></span>'}
  </div>
  ${saving ? '' : `<div class="video-controls">${actionButton}${savedFiles}</div>`}`;
}

function completeVideoSave() {
 if (video?.state !== 'saving') return;
 video = {state: 'saved', ended: now()};
 if (page === 'video') {
  render();
 } else {
  $('#complete-save').hidden = true;
  bar();
 }
}

function render(){
 $('#page-title').textContent=titles[page];$('#back').innerHTML=icon('back');$('#back').hidden=!stack.length;$('#voice').innerHTML=icon('mic');$('#pin').innerHTML=icon('pin');$('#route-caption').textContent=routes[page]||`Home${page==='home'?'':' → '+titles[page]}`;
 const showingVideo = page === 'video';
 screen.classList.toggle('video-screen', showingVideo);
 $('#voice').hidden = showingVideo;
 $('#pin').hidden = showingVideo;
 $('#complete-save').hidden = video?.state !== 'saving';
 const connected=bt?.state==='connected';const recording=obd?.state==='recording';const minutes=sim===0?'No time advanced.':`${sim} simulated minute${sim===1?'':'s'} advanced.`;$('#clock-note').textContent=`${minutes} Stopped statuses stay ${delay} min.`;$('#advance').textContent=`Advance ${delay} minutes`;
 if(page==='home')screen.innerHTML=row('cars','car','Cars','Profiles and saved car details')+row('diagnostics','obd','Diagnostics','Read, monitor and review saved readings')+row('capture','capture','Capture','Photos and video on this phone')+row('history','clock','Maintenance history','Saved work and service records')+row('library','files','Library','Saved readings and media')+row('settings','settings','Settings','Workspace, voice, devices and access');
 if(page==='diagnostics')screen.innerHTML=row('obd','obd','Read and monitor',recording?'Recording OBD data':'Live data and recording controls')+row('library','files','Saved readings','Snapshots and metric recordings')+row('bluetooth','bluetooth','OBD adapter',connected?'OBDLink CX · Connected':'Connection settings');
 if(page==='obd'){screen.innerHTML=status(recording?'record':obd?.state==='saving'?'save':'stop',obd?titleCase(obd.state):'Not recording',recording?'OBDLink CX · Bluetooth · Recording on this phone':obd?.state==='interrupted'?'Bluetooth connection lost. Partial data kept for review.':obd?.state==='stopped'?`Last recording stopped ${ago(obd)}. Saved readings are kept.`:'Open a recording or explicitly start a new one.',recording)+`<div class="reading"><span>Adapter</span><strong>${connected?'Connected':'Not connected'}</strong></div>${recording?'<div class="reading"><span>Elapsed</span><strong>02:34</strong></div><div class="readings"><div class="reading"><span>Engine speed</span><strong>820 rpm</strong></div><div class="reading"><span>Coolant</span><strong>88 °C</strong></div></div>':''}<div class="actions">${recording?action('stop-obd','Stop recording','danger'):obd?.state==='saving'?'<button class="button" disabled>Saving…</button>':`<button class="button" data-action="start-obd" ${connected?'':'disabled'}>Start recording</button>`}</div>${!connected?'<p class="subtle">Connect the adapter before starting a recording.</p>':''}`+row('bluetooth','bluetooth','Adapter controls',connected?'Manage the active connection':'Connect or review Bluetooth access')+row('library','files','Saved readings','Open the last recording')+'<p class="note">Sample readings in this draft. Stopping recording leaves the Bluetooth connection available.</p>'}
 if(page==='bluetooth'){const unknown=bt?.state==='unknown';screen.innerHTML=status(unknown?'help':connected?'bluetooth':'bluetoothOff',unknown?'Connection unknown':connected?'Connected':'Disconnected',unknown?'Bluetooth access cannot be verified. Connection state is unknown.':connected?'OBDLink CX · Verified app connection':bt?`OBDLink CX · Connection ended ${ago(bt)}`:'No active GarageAid adapter connection.')+`<div class="reading"><span>Phone Bluetooth</span><strong>${unknown?'Unknown':'On'}</strong></div><div class="reading"><span>Selected adapter</span><strong>OBDLink CX</strong></div><p class="note">Radio on and paired do not prove a connection to the adapter or vehicle.</p><div class="actions">${action(connected?'disconnect':'connect',connected?'Disconnect':'Connect')}</div>${confirmDisconnect?`<div class="inline-confirm"><strong>Stop recording and disconnect?</strong><p>The current recording will be saved before disconnecting.</p><div class="actions">${action('confirm-disconnect','Stop and disconnect','danger')}${action('cancel-disconnect','Cancel','secondary')}</div></div>`:''}<button class="row access-row" data-action="access">${icon('bluetooth')}<span class="row-copy"><strong>Bluetooth access</strong><small>${unknown?'Cannot verify access':'Configured'} · Open Android access settings</small></span><span class="chevron">${icon('arrow')}</span></button><p class="note">One access button shows its verified status and opens Android consent/settings. Connect remains a separate device action.</p>`}
 if(page==='capture')screen.innerHTML=row('video','video','Video',video?.state==='recording'?'Recording':'Open video controls and last capture')+'<p class="note">Photos and video use the same selected camera. This draft focuses on video status.</p>';
 if(showingVideo)screen.innerHTML=videoScreen();
 if(page==='settings')screen.innerHTML='<div class="section-label">Your workspace</div>'+row('appearance','settings','Appearance','Theme, text and activity status bar')+'<div class="section-label">Voice & capture</div>'+row('voice','mic','Voice & helper','Automatic AI with local fallback')+row('capture','video','Camera & recording','One shared camera for photos and video')+'<div class="section-label">Devices & access</div>'+row('bluetooth','bluetooth','OBD adapter','Connection and Bluetooth access');
 if(page==='appearance')screen.innerHTML='<p class="subtle">Use device theme</p>'+row('retention','clock','Activity status bar',`Keep stopped statuses for ${delay} minutes`);
 if(page==='retention')screen.innerHTML='<p>Keep recently stopped statuses available so you can return to their controls.</p>'+`<label class="field">Keep stopped statuses<select id="delay">${[1,5,10,30,60].map(n=>`<option value="${n}" ${delay===n?'selected':''}>${n} minute${n===1?'':'s'}${n===10?' (default)':''}</option>`).join('')}<option value="custom" ${![1,5,10,30,60].includes(delay)?'selected':''}>Custom…</option></select><small>Applies to stopped recordings and disconnected Bluetooth.</small></label><label class="field" id="custom-field" ${[1,5,10,30,60].includes(delay)?'hidden':''}>Minutes<input id="custom-delay" type="number" min="1" max="60" step="1" value="${delay}"><small>Enter a whole number from 1 to 60.</small></label><p class="subtle">Running work remains visible. This setting does not keep recording or Bluetooth running.</p><p class="note">Measured from when each activity actually ends. Opening a control screen does not restart the timer.</p><div class="actions">${action('save-delay','Save changes')}${action('cancel-delay','Cancel','secondary')}</div>`;
 if(page==='library')screen.innerHTML=row('obd','files','OBD data · Last session','Saved locally · Sample record')+row('video','video','Video · Last capture','Saved locally · Sample file')+'<p class="note">Illustrative saved entries. Expiring a status never deletes its recording.</p>';
 if(page==='voice')screen.innerHTML=status('mic','Automatic voice assistance','Gemini with automatic Vosk fallback.')+'<p class="subtle">Voice controls remain in the top bar. This status draft does not change provider defaults or permission behavior.</p>';
 if(page==='cars'||page==='history')screen.innerHTML='<p class="subtle">This existing task page is outside the status-bar draft. Use Back to return to Home.</p>';
 bar();
}
function scenario(name) {
 obd = video = bt = null;
 sim = 0;
 page = 'home';
 stack = [];
 confirmDisconnect = false;
 if (name === 'recording' || name === 'all') {
  obd = {state: 'recording'};
  bt = {state: 'connected'};
 }
 if (name === 'stopped') {
  obd = {state: 'stopped', ended: now()};
  bt = {state: 'connected'};
 }
 if (name === 'disconnected') {
  obd = {state: 'interrupted', ended: now()};
  bt = {state: 'disconnected', ended: now()};
 }
 if (name === 'unknown') bt = {state: 'unknown', ended: now()};
 if (['all', 'video', 'saving'].includes(name)) {
  video = {state: name === 'saving' ? 'saving' : 'recording'};
  page = 'video';
  stack = [{page: 'home', scroll: 0}, {page: 'capture', scroll: 0}];
 }
 $('#feedback').hidden = true;
 render();
 screen.scrollTop = 0;
}
document.addEventListener('click',e=>{const goButton=e.target.closest('[data-go]');if(goButton){go(goButton.dataset.go);return}const a=e.target.closest('[data-action]')?.dataset.action;if(!a)return;
 if(a==='stop-obd'){obd={state:'stopped',ended:now()};notify('OBD recording stopped. Bluetooth stays connected.')}
 if(a==='start-obd'){if(bt?.state!=='connected')return;obd={state:'recording'};notify('Simulated OBD recording started.')}
 if(a==='disconnect'){if(obd?.state==='recording'){confirmDisconnect=true}else{bt={state:'disconnected',ended:now()};notify('Simulated Bluetooth disconnected.')}}
 if(a==='confirm-disconnect'){obd={state:'stopped',ended:now()};bt={state:'disconnected',ended:now()};confirmDisconnect=false;notify('Simulated recording saved and adapter disconnected.')}
 if(a==='cancel-disconnect')confirmDisconnect=false;
 if(a==='connect'){bt={state:'connected'};notify('Simulated connection established. Recording has not started.')}
 if(a==='access'){notify('In Android, this same button opens Bluetooth consent/settings. No system settings are opened by this mockup.');return}
 if(a==='start-video')video={state:'recording'};
 if(a==='stop-video'){
  const saving = {state: 'saving'};
  video = saving;
  setTimeout(() => { if (video === saving) completeVideoSave(); }, 1200);
 }
 if(a==='finish-save'){completeVideoSave();return}
 if(a==='save-delay'){const v=$('#delay').value;const n=Number(v==='custom'?$('#custom-delay').value:v);if(!Number.isInteger(n)||n<1||n>60){$('#custom-delay').setAttribute('aria-invalid','true');$('#custom-delay').focus();notify('Enter a whole number from 1 to 60 minutes.');return}delay=n;notify(`Stopped statuses kept for ${delay} minutes in this draft.`);back();return}
 if(a==='cancel-delay'){back();return}render();
});
document.addEventListener('change',e=>{if(e.target.id==='delay')$('#custom-field').hidden=e.target.value!=='custom'});$('#scenario').onchange=e=>scenario(e.target.value);$('#advance').onclick=()=>{sim+=delay;render();notify(`${delay} simulated minutes passed. Running work stays visible.`)};$('#reset').onclick=()=>{delay=10;$('#scenario').value='all';scenario('all')};$('#back').onclick=back;$('#voice').onclick=()=>go('voice');$('#pin').onclick=()=>{const pinned=$('#pin').getAttribute('aria-pressed')!=='true';$('#pin').setAttribute('aria-pressed',String(pinned));$('#pin').setAttribute('aria-label',pinned?'Unpin UI':'Pin UI');notify(pinned?'UI pinned. Your deliberate taps still navigate.':'UI unpinned.')};$('#theme').onclick=()=>{document.body.classList.toggle('dark');$('#theme').textContent=document.body.classList.contains('dark')?'Light preview':'Dark preview'};document.querySelectorAll('[data-icon]').forEach(el=>el.innerHTML=icon(el.dataset.icon));scenario('all');
