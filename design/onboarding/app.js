'use strict';
const $ = (selector) => document.querySelector(selector);
const icon = (name) => `<svg class="icon" aria-hidden="true"><use href="#i-${name}"/></svg>`;
const escapeHtml = (value) => String(value).replace(/[&<>"']/g, (c) => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const initial = {step:0,name:'Garage Aid',camera:'Rear camera',seconds:120,mib:200,gemini:true,permissions:{microphone:false,camera:false,notifications:false},completed:false};
let state = structuredClone(initial);
try {
  const saved = JSON.parse(localStorage.getItem('garageaid-setup-design-v1') || 'null');
  if (saved && Number.isInteger(saved.step) && saved.step>=0 && saved.step<=5) {
    state = {...initial,...saved,permissions:{...initial.permissions,...saved.permissions}};
    if (!['Garage Aid','Max','Sam','Jack','Bob'].includes(state.name)) state.name=initial.name;
    if (!['Rear camera','Front camera','Choose later'].includes(state.camera)) state.camera=initial.camera;
    if (![60,120,300].includes(state.seconds)) state.seconds=initial.seconds;
    if (![100,200,500].includes(state.mib)) state.mib=initial.mib;
  }
} catch {}
function save(){try{localStorage.setItem('garageaid-setup-design-v1',JSON.stringify(state));}catch{}}
const requestedStep = Number(new URLSearchParams(location.search).get('step'));
if (new URLSearchParams(location.search).has('step') && Number.isInteger(requestedStep) && requestedStep>=0 && requestedStep<=5) state.step=requestedStep;
if (new URLSearchParams(location.search).get('gemini')==='off') state.gemini=false;
const steps = [
  {label:'Meet your guide',title:'Let’s get you ready.',art:'welcome',caption:'Server already set up',copy:'I’m Garage Aid. I’ll help you set things up, explain each choice, and show you how to work hands-free. <strong>Ask me anything along the way.</strong>',suggestions:['What will we set up?','What if I’m offline?'],notes:[['A conversation, from the start','The assistant explains what is about to happen. Questions and touch choices share the same guide.'],['The right defaults, already chosen','Gemini AI is preferred. Vosk takes over recognition when Gemini is unavailable. The server address is already included.']]},
  {label:'Your helper’s name',title:'What should I answer to?',art:'name',caption:'English voice & replies',copy:'Pick a name that feels natural to say in the workshop. It becomes your wake phrase. <strong>You can change it later in Settings.</strong>',suggestions:['Why a wake phrase?','Can I change it later?'],notes:[['A name with a purpose','The name changes the wake phrase and spoken hints. The current language is English.'],['Let people hear the result','A short spoken example makes the setting concrete before they continue.']]},
  {label:'What I can see',title:'Show me your point of view.',art:'camera',caption:'Photos stay on your phone',copy:'Choose one camera for both photos and video. I suggest the rear camera for parts and markings. Taking a photo saves it locally. <strong>Sending it for AI analysis is a separate action.</strong>',suggestions:['Is the camera always on?','Can I use a USB camera?'],notes:[['Make the choice visible','One camera choice controls both photos and video. Rear camera is the suggested default for parts and markings.'],['Capture is separate from sending','The selected camera is used for photos and video. There are no separate photo/video camera settings. No capture begins during setup.']]},
  {label:'Access, explained',title:'You’re in control of access.',art:'permissions',caption:'Only with your permission',copy:'The microphone lets you speak to me. Camera access lets you capture what you’re working on. <strong>I’ll explain each Android prompt before it appears.</strong>',suggestions:['Is my audio always uploaded?','What if I don’t allow access?'],notes:[['A reason before the system prompt','Each permission has a clear purpose. The assistant can explain, but only the user can grant Android access.'],['Denial is a supported path','“Not now” preserves progress. A denied permission explains what remains available and how to enable it later.']]},
  {label:'Recording & privacy',title:'Keep the useful moments.',art:'recording',caption:'Saved locally, sent by you',copy:'Video includes your phone’s microphone audio. I’ll stop a clip when it reaches either limit below. <strong>Nothing is uploaded just because you record it.</strong>',suggestions:['Why these limits?','What happens to my recordings?'],notes:[['Every default is explained','120 seconds and 200 MiB are the existing recording defaults. The guide describes both limits and lets the user change them.'],['No surprise recording or upload','Ready media stays in the local library. Recording, sending and deleting remain distinct, intentional actions.']]},
  {label:'Ready to work',title:'All set. Let’s get to work.',art:'ready',caption:'You can change this later',copy:'Here’s what we chose together. Check it over before you finish. <strong>Your camera and microphone won’t start until you ask.</strong>',suggestions:['How do I wake you up?','What works without Gemini?'],notes:[['Review before completion','The guide shows every setting it established, including automatic voice selection and server access. Individual choices remain editable.'],['The guide does not disappear','The final wake phrase gives a concrete next action. Setup can be revisited, and progress survives a service failure.']]}
];
function artHtml(step){return `<div class="art ${step.art}" role="img" aria-label="${['Workshop voice helper beside a wrench and spark plug','Voice helper and microphone illustrating a spoken name','Phone camera aimed at an engine part','Phone, shield and camera illustrating permissions','Private recording and saved media','Workshop voice helper ready to help'][state.step]}"><span class="art-caption">${icon('check')}${step.caption}</span></div>`;}
function nextButton(label){return `<button class="primary-button" data-action="next">${label}${icon('arrow')}</button>`;}
function bodyHtml(){
  switch(state.step){
    case 0:return `<div class="setting-summary">${icon(state.gemini?'cloud':'phone')}<div><strong>${state.gemini?'Gemini AI, ready to help':'Local voice, ready to help'}</strong><p>${state.gemini?'Gemini handles online voice. Vosk is here if it’s unavailable.':'Gemini isn’t available. Vosk handles speech on your phone; online answers still need a connection.'}</p></div></div><p class="subtext">No server details or AI choices to figure out.</p>`;
    case 1:return `<div class="names" role="group" aria-label="Choose your helper’s name">${['Garage Aid','Max','Sam','Jack','Bob'].map(n=>`<button class="name-choice" data-name="${n}" aria-pressed="${state.name===n}">${n}</button>`).join('')}</div><div class="wake-example"><p><span>Your wake phrase</span>“${state.name}, wake up.”</p><button class="icon-button" data-action="hear-name" aria-label="Hear the wake phrase">${icon('volume')}</button></div>${nextButton(`Use ${state.name}`)}`;
    case 2:return `<div class="choice-list" role="radiogroup" aria-label="Camera source">${[['Rear camera','For parts, markings and the work in front of you'],['Front camera','For showing something facing the screen'],['Choose later','Keep going with text and voice']].map(([name,desc])=>`<button class="choice-row" role="radio" aria-checked="${state.camera===name}" data-camera="${name}"><span class="radio" aria-hidden="true"></span><span><strong>${name}</strong><small>${desc}</small></span>${name==='Rear camera'?'<span class="tag">Suggested</span>':''}</button>`).join('')}</div>${nextButton(state.camera==='Choose later'?'Choose my camera later':`Use ${state.camera.toLowerCase()}`)}`;
    case 3:return `<div class="permission-list">${[['microphone','mic','Microphone','Speak questions and local commands'],['camera','camera','Camera','Capture photos and video when you ask'],['notifications','assistant','Notifications','See when hands-free listening is active']].map(([key,ico,name,desc])=>`<div class="permission-row">${icon(ico)}<div><strong>${name}</strong><small>${desc}</small></div><button class="permission-action ${state.permissions[key]?'granted':''}" data-permission="${key}">${state.permissions[key]?'Allowed':'Allow'}</button></div>`).join('')}</div><p class="permission-note">Wake words and local commands stay on your phone. Gemini receives the question audio you send. You can allow access later in Android settings.</p>${nextButton(Object.values(state.permissions).every(Boolean)?'Continue':'Continue with current access')}<button class="secondary-button" data-action="skip-permissions">Not now</button>`;
    case 4:return `<div class="limits"><div class="limits-row"><span>Maximum clip length</span><div class="limit-buttons" role="group" aria-label="Maximum clip length">${[60,120,300].map(n=>`<button class="limit-choice" data-seconds="${n}" aria-pressed="${n===state.seconds}">${n/60} min</button>`).join('')}</div></div><div class="limits-row"><span>Maximum file size</span><div class="limit-buttons" role="group" aria-label="Maximum file size">${[100,200,500].map(n=>`<button class="limit-choice" data-mib="${n}" aria-pressed="${n===state.mib}">${n}</button>`).join('')}</div></div></div><p class="permission-note">File sizes are in MiB. The first limit reached ends recording. Your saved clips stay in Media until you send or delete them.</p>${nextButton('Keep these limits')}`;
    case 5:return reviewHtml();
  }
}
function reviewHtml(){
  const permissions=Object.entries(state.permissions).filter(([,value])=>value).map(([key])=>key).join(', ')||'Ask when needed';
  return `<div class="review-settings">${[
    ['assistant','Helper name',state.name,1],['volume','Voice',state.gemini?'Gemini AI · Vosk backup':'Vosk · Gemini preferred',null],['camera','Photo & video camera',state.camera,2],['shield','Access',permissions,3],['video','Recording',`${state.seconds/60} min / ${state.mib} MiB`,4],['cloud','Server','Preconfigured',null]
  ].map(([ico,label,value,edit])=>`<div class="review-setting">${icon(ico)}<span>${label}</span><strong>${escapeHtml(value)}</strong>${edit!==null?`<button class="inline-button" data-step="${edit}" aria-label="Edit ${label.toLowerCase()}">Edit</button>`:''}</div>`).join('')}</div><div class="setting-summary">${icon('mic')}<div><strong>“${state.name}, wake up.”</strong><p>Then ask a question, or say “${state.name}, photo.”</p></div></div><button class="primary-button" data-action="finish">${state.completed?'Preview the conversation':'Finish setup'}${icon('check')}</button><p class="subtext">You choose when to start listening.</p>`;
}
function render({keepScroll=false}={}){
  const step=steps[state.step];
  const scroll=$('#app-scroll').scrollTop;
  $('#guide-name').textContent=state.name;
  $('#back').disabled=state.step===0;
  $('#progress-fill').style.width=`${((state.step+1)/steps.length)*100}%`;
  $('#gemini-available').checked=state.gemini;
  $('#scenario-status').textContent=state.gemini?'Gemini AI is ready. Vosk stands by.':'Vosk is active. Progress is preserved.';
  const voice=$('#voice-state');
  voice.classList.toggle('fallback',!state.gemini);
  voice.innerHTML=`<span class="status-dot" aria-hidden="true"></span>${state.gemini?'<strong>Gemini AI</strong><span>· Vosk on standby</span>':'<strong>Using Vosk on your phone</strong><span>· Gemini unavailable</span>'}`;
  $('#step-navigation').innerHTML=steps.map((s,i)=>`<button class="step-link ${i<state.step?'done':''}" data-step="${i}"${i===state.step?' aria-current="step"':''}><span class="step-number">${i<state.step?icon('check'):i+1}</span>${s.label}</button>`).join('');
  $('#step-content').innerHTML=`${artHtml(step)}<p class="step-counter">${state.step+1} of ${steps.length}</p><h2 class="step-title">${step.title}</h2><p class="assistant-copy">${step.copy}</p>${bodyHtml()}`;
  if(!keepScroll){$('#step-content').classList.remove('step-enter');requestAnimationFrame(()=>$('#step-content').classList.add('step-enter'));$('#chat-history').replaceChildren();$('#app-scroll').scrollTop=0;}else{$('#app-scroll').scrollTop=scroll;}
  $('#welcome-action').innerHTML=state.step===0?nextButton('Let’s set up'):'';
  $('#question-suggestions').innerHTML=step.suggestions.map(s=>`<button class="question-chip" data-question="${s}">${s}</button>`).join('');
  $('#step-notes').innerHTML=step.notes.map(([title,copy])=>`<section class="note-detail"><h3>${title}</h3><p>${copy}</p></section>`).join('');
  save();
}
function go(step){if('speechSynthesis'in window) speechSynthesis.cancel();state.step=Math.max(0,Math.min(5,step));render();}
function say(text){
  if(!('speechSynthesis'in window)){addAnswer('Spoken preview isn’t available in this browser. Every explanation is also shown as text.');return;}
  speechSynthesis.cancel();const utterance=new SpeechSynthesisUtterance(text);utterance.lang='en-US';utterance.rate=.96;speechSynthesis.speak(utterance);
}
function addAnswer(text){
  const element=document.createElement('div');element.className='chat-answer';
  element.innerHTML=`<small>${icon('assistant')}${state.name}${state.gemini?'':' · local guide'}</small><span></span>`;
  element.querySelector('span').textContent=text;$('#chat-history').append(element);$('#app-scroll').scrollTo({top:$('#app-scroll').scrollHeight,behavior:matchMedia('(prefers-reduced-motion: reduce)').matches?'instant':'smooth'});
}
function answerQuestion(input){
  const question=input.trim();if(!question)return;
  const bubble=document.createElement('div');bubble.className='chat-question';bubble.textContent=question;$('#chat-history').append(bubble);
  $('#question').value='';
  const q=question.toLowerCase();let answer;
  const requestedName=['Garage Aid','Max','Sam','Jack','Bob'].find(n=>new RegExp(`\\b${n.toLowerCase()}\\b`).test(q));
  if(/\b(call|name|use)\b/.test(q)&&requestedName){
    showDialog('Use this helper name?',`I’ll use ${requestedName} in your wake phrase and voice hints. You can change it later in Settings.`,()=>{state.name=requestedName;render({keepScroll:true});addAnswer(`Done. Your wake phrase will be “${state.name}, wake up.”`);},'Use '+requestedName,'Keep current name');return;
  }
  if(/offline|without gemini|unavailable|fallback|vosk/.test(q)) answer='If Gemini isn’t available, I switch speech recognition to Vosk on your phone. Wake words and local capture controls keep working. AI answers still need an available backend and an internet connection. I keep your choices and never repeat an action just because the voice service changed.';
  else if(/usb|external/.test(q))answer='You can connect a supported UVC USB camera and select it later in Devices. One camera selection applies to both photos and video. This design preview shows example phone cameras only; it hasn’t scanned your hardware.';
  else if(/upload|audio|listen|always on|privacy|recordings|saved/.test(q))answer='Wake recognition and local commands run on your phone. Gemini receives the completed question audio you send. Photos and videos are saved locally; sending them for analysis is a separate action. Setup itself starts no camera or microphone.';
  else if(/change|later|back/.test(q))answer='Yes. Use Back to change a choice now, or open Settings after setup. Your helper name, shared camera, access and recording limits remain editable. Changing a voice provider will stay out of the initial setup questions.';
  else if(/allow|permission|deny|access/.test(q))answer='Microphone access lets you speak and record narration. Camera access lets you take photos and video when you ask. Notifications show the listening service. You can choose Not now, keep using text, and enable access later in Android settings.';
  else if(/limits|size|minutes|long|stop/.test(q))answer='The default limits are 2 minutes and 200 MiB per video. Recording stops when either one is reached, so clips stay manageable. You can choose different limits here. Finished clips remain in Media; reaching a limit does not upload or delete them.';
  else if(/wake|phrase|start/.test(q))answer=`After setup, start hands-free listening when you’re ready. Say “${state.name}, wake up.” Then ask a question. Say “${state.name}, sleep” to return to wake-only listening. You can always use the on-screen controls instead.`;
  else if(/set up|setup|what will/.test(q))answer='We’ll choose what to call me, which camera to use, what access you want to allow, and your recording limits. I’ll explain each setting and show a review before you finish. Gemini and the server connection are already selected for you.';
  else if(/gemini|provider|cost|paid/.test(q))answer='Gemini is the preferred online voice service, selected automatically. It uses the configured service account. If it isn’t available, Vosk handles recognition locally. You don’t need to pick a provider or enter an AI key in setup.';
  else if(/why|need|explain/.test(q))answer=[
    'I’m guiding you through the few choices that affect everyday use: my name, what I can see, access and recording limits. You can ask why before making each choice. Gemini and server access are already configured.',
    `The helper name is how you deliberately wake me up in a busy workshop. With ${state.name} selected, say “${state.name}, wake up.” It also updates the hints you see on screen.`,
    'The camera source decides where a photo or video comes from when you ask for one. The rear camera is suggested for parts and markings. It stays closed during setup; choosing it does not send images.',
    'Android permissions let you control what I can access. I explain each permission before its system prompt, and you can decline without losing setup progress.',
    'Clip length and file size limits prevent unexpectedly long recordings. Either limit stops the clip; finished files stay locally available until you choose what to do with them.',
    'The review lets you check what will be applied. Finishing setup does not start listening, capture or upload. Your wake phrase shows you the next step when you decide to begin.'
  ][state.step];
  else answer='This draft uses scripted replies rather than a live AI. Try asking about this step, privacy, permissions, a helper name, recording limits, or what happens without Gemini. The native design calls for a real assistant with the same safe, explain-before-applying behavior.';
  addAnswer(answer);
}
function showDialog(title,copy,accept,acceptLabel='Allow in preview',declineLabel='Not now'){
  document.querySelector('dialog')?.remove();const dialog=document.createElement('dialog');
  dialog.innerHTML=`${icon('shield')}<p class="dialog-label">Simulated system prompt · design preview</p><h2>${escapeHtml(title)}</h2><p>${escapeHtml(copy)}</p><div class="dialog-actions"><button class="primary-button" id="dialog-accept">${escapeHtml(acceptLabel)}</button><button class="text-button" id="dialog-decline">${escapeHtml(declineLabel)}</button></div>`;
  document.body.append(dialog);dialog.showModal();
  dialog.querySelector('#dialog-accept').onclick=()=>{dialog.close();dialog.remove();accept();};
  dialog.querySelector('#dialog-decline').onclick=()=>{dialog.close();dialog.remove();addAnswer('That’s fine. I’ve kept your choices. You can allow access or change this setting later.');};
  dialog.addEventListener('close',()=>dialog.remove());
}
document.addEventListener('click',(event)=>{
  const button=event.target.closest('button');if(!button||button.disabled)return;
  if(button.classList.contains('restart')){if('speechSynthesis'in window)speechSynthesis.cancel();state=structuredClone(initial);render();return;}
  if(button.dataset.step!==undefined){go(Number(button.dataset.step));return;}
  if(button.dataset.name){state.name=button.dataset.name;render({keepScroll:true});return;}
  if(button.dataset.camera){state.camera=button.dataset.camera;render({keepScroll:true});return;}
  if(button.dataset.seconds){state.seconds=Number(button.dataset.seconds);render({keepScroll:true});return;}
  if(button.dataset.mib){state.mib=Number(button.dataset.mib);render({keepScroll:true});return;}
  if(button.dataset.question){answerQuestion(button.dataset.question);return;}
  if(button.dataset.permission){const key=button.dataset.permission;if(state.permissions[key]){addAnswer('This permission is already allowed in the preview. On Android, you can change access in the app’s system settings.');return;}
    const reasons={microphone:['Allow microphone access?','Your microphone lets you speak to GarageAid and record video narration. Setup will not start listening.'],camera:['Allow camera access?','Your camera captures a photo or video only when you ask. Setup will not open the camera.'],notifications:['Allow notifications?','GarageAid shows when its hands-free listening service is active.']};
    showDialog(...reasons[key],()=>{state.permissions[key]=true;render({keepScroll:true});});return;
  }
  if(button.dataset.action==='next'){go(state.step+1);return;}
  if(button.dataset.action==='skip-permissions'){go(4);return;}
  if(button.dataset.action==='hear-name'){say(`${state.name}, wake up.`);return;}
  if(button.dataset.action==='finish'){
    state.completed=true;save();showDialog('Ready when you are.',`Your guide is complete. In the app, you’ll start listening when you’re ready, then say “${state.name}, wake up.” This is the end of the browser design preview. No settings were applied to a phone.`,()=>{render();addAnswer(`You’re ready. Start listening when you want to talk, then say “${state.name}, wake up.” You can come back to this guide any time.`);},'Back to my setup','Close');return;
  }
});
$('#back').onclick=()=>go(state.step-1);
$('#read-step').onclick=()=>{const article=$('#step-content').cloneNode(true);article.querySelectorAll('button,.art').forEach(n=>n.remove());say(article.textContent);};
$('#gemini-available').onchange=(event)=>{state.gemini=event.target.checked;render({keepScroll:true});addAnswer(state.gemini?'Gemini is available again. I’ll use it for the next question. Your setup choices are unchanged.':'Gemini isn’t available, so Vosk will handle speech on your phone. I can still walk you through these steps. Your choices are safe; AI answers need an available online service.');};
$('#chat-form').onsubmit=(event)=>{event.preventDefault();answerQuestion($('#question').value);};
$('#example-question').onclick=()=>answerQuestion('Why do you need this?');
render();
