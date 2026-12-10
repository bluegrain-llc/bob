'use strict';
// Public interaction model for the settings design draft.
const settingsDefaults = {
  name: 'Bob', voice: 'automatic', recognition: 'vosk', rate: '1.0',
  camera: 'Rear camera', seconds: '120', mib: '200', theme: 'system', text: 'standard',
  permissions: {microphone: 'allowed', camera: 'allowed', nearby: 'not-requested', notifications: 'not-requested'},
  adapter: {transport: 'classic', name: '', host: '', port: '35000', baud: '115200'},
};
let settingsSaved = {};
try { settingsSaved = JSON.parse(localStorage.getItem('garageaid-settings-draft-v1') || '{}'); } catch {}
const settingsPrefs = {...structuredClone(settingsDefaults), ...settingsSaved,
  permissions: {...settingsDefaults.permissions, ...settingsSaved.permissions},
  adapter: {...settingsDefaults.adapter, ...settingsSaved.adapter}};
const settingsUi = {query: '', drafts: {}, error: '', checks: '', busy: false, permission: null, cleanup: false};
const settingGroups = [
  {title: 'Your workspace', items: [
    ['workspace', 'home', 'App view', () => s.view === 'workshop' ? 'Workshop' : 'Personal', 'personal workshop clients cars jobs'],
    ['appearance', 'appearance', 'Appearance', () => `${({system:'Use device theme',light:'Light',dark:'Dark'})[settingsPrefs.theme]} · ${settingsPrefs.text === 'large' ? 'Larger text' : 'Standard text'}`, 'theme dark light text accessibility']
  ]},
  {title: 'Voice & capture', items: [
    ['voice', 'mic', 'Voice & helper', () => `${settingsPrefs.name} · ${settingsPrefs.voice === 'automatic' ? 'Automatic AI with local fallback' : 'Local commands'}`, 'name wake gemini vosk speech recognition sound english'],
    ['camera', 'camera', 'Camera', () => `${settingsPrefs.camera} · Photos & video`, 'front rear usb default source recover'],
    ['recording', 'video', 'Recording limits', () => `${settingsPrefs.seconds} seconds · ${settingsPrefs.mib} MB`, 'duration video file size']
  ]},
  {title: 'Devices & access', items: [
    ['obd', 'scan', 'OBD adapter', () => settingsPrefs.adapter.name || 'Connect Bluetooth, Wi-Fi or USB', 'dongle diagnostic pairing port baud'],
    ['permissions', 'shield', 'Permissions', () => 'Microphone, camera & device access', 'allow deny nearby bluetooth notifications android'],
    ['connections', 'connection', 'Connection status', () => s.online ? 'Server available · Check your devices' : 'AI unavailable · Local commands ready', 'health internet network offline recover']
  ]},
  {title: 'Storage & app', items: [
    ['storage', 'folder', 'Storage & saved work', () => 'Recording space, media & downloads', 'files free space cleanup library'],
    ['advanced', 'settings', 'Advanced', () => 'Speech recognition & server access', 'provider transcription android openai token https'],
    ['help', 'info', 'Help & about', () => 'Setup guide, recovery & app information', 'version support help guide']
  ]}
];
function initializeSettingsDraft() {
  s.helperName = settingsPrefs.name;
  s.camera = settingsPrefs.camera;
  Object.assign(paths, {
    appearance: 'M12 3a9 9 0 1 0 9 9c0-1.5-1-2-2.3-2H17a2 2 0 0 1-2-2V6c0-1.6-1-3-3-3ZM7 9h.01M9 6h.01M6 13h.01M8 17h.01',
    shield: 'm12 3 8 3v6c0 5-8 9-8 9s-8-4-8-9V6Zm-4 9 3 3 5-6',
    connection: 'M8 8H6a4 4 0 0 0 0 8h3m6-8h3a4 4 0 0 1 0 8h-2M8 12h8',
    usb: 'M12 22V4m-3 3 3-4 3 4M12 17l-5-4V9m5 5 5-4V7M5 7h4v3H5Zm10-2h4v3h-4Z',
    volume: 'm3 9 5 0 5-5v16l-5-5H3Zm13-1a6 6 0 0 1 0 8m3-11a10 10 0 0 1 0 14'
  });
  applySettingsAppearance();
}
function applySettingsAppearance() {
  const p = new URLSearchParams(location.search);
  const dark = settingsPrefs.theme === 'dark' || (settingsPrefs.theme === 'system' && matchMedia('(prefers-color-scheme: dark)').matches);
  document.body.classList.toggle('dark', p.get('theme') === 'dark' || dark);
  document.body.classList.toggle('large', p.has('large') || settingsPrefs.text === 'large');
}
function saveSettingsPrefs() {
  try { localStorage.setItem('garageaid-settings-draft-v1', JSON.stringify(settingsPrefs)); }
  catch { notify('Browser storage is unavailable. Keep this tab open to retain your choices.'); }
  s.helperName = settingsPrefs.name; s.camera = settingsPrefs.camera;
}
function settingButton(label, action, cls = 'text', extra = '') {
  return `<button type="button" class="btn ${cls}" data-setting-action="${action}" ${extra}>${label}</button>`;
}
function settingsPageId() { return s.page.startsWith('settings-') ? s.page.slice(9) : ''; }
function openSetting(id) { settingsUi.error = ''; settingsUi.permission = null; go('settings-' + id); document.querySelector('#settings-title')?.focus({preventScroll:true}); }
function settingsRow(item, compact = false) {
  const [id, glyph, title, summary] = item;
  return `<button class="preference-row ${settingsPageId() === id ? 'selected' : ''}" data-setting-action="open:${id}" ${settingsPageId() === id ? 'aria-current="page"' : ''}>
    <span class="preference-icon">${icon(glyph)}</span><span class="preference-copy"><strong>${title}</strong>${!compact ? `<small>${esc(summary())}</small>` : ''}</span>${!compact ? icon('next') : ''}</button>`;
}
function filteredSettings(query) {
  const q = query.trim().toLowerCase();
  const groups = settingGroups.map(group => ({...group, items: group.items.filter(item => `${item[2]} ${item[3]()} ${item[4]}`.toLowerCase().includes(q))})).filter(group => group.items.length);
  if (!groups.length) return `<div class="settings-empty">${icon('settings')}<h3>No settings found</h3><p>Try “camera”, “voice” or “permissions”.</p>${settingButton('Clear search', 'clear-search')}</div>`;
  return groups.map(group => `<section class="preference-group"><h3>${group.title}</h3>${group.items.map(item => settingsRow(item)).join('')}</section>`).join('');
}
function settingsHome() {
  return `<section class="settings-home"><h2>Settings</h2><p class="lead">Set up GarageAid for the way you work.</p>
    <label class="settings-search">${icon('search')}<input type="search" id="settings-search" placeholder="Search settings" aria-label="Search settings" value="${esc(settingsUi.query)}"></label>
    <button class="voice-status ${!s.online ? 'offline' : ''}" data-setting-action="open:voice">${icon('mic')}<span><strong>${s.tier !== 'paid' || settingsPrefs.voice === 'local' ? 'Local commands ready' : s.online ? 'AI assistance ready' : 'Working with local commands'}</strong><small>${s.tier !== 'paid' ? 'Manual tools and local voice on your plan' : !s.online ? 'AI unavailable. Your work stays saved.' : settingsPrefs.voice === 'local' ? 'Voice controls run on this phone' : 'Gemini with automatic local fallback'}</small></span>${icon('next')}</button>
    <div id="settings-results">${filteredSettings(settingsUi.query)}</div><p class="settings-footnote">You can change these settings any time. Saved work stays with you.</p></section>`;
}
function settingsDetail() {
  const id = settingsPageId();
  const item = settingGroups.flatMap(g => g.items).find(item => item[0] === id);
  const title = item?.[2] || ({'name':'Helper name','recognition':'Speech recognition','server':'Server access','voice-check':'Check voice','camera-recovery':'Recover camera'})[id] || 'Settings';
  return `<div class="settings-layout"><nav class="settings-sidebar" aria-label="Settings categories"><button class="settings-overview" data-setting-action="overview">${icon('back')} All settings</button>${settingGroups.map(group => `<div class="sidebar-group"><h3>${group.title}</h3>${group.items.map(item => settingsRow(item, true)).join('')}</div>`).join('')}</nav><section class="settings-detail"><button class="settings-breadcrumb" data-setting-action="overview">Settings ${icon('next')}</button><h2 tabindex="-1" id="settings-title">${title}</h2>${settingsUi.error ? `<p class="settings-error" role="alert">${esc(settingsUi.error)}</p>` : ''}${settingContent(id)}</section></div>`;
}
function settingsRender() { return s.page === 'settings' ? settingsHome() : settingsDetail(); }
function settingsDescription(text) { return `<p class="settings-description">${text}</p>`; }
function settingsSection(title, content) { return `<section class="settings-section"><h3>${title}</h3>${content}</section>`; }
function settingsInfo(text) { return `<p class="settings-info">${icon('info')}<span>${text}</span></p>`; }
function settingsLink(glyph, title, sub, id) { return settingsRow([id, glyph, title, () => sub]); }
function choice(name, value, title, sub, current, disabled = false) {
  return `<label class="settings-choice ${disabled ? 'unavailable' : ''}"><input type="radio" name="${name}" value="${value}" ${current === value ? 'checked' : ''} ${disabled ? 'disabled' : ''}><span><strong>${title}</strong><small>${sub}</small></span></label>`;
}
function settingsDraft(id, initial) {
  return settingsUi.drafts[id] ||= structuredClone(initial);
}
function settingsForm(id, content, label = 'Save changes') {
  return `<form id="preference-form" class="settings-form" data-preference="${id}">${content}<div class="settings-form-actions"><button type="submit" class="btn primary">${label}</button>${settingButton('Cancel', 'cancel')}</div></form>`;
}
function settingContent(id) {
  if (id === 'workspace') {
    const d = settingsDraft(id, {view: s.view || 'personal'});
    return settingsDescription('Choose the tools you see first. Both views keep your cars, saved work and conversations.') + settingsForm(id,
      choice('view','personal','Personal','Your cars, diagnostics and maintenance history.',d.view) + choice('view','workshop','Workshop','Clients, linked cars, jobs and a detailed worklog.',d.view) + settingsInfo('Your view and AI plan are separate. Switching views does not move or delete your data.'));
  }
  if (id === 'appearance') {
    const d = settingsDraft(id, {theme: settingsPrefs.theme, text: settingsPrefs.text});
    return settingsDescription('Keep controls easy to read, in the workshop or on the road.') + settingsForm(id,
      settingsSection('Theme', choice('theme','system','Use device theme','Follow the light or dark appearance of your phone.',d.theme) + choice('theme','light','Light','Bright surfaces with dark text.',d.theme) + choice('theme','dark','Dark','Dark surfaces with light text.',d.theme)) +
      settingsSection('Text size', choice('text','standard','Standard','Use the regular app type size.',d.text) + choice('text','large','Larger','More room for reading labels and explanations.',d.text)));
  }
  if (id === 'voice') {
    const d = settingsDraft(id,{voice:settingsPrefs.voice,rate:settingsPrefs.rate});
    return settingsDescription('Choose how your helper speaks and see what works when you are offline.') +
      settingsLink('mic','Helper name',`${settingsPrefs.name} · “${settingsPrefs.name}, wake up”`,'name') +
      settingsForm(id,settingsSection('Voice assistance', choice('voice','automatic','Automatic · Recommended','Gemini AI when available. Vosk local commands take over automatically if AI is unavailable.',d.voice) + choice('voice','local','Local commands only','Fixed English commands and Android speech playback. No offline AI answers.',d.voice)) +
      `<div class="settings-info">${icon('connection')}<span><strong>${s.tier !== 'paid' || d.voice === 'local' ? 'Local voice commands' : s.online ? 'Gemini is available' : 'Vosk local fallback is active'}</strong><br>${s.tier !== 'paid' ? 'Your current plan includes local commands. AI assistance requires a paid plan.' : s.online ? 'Wake detection and device commands stay on your phone.' : 'Use touch or local commands. AI answers resume when the service recovers.'}</span></div>` +
      settingsSection('Local speech playback', `<label class="settings-field">Speech rate <span id="rate-value">${Number(d.rate).toFixed(1)}×</span><input type="range" name="rate" min="0.5" max="2" step="0.1" value="${d.rate}"></label><p class="settings-hint">Applies to the Android voice used for local commands.</p>${settingButton(icon('volume')+' Preview voice','preview-voice','outline')}`)) +
      settingsSection('Troubleshooting', settingsLink('mic','Check voice','Microphone, speech volume and local fallback','voice-check') + settingsLink('settings','Speech recognition','Advanced local and server transcription options','recognition'));
  }
  if (id === 'name') {
    const d = settingsDraft(id,{name:settingsPrefs.name});
    return settingsDescription('A short, familiar English name is easier to say while your hands are busy.') + settingsForm(id,
      `<label class="settings-field">Helper name<input name="name" value="${esc(d.name)}" maxlength="24" autocomplete="off" aria-describedby="name-help" required></label><p id="name-help" class="settings-hint">One or two words, 2–24 English letters and spaces. Avoid command words such as “stop” or “cancel”.</p><div class="name-suggestions">${['Bob','Sam','Max','Jack'].map(n=>settingButton(n,'name:'+n,'outline')).join('')}</div><div class="wake-preview">${icon('mic')}<span>Wake phrase<strong id="wake-phrase">“${esc(d.name || 'Your helper')}, wake up”</strong></span></div>` + settingsInfo('Unusual names may need the on-screen Talk button because the local speech vocabulary is limited.'),'Save name');
  }
  if (id === 'camera') {
    const d = settingsDraft(id,{camera:settingsPrefs.camera});
    return settingsDescription('One default camera for both photos and video.') + settingsForm(id,
      settingsSection('Default camera', choice('camera','Rear camera','Rear camera','Phone · Photos and video · Available',d.camera) + choice('camera','Front camera','Front camera','Phone · Photos and video · Available',d.camera) + choice('camera','USB camera','USB camera','No supported USB camera connected',d.camera,true)) +
      settingsInfo('A camera selected by you or the assistant takes priority. After successful use, it stays active for 120 seconds. Recording keeps that camera until it stops. Then GarageAid returns to your default when the timer expires.')) +
      settingsSection('Camera access', `<dl class="settings-facts"><dt>Current source</dt><dd>${esc(s.camera)}</dd><dt>Camera permission</dt><dd>${permissionLabel(settingsPrefs.permissions.camera)}</dd></dl>` + settingsLink('camera','Recover camera','Check access and available sources','camera-recovery'));
  }
  if (id === 'recording') {
    const d = settingsDraft(id,{seconds:settingsPrefs.seconds,mib:settingsPrefs.mib});
    return settingsDescription('Recording stops when either limit is reached. Photos and video stay local until you choose to send them.') + settingsForm(id,
      `<label class="settings-field">Maximum duration<span class="settings-input-unit"><input name="seconds" type="number" min="5" max="120" step="1" value="${d.seconds}" required><span>seconds</span></span><small>5–120 seconds. Default: 120 seconds.</small></label>
       <label class="settings-field">Maximum file size<span class="settings-input-unit"><input name="mib" type="number" min="5" max="200" step="1" value="${d.mib}" required><span>MB</span></span><small>5–200 MB. Default: 200 MB.</small></label>` +
      settingsInfo('Changing limits applies to the next recording. Finish the current recording before saving.'),s.recording?'Finish recording before saving':'Save limits') + settingsLink('folder','Recording space','Review working space and saved captures','storage');
  }
  if (id === 'permissions') {
    const rows = [['microphone','mic','Microphone','For wake detection, voice questions and narrated video.'],['camera','camera','Camera','For photos, video and VIN scanning.'],['nearby','connection','Nearby devices','For discovery and access to supported Bluetooth adapters.'],['notifications','info','Notifications','For ongoing activity and recording status.']];
    return settingsDescription('Access is requested when a task needs it. You can continue with touch controls when voice access is declined.') + rows.map(([key,glyph,title,sub]) => `<div class="permission-row"><span class="preference-icon">${icon(glyph)}</span><span class="preference-copy"><strong>${title}</strong><small>${sub}</small><span class="permission-state">${permissionLabel(settingsPrefs.permissions[key])}</span></span>${settingButton('Manage','permission:'+key,'text',`aria-label="Manage ${title.toLowerCase()} permission"`)}</div>${settingsUi.permission===key ? `<section class="permission-decision"><h3>${title} access</h3><p>${sub} Android asks you directly; an assistant cannot grant access.</p><div class="task-actions">${settingButton('Allow in preview','permission-set:'+key+':allowed','primary')}${settingButton('Decline','permission-set:'+key+':denied','outline')}${settingButton('Back','permission-close')}</div><p class="settings-hint">Simulated Android consent. No browser permission is requested.</p></section>`:''}`).join('') + settingsInfo('If Android no longer shows a permission prompt, open this app’s permissions in Android Settings. Returning keeps your progress.') + settingButton('Preview Android permission recovery','android-permissions','outline');
  }
  if (id === 'obd') {
    const d = settingsDraft(id,{...settingsPrefs.adapter});
    return settingsDescription('Choose a supported connection. Pairing, connecting and reading the vehicle are separate actions.') + settingsForm(id,
      `<fieldset class="transport-choices"><legend>Connection type</legend>${choice('transport','classic','Bluetooth Classic','SPP adapters, including supported OBDLink models.',d.transport)}${choice('transport','ble','Bluetooth LE','Supported OBDLink CX profile.',d.transport)}${choice('transport','wifi','Wi-Fi','Connect to the adapter’s network, then enter its address.',d.transport)}${choice('transport','usb','USB','Supported FTDI USB adapter.',d.transport)}</fieldset><div id="transport-fields">${transportFields(d)}</div>` +
      settingsInfo('Saving a connection does not read an ECU or send vehicle data.'),'Save adapter') + settingsSection('Connect and check',`<div class="settings-check-row"><span>Device access</span><strong>${permissionLabel(settingsPrefs.permissions.nearby)}</strong></div><div class="task-actions">${settingButton('Manage access','open:permissions','outline')}${settingButton('Pair selected adapter','pair-adapter','outline',!settingsPrefs.adapter.name?'disabled':'')}${settingButton('Test vehicle connection','test-adapter','tonal',!settingsPrefs.adapter.name?'disabled':'')}</div><p class="settings-hint">Android confirms pairing. A saved car is optional. Testing never starts a vehicle read.</p>${settingsUi.checks?`<p class="settings-result" role="status">${esc(settingsUi.checks)}</p>`:''}`);
  }
  if (id === 'connections') {
    return settingsDescription('Check the server, AI assistance and devices separately. An available server does not mean a vehicle is connected.') +
      `<div class="connection-list">${connectionRow('connection','GarageAid server',s.online?'Available':'Unavailable',s.online?'Preconfigured app connection':'Check your network and try again.')}${connectionRow('mic','AI assistance',s.tier!=='paid'?'Not in this plan':s.online?'Available':'Local fallback',s.tier!=='paid'?'Local commands remain available.':s.online?'Gemini · Backend-managed access':'Vosk local commands ready. No offline AI answers.')}${connectionRow('camera','Camera',permissionLabel(settingsPrefs.permissions.camera),settingsPrefs.camera)}${connectionRow('scan','OBD adapter',settingsPrefs.adapter.name?'Saved':'Not configured',settingsPrefs.adapter.name||'No vehicle connection established.')}</div>` +
      settingButton(settingsUi.busy?'Checking…':'Check again','check-connections','primary',settingsUi.busy?'disabled':'') + (settingsUi.checks?`<p class="settings-result" role="status">${esc(settingsUi.checks)}</p>`:'') +
      settingsSection('Need a hand?', settingsLink('camera','Recover camera','Access and available views','camera-recovery') + settingsLink('mic','Check voice','Microphone and local fallback','voice-check') + settingsLink('settings','Server access','Advanced deployment settings','server'));
  }
  if (id === 'storage') {
    return settingsDescription('Keep enough working space for your next capture. Your library remains available without AI.') +
      `<div class="storage-summary"><span>Example phone storage</span><strong>8.4 GB free <small>of 64 GB</small></strong><div class="storage-bar" role="img" aria-label="Example phone storage: 55.6 gigabytes used of 64 gigabytes"><span></span></div><p>Illustrative storage values for this draft.</p></div>` +
      `<dl class="settings-facts"><dt>Video limit</dt><dd>${settingsPrefs.seconds} sec · ${settingsPrefs.mib} MB</dd><dt>Captures in this preview</dt><dd>${s.media.length}</dd><dt>Saved work</dt><dd>Stays local until you send it</dd></dl>` +
      settingsLink('video','Recording limits','Manage maximum duration and file size','recording') +
      `<div class="task-actions">${settingButton('Open saved media','media-library','primary')}${settingButton('Review working files','review-cleanup','outline')}</div>${settingsUi.cleanup?`<section class="permission-decision"><h3>No removable working files</h3><p>This preview has no unfinished capture files. Saved photos, scans and conversations are kept.</p>${settingButton('Done','cleanup-close')}</section>`:''}` + settingsInfo('If a recording cannot finish, keep the working file and use the recovery screen. Never delete saved work to retry a failed upload.');
  }
  if (id === 'advanced') return settingsDescription('Additional controls for speech and managed installations. Most people can leave these as they are.') +
    settingsSection('Speech',settingsLink('mic','Speech recognition',({vosk:'Vosk · Bundled local English',android:'Android · On-device English',openai:'OpenAI · Through the server'})[settingsPrefs.recognition],'recognition')) +
    settingsSection('Deployment',settingsLink('connection','Server access','Use the preconfigured GarageAid service','server') + settingsInfo('Normal installs are ready without entering an address or key. Provider keys stay on the backend.'));
  if (id === 'recognition') {
    const d = settingsDraft(id,{recognition:settingsPrefs.recognition});
    return settingsDescription('These options apply to question transcription in local voice mode. Automatic AI assistance still prefers Gemini and falls back to bundled Vosk for local commands.') + settingsForm(id,
      choice('recognition','vosk','Vosk · Recommended','Bundled English recognition. Audio stays on your phone; questions you send go to the server.',d.recognition) +
      choice('recognition','android','Android on-device','Requires an available English speech model on your phone.',d.recognition) +
      choice('recognition','openai','OpenAI transcription','Paid audio transcription through the server. The API key stays on the backend.',d.recognition) +
      (d.recognition==='android'?`<div class="permission-decision"><h3>English speech model</h3><p>${settingsUi.androidReady?'Example English model ready.':'Check Android speech support before applying this option.'}</p>${settingButton('Check Android English','check-android','outline')}</div>`:''));
  }
  if (id === 'server') {
    const d = settingsDraft(id,{custom:'default',url:''});
    return settingsDescription('GarageAid normally uses its preconfigured server and app access. You do not need an AI key.') + settingsForm(id,
      choice('custom','default','Use preconfigured service','Recommended for normal installations.',d.custom) +
      choice('custom','custom','Custom installation','For installations managed by your server administrator.',d.custom) +
      `<div id="server-fields" ${d.custom!=='custom'?'hidden':''}><label class="settings-field">Server address<input name="url" type="url" value="${esc(d.url)}" placeholder="https://your-server.example" autocomplete="off"></label><label class="settings-field">App access token<input name="token" type="password" placeholder="Enter a token from your administrator" autocomplete="off"><small>Do not enter a real token in this public design draft.</small></label></div>` +
      settingsInfo('A different server can have a separate account and library. Saved work stays with its original account. This draft validates the form without making a connection or storing a token.'),'Save connection');
  }
  if (id === 'voice-check') return settingsDescription('Work through each check without losing your current task.') +
    `<ol class="settings-checklist"><li><strong>Check microphone access</strong><p>${permissionLabel(settingsPrefs.permissions.microphone)}. Android permission is required before listening.</p>${settingButton('Manage microphone','permission-route:microphone','outline')}</li><li><strong>Check speech volume</strong><p>Use your phone’s media volume and check the selected audio output.</p>${settingButton('Preview speech','preview-voice','outline')}</li><li><strong>Try local commands</strong><p>Say “${esc(settingsPrefs.name)}, wake up”, then “open cars”. Bundled Vosk works without AI.</p>${settingButton('Try a sample command','sample-command','primary')}</li></ol>` + settingsInfo('If voice is unavailable, every task still has touch controls. No microphone is activated by this draft.');
  if (id === 'camera-recovery') return settingsDescription('Check access first, then choose an available source. Your photos and drafts stay saved.') +
    `<dl class="settings-facts"><dt>Camera permission</dt><dd>${permissionLabel(settingsPrefs.permissions.camera)}</dd><dt>Default source</dt><dd>${esc(settingsPrefs.camera)}</dd><dt>USB camera</dt><dd>Not connected</dd></dl>` +
    `<div class="task-actions">${settingButton('Manage camera access','permission-route:camera','primary')}${settingButton('Choose default camera','open:camera','outline')}${settingButton('Check available sources','check-cameras','outline')}</div>${settingsUi.checks?`<p class="settings-result" role="status">${esc(settingsUi.checks)}</p>`:''}` +
    settingsInfo('Inspecting another source does not select it. The assistant receives source labels and actual camera support; disconnected cameras are not available views.');
  if (id === 'help') return settingsDescription('A little guidance, whenever you need it.') +
    settingsLink('mic','Check voice','Recover microphone access and local commands','voice-check') + settingsLink('camera','Recover camera','Check permissions and available cameras','camera-recovery') +
    `<button class="preference-row" data-setting-action="guide"><span class="preference-icon">${icon('info')}</span><span class="preference-copy"><strong>Revisit setup guide</strong><small>Understand your helper, camera and access</small></span>${icon('next')}</button>` +
    settingsSection('About GarageAid',`<div class="about-garageaid">${icon('car')}<span><strong>GarageAid</strong><small>Your workshop, within reach.</small></span></div><dl class="settings-facts"><dt>Native app</dt><dd>Android 11 and later</dd><dt>This preview</dt><dd>Interactive settings draft</dd><dt>Data & access</dt><dd>Simulated in this browser</dd></dl>`);
  return settingsDescription('Choose a setting from the list.');
}
function permissionLabel(value) { return ({allowed:'Allowed',denied:'Not allowed','not-requested':'Not requested'})[value] || 'Not requested'; }
function connectionRow(glyph, title, state, detail) {
  return `<div class="connection-row"><span class="preference-icon">${icon(glyph)}</span><span class="preference-copy"><strong>${title}</strong><small>${esc(detail)}</small></span><span class="connection-state">${state}</span></div>`;
}
function transportFields(d) {
  if (d.transport==='wifi') return `<label class="settings-field">Adapter host<input name="host" value="${esc(d.host)}" placeholder="e.g. 192.168.0.10" required></label><label class="settings-field">TCP port<input name="port" type="number" min="1" max="65535" value="${esc(d.port)}" required></label>`;
  if (d.transport==='usb') return `<label class="settings-field">Adapter name<input name="name" value="${esc(d.name)}" placeholder="Name your FTDI adapter" maxlength="64" required></label><label class="settings-field">Baud rate<select name="baud">${['9600','38400','115200'].map(v=>`<option ${d.baud===v?'selected':''}>${v}</option>`).join('')}</select></label><p class="settings-hint">Attach a supported FTDI adapter and approve Android USB access. This preview does not discover hardware.</p>`;
  return `<label class="settings-field">Adapter name<input name="name" value="${esc(d.name)}" placeholder="e.g. My OBDLink ${d.transport==='ble'?'CX':'MX+'}" maxlength="64" required></label><p class="settings-hint">In the native app, choose a discovered ${d.transport==='ble'?'supported OBDLink CX':'Bluetooth Classic SPP'} adapter. Device discovery and Android pairing remain separate.</p>`;
}
function updatePreferenceDraft(form) {
  const id = form.dataset.preference;
  settingsUi.drafts[id] = {...settingsUi.drafts[id],...Object.fromEntries(new FormData(form))};
}
document.addEventListener('input', e => {
  if(e.target.id==='settings-search') {settingsUi.query=e.target.value;document.querySelector('#settings-results').innerHTML=filteredSettings(settingsUi.query);}
  const form=e.target.closest('#preference-form');if(!form)return;
  updatePreferenceDraft(form);
  if(e.target.name==='rate')document.querySelector('#rate-value').textContent=Number(e.target.value).toFixed(1)+'×';
  if(e.target.name==='name')document.querySelector('#wake-phrase').textContent=`“${e.target.value||'Your helper'}, wake up”`;
});
document.addEventListener('change', e => {
  const form=e.target.closest('#preference-form');if(!form)return;updatePreferenceDraft(form);
  if(e.target.name==='transport')document.querySelector('#transport-fields').innerHTML=transportFields(settingsUi.drafts.obd);
  if(e.target.name==='custom')document.querySelector('#server-fields').hidden=e.target.value!=='custom';
  if(e.target.name==='recognition') {
    const selected = e.target.value;
    render();
    document.querySelector(`[name="recognition"][value="${selected}"]`)?.focus({preventScroll:true});
  }
});
document.addEventListener('submit', e => {
  const form=e.target.closest('#preference-form');if(!form)return;
  e.preventDefault();e.stopImmediatePropagation();updatePreferenceDraft(form);
  const id=form.dataset.preference,d=settingsUi.drafts[id];settingsUi.error='';
  if(id==='name') {
    const name=d.name.trim().replace(/\s+/g,' ');
    if(!/^[A-Za-z]{2,}( [A-Za-z]+)?$/.test(name)||name.length>24||/\b(stop|cancel|no|not|if|unless|don't|never|pause|record|delete|send|wake)\b/i.test(name)){settingsUi.error='Use one or two English words, 2–24 letters and spaces, without command or conditional words.';render();return;}
    settingsPrefs.name=name;
  } else if(id==='workspace'){s.view=d.view;persist();document.querySelector('#app-view').value=s.view;}
  else if(id==='appearance'){settingsPrefs.theme=d.theme;settingsPrefs.text=d.text;applySettingsAppearance();}
  else if(id==='voice'){settingsPrefs.voice=d.voice;settingsPrefs.rate=d.rate;}
  else if(id==='camera')settingsPrefs.camera=d.camera;
  else if(id==='recording'){
    if(s.recording){settingsUi.error='Finish and save the current recording, then change these limits.';render();return;}
    settingsPrefs.seconds=d.seconds;settingsPrefs.mib=d.mib;
  } else if(id==='obd'){
    settingsPrefs.adapter={...d,name:d.transport==='wifi'?`${d.host}:${d.port}`:d.name};settingsUi.checks='Adapter details saved in this preview. No hardware connected.';
  } else if(id==='recognition'){
    if(d.recognition==='android'&&!settingsUi.androidReady){settingsUi.error='Check Android English availability before saving.';render();return;}
    settingsPrefs.recognition=d.recognition;
  } else if(id==='server'){
    if(d.custom==='custom'){
      let url;try{url=new URL(d.url)}catch{}
      const privateHost=url&&/^100\.(\d+)\./.exec(url.hostname);
      if(!url||!(url.protocol==='https:'||url.protocol==='http:'&&privateHost&&+privateHost[1]>=64&&+privateHost[1]<=127)||url.username||url.password||url.search||url.hash){settingsUi.error='Enter HTTPS, or a private Tailscale HTTP address (100.64–127.x.x), without passwords, queries or fragments.';render();return;}
      if((d.token||'').trim().length<32){settingsUi.error='An app access token needs at least 32 characters. Use dummy text in this draft.';render();return;}
    }
    delete d.token;
  }
  saveSettingsPrefs();delete settingsUi.drafts[id];settingsUi.error='';render();notify(id==='server'?'Connection form accepted for this preview. No server was changed.':'Settings saved.');
},true);
document.addEventListener('click', async e => {
  const el=e.target.closest('[data-setting-action]');if(!el)return;
  const a=el.dataset.settingAction;
  if(a.startsWith('open:')){openSetting(a.slice(5));return;}
  if(a==='overview'){go('settings');return;}
  if(a==='cancel'){delete settingsUi.drafts[settingsPageId()];settingsUi.error='';back();return;}
  if(a==='clear-search'){settingsUi.query='';render();document.querySelector('#settings-search').focus();return;}
  if(a.startsWith('name:')){const input=document.querySelector('[name="name"]');input.value=a.slice(5);input.dispatchEvent(new Event('input',{bubbles:true}));input.focus();return;}
  if(a.startsWith('permission-route:')){openSetting('permissions');settingsUi.permission=a.slice(17);render();return;}
  if(a.startsWith('permission:')){settingsUi.permission=a.slice(11);render();return;}
  if(a.startsWith('permission-set:')){const [,key,value]=a.split(':');settingsPrefs.permissions[key]=value;saveSettingsPrefs();settingsUi.permission=null;render();notify(value==='allowed'?'Permission allowed in the preview.':'Access declined. Touch controls and saved work remain available.');return;}
  if(a==='permission-close'){settingsUi.permission=null;render();return;}
  if(a==='android-permissions'){notify('Native path: Android Settings → Apps → GarageAid → Permissions. This browser does not change Android access.');return;}
  if(a==='preview-voice'){notify(`Example playback: “Hello, I’m ${settingsPrefs.name}. Ready when you are.” No audio is played in this draft.`);return;}
  if(a==='sample-command'){go('cars');notify('Sample local command opened Cars. No microphone was used.');return;}
  if(a==='check-android'){settingsUi.androidReady=true;render();notify('Example check complete: English speech model ready.');return;}
  if(a==='pair-adapter'){settingsUi.checks='Sample pairing request ready. Android asks for confirmation; pairing does not connect to the vehicle.';render();return;}
  if(a==='test-adapter'){settingsUi.checks='Sample adapter saved. No live ECU connection was tested. Open Diagnostics to review the separate read flow.';render();return;}
  if(a==='check-connections'){
    settingsUi.busy=true;settingsUi.checks='';render();await new Promise(resolve=>setTimeout(resolve,650));settingsUi.busy=false;settingsUi.checks=s.online?'Example check complete. Server and AI available; vehicle connection not tested.':'Example check complete. AI unavailable. Local controls and Vosk commands remain ready.';if(s.page==='settings-connections')render();return;
  }
  if(a==='check-cameras'){settingsUi.checks='Example inventory: rear camera and front camera support photos and video. USB camera not connected. Nothing was selected or opened.';render();return;}
  if(a==='review-cleanup'){settingsUi.cleanup=true;render();return;}
  if(a==='cleanup-close'){settingsUi.cleanup=false;render();return;}
  if(a==='media-library'){s.libraryTab='media';go('library');return;}
  if(a==='guide'){go('guide');return;}
});
