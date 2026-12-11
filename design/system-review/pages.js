'use strict';
// Review content. All names, files, readings and workshop records are illustrative.
const pages=[];
const src=file=>'android/app/src/main/java/com/bluegrain/garageaid/'+file+'.kt';
const r=(icon,title,detail,to)=>({icon,title,detail,to});
const f=(label,value='',type='text',extra={})=>({label,value,type,...extra});
function page(id,group,title,purpose,before,after,move,spec={}){
  pages.push({id,group,title,purpose,before,after,move,source:src(spec.file||'MainActivity'),...spec});
}
const main='MainActivity', settings='SettingsUi', bench='WorkbenchUi';
const carRows=[r('car','Mitsubishi Montero','2002 · In use','car-editor'),r('car','Toyota Camry','2020 · VIN 4T1B11HK0LU000001','car-editor'),r('car','Mercedes-Benz Sprinter','2024 · Long wheelbase','car-editor')];
page('home','Start','GarageAid','Choose the next task.',
  'The native home is a simple list of task destinations. The older browser home also contains recent work and assistant promotion.',
  'Keep the native task index. Give every destination the Settings row anatomy: one icon, title, short summary and chevron.',
  'Recent records belong in Worklog or Library. The existing microphone remains in the top bar; no assistant promotion in the body.',
  {file:bench,kind:'rows',rows:[r('clients','Clients','Contact information and linked cars','clients'),r('car','Cars','Choose optional car context','cars'),r('scan','Diagnostics','Connect, read and review','diagnostics'),r('camera','Capture media','Photos and narrated video','capture'),r('clipboard','Worklog','Jobs and maintenance records','worklog'),r('folder','Library','Saved scans, files and conversations','library')],oldActions:[]});
page('app-view','Start','App view','Choose Personal or Workshop.',
  'The chooser explains both views and uses text actions. The settings editor adds Save changes and Cancel.',
  'Use the same full-width choice rows as Camera. One explicit icon confirms the selected view; both views keep existing data.',
  'AI access stays separate. Personal hides client navigation and calls Worklog “Maintenance history”.',
  {file:bench,capture:'app-view',kind:'choices',choices:[['Personal','Your cars, diagnostics and maintenance history.'],['Workshop','Clients, linked cars, jobs and a detailed worklog.']],selected:'Workshop',save:'Save app view',oldActions:['Personal','Workshop','Save changes','Cancel']});
const setupBase={file:'SetupGuide',kind:'guide'};
page('setup-welcome','Onboarding','Meet your helper','Understand what setup will establish.',
  'An illustrated assistant-led six-step guide explains automatic voice, asks contextual questions and retains progress.',
  'Keep the guide and imagery. Use the same standard icon actions as the rest of the app, with a visible sentence explaining the next action.',
  'No provider selection, account credentials or advanced OBD setup. Finishing setup never starts listening or capture.',
  {...setupBase,step:1,art:0,body:'I’ll help you choose a name, set one camera for photos and video, and review access and recording limits. Your choices stay here if you need to stop.',info:'Gemini is preferred automatically. If unavailable, Vosk keeps local commands available. It cannot answer AI questions offline.',next:'setup-name',oldActions:['Begin setup']});
page('setup-name','Onboarding','Name your helper','Choose the name used in the wake phrase.',
  'The guide starts with an empty field, offers optional short English names and explains recognition limits.',
  'Keep an empty first-run field and optional suggestions in a select. Show the wake phrase as readable content; the next icon explicitly accepts the name.',
  'Speech-engine configuration stays in Advanced. No automatic acceptance of an assistant suggestion.',
  {...setupBase,step:2,art:1,body:'A short English name is easier to call across the workshop. One or two syllables usually work best.',fields:[f('Helper name','','text',{required:true,maxlength:24,placeholder:'Enter a name'}),f('Optional suggestion','','select',{options:['Choose a suggestion','Bob','Sam','Max','Jack']})],info:'Use 2–24 English letters and spaces, one or two words. Avoid command words such as stop or cancel. Unusual names may need the on-screen Talk control.',next:'setup-camera',oldActions:['Bob','Sam','Max','Jack','Continue','Back']});
page('setup-camera','Onboarding','Choose your camera','Choose one default for photos and video.',
  'The illustrated camera step explains a shared photo/video source and preserves the draft until the final review.',
  'Use the same 80dp camera-choice rows as the regular Camera page. Identify connection, permission and capture support honestly.',
  'No separate photo/video pickers. A disconnected USB camera stays unavailable rather than appearing usable.',
  {...setupBase,step:3,art:2,body:'Choose the view you want to use most often. This single default is shared by photos and video.',choices:[['Rear camera','Phone · Photos and video · Access needed'],['Front camera','Phone · Photos and video · Access needed'],['USB camera','Not connected',true]],selected:'Rear camera',next:'setup-access',oldActions:['Continue','Back']});
page('setup-access','Onboarding','Review microphone access','Decide whether to allow voice input.',
  'The guide explains microphone use, has Allow and Continue without microphone actions, and links to local Android recovery.',
  'Keep purpose and consent text visible. One stateful microphone-access icon shows access status and opens simulated Android settings or consent; the next icon can continue without granting access.',
  'Camera and nearby-device access are requested in context when their task needs them. AI explanations never grant Android access.',
  {...setupBase,step:4,art:3,body:'Microphone access lets you use the wake phrase, ask voice questions and narrate video. Touch controls work without it.',info:'You can continue without microphone access and change this later in Android settings.',grant:true,accessKey:'Microphone',next:'setup-limits',oldActions:['Allow microphone','Continue without microphone','Open Android settings','Back']});
page('setup-limits','Onboarding','Set recording limits','Understand and set recording boundaries.',
  'The guide explains recording storage and limits before they are established.',
  'Use the same labeled fields and units as Recording limits. Explain which boundary stops a recording and that captured media remains local.',
  'Storage management belongs in Recording space. Sending remains a separate, reviewed action.',
  {...setupBase,step:5,art:4,body:'A recording stops when it reaches either limit. Your photos and videos stay on this phone until you choose to send them.',fields:[f('Maximum duration · seconds','120','number',{min:5,max:120}),f('Maximum file size · MB','200','number',{min:5,max:200})],next:'setup-review',oldActions:['Continue','Back']});
page('setup-review','Onboarding','Review setup','Review choices before applying them.',
  'A final summary includes microphone status and lets the user revisit choices before completing setup.',
  'Show the same key/value summary used for reviewed changes elsewhere. The check icon applies choices; every summary row links back to its own step.',
  'No recording, microphone start or camera start on completion. Fallback retains the same step and accepted choices.',
  {...setupBase,step:6,art:5,body:'Review what we’ve chosen. Finishing saves these settings; it does not start listening or open the camera.',rows:[r('mic','Helper name','Your chosen name','setup-name'),r('camera','Shared camera','Rear camera · Photos and video','setup-camera'),r('shield','Microphone','Not granted · Touch controls available','setup-access'),r('video','Recording limits','120 seconds · 200 MB','setup-limits')],info:'Voice: Gemini first, automatic Vosk fallback. Server access is built in; AI keys stay on the backend.',next:'home',oldActions:['Finish setup','Back']});

page('cars','Cars','Cars','Choose optional car context for new work.',
  'Current native Cars uses fixed active-first records, full VINs and separate edit, files and knowledge icons. Add car is still a text action.',
  'Keep the fixed records and selection behavior. Standardize all action targets to 48dp. Put add and sync below the preserved top bar.',
  'No expandable management panel or No car row. Tap the selected identity to clear it. Saved evidence retains its original car.',
  {file:'VehiclesScreen',kind:'cars',rows:carRows,oldActions:['Add car','Sync cars'],actions:[['plus','Add car','car-editor','primary'],['sync','Review car sync','sync-review']]});
page('car-editor','Cars','Car details','Create or edit one car profile.',
  'Make, model, year, VIN and notes share an editor with scan/image tools and a bottom text Save car / Cancel row.',
  'Use standard 56dp fields, a predictable field order and a bottom pair of 48dp cancel/save icons. VIN scanning has its own screen and returns a reviewed value.',
  'Client assignment remains optional in Workshop. No diagnostics, knowledge downloads or file browsing inside this form.',
  {file:'VehiclesScreen',kind:'form',fields:[f('Make','Mitsubishi','text',{required:true}),f('Model','Montero','text',{required:true}),f('Year','2002','number',{required:true,min:1886,max:2099}),f('VIN · optional','','text',{maxlength:17}),f('Notes · optional','','textarea'),f('Client · optional','Maya Rivera','select',{options:['No client assigned','Maya Rivera','Daniel Ortiz']})],save:'Save car',actions:[['scan','Scan VIN','vin-scan'],['image','Read VIN from a photo','vin-image']],info:'Make, model and year are required. Review any recognized VIN before accepting it.',oldActions:['Scan VIN','Choose photo','Save car','Cancel']});
page('vin-scan','Cars','Scan VIN','Read a VIN with the shared camera.',
  'An explicit Scan tap starts the current shared camera, with Android permission when needed. Recognition returns an editable review.',
  'Keep a dedicated scanner viewport with one capture action and a source label. Returning to manual entry releases acquisition.',
  'Camera settings and permission recovery appear only when needed. No photo/video camera split.',
  {file:'VinEntryScreen',kind:'scan',next:'vin-review',oldActions:['Stop scanner','Enter manually']});
page('vin-image','Cars','VIN from photo','Choose an existing image for VIN recognition.',
  'Choose photo opens the Android image picker and recognizes a candidate for review.',
  'Keep the system picker as an external native surface. The app page explains the choice and exposes one image icon; the browser uses a synthetic sample.',
  'Do not restyle Android’s picker or imply that a selected image is already a verified vehicle identity.',
  {file:'VinEntryScreen',kind:'external',body:'Choose an existing image containing the VIN. Recognition produces a draft for you to review.',actions:[['image','Choose a sample VIN image','vin-review','primary']],oldActions:['Choose photo']});
page('vin-review','Cars','Review VIN','Check the recognized VIN before using it.',
  'The recognized candidate is editable; accepting it explicitly replaces the draft VIN. Retry and manual entry remain available.',
  'Show one large editable field with its source directly underneath. Accept and retry use the shared icon controls.',
  'Accepting updates the unsaved car draft, not the saved car. A VIN does not verify the car.',
  {file:'VinEntryScreen',kind:'form',fields:[f('Recognized VIN','4T1B11HK0LU000001','text',{required:true,maxlength:17})],save:'Use VIN in car draft',returnTo:'car-editor',info:'Source: sample phone image. Check all 17 characters. I, O and Q are not used. This does not verify the car.',actions:[['scan','Scan again','vin-scan']],oldActions:['Use VIN','Scan again','Enter manually']});
page('car-files','Cars','Car files','Browse files belonging to this car.',
  'Car files has an identity heading, Add files / Browse files buttons and per-file note editing.',
  'Use standard file rows and two icon actions for adding and opening the Android folder. Notes open a focused editor.',
  'Folder organization remains in Android Files. Opening or adding a local file does not upload it.',
  {file:'CarFilesScreen',kind:'rows',context:'Mitsubishi Montero · 2002',rows:[r('file','Inspection notes.pdf','Document · Saved on this phone','media-detail'),r('image','Intake hose.jpg','Photo · Check crack near clamp','file-note'),r('video','Cold start.mp4','Video · 00:32','media-detail')],actions:[['plus','Add a sample car file','@add-file','primary'],['folder','Open car folder','@android-files']],oldActions:['Add files','Browse files']});
page('file-note','Cars','File note','Edit the note for one car file.',
  'A per-file note editor is opened from a car file row.',
  'Use one clearly identified file and one textarea. Save and cancel match every other editor.',
  'No renaming, moving or uploading in this editor. Stable file identity continues to retain notes after a rename.',
  {file:'CarFilesScreen',kind:'form',context:'Intake hose.jpg',fields:[f('Note · optional','Check crack near clamp','textarea')],save:'Save file note',returnTo:'car-files',oldActions:['Save note','Cancel']});
page('knowledge','Cars','Car knowledge','Manage this car’s offline knowledge package.',
  'A separate native page exposes actual package state, explicit download, cancellation and issue reporting.',
  'Use a compact car identity, a clear installed/download state and a consistent download control. Progress stays on this task page.',
  'Report a package issue on its own editor. Navigating away does not cancel an explicitly started download.',
  {file:'CarKnowledgeUi',kind:'knowledge',context:'Mitsubishi Montero · 2002',oldActions:['Download','Cancel download','Report a package issue']});
page('knowledge-issue','Cars','Package issue','Describe a problem with the knowledge package.',
  'The existing package issue flow prepares a draft and requires a review before submitting it.',
  'Use the shared form and a separate submission review. Keep car and package identity read-only.',
  'No automatic upload or publication when the editor opens or AI suggests text.',
  {file:'CarKnowledgeUi',kind:'form',context:'Montero · Installed knowledge package',fields:[f('Summary','','text',{required:true}),f('What is wrong?','','textarea',{required:true})],save:'Review package issue',returnTo:'issue-review',oldActions:['Review issue','Cancel']});
page('issue-review','Cars','Review package issue','Approve the exact package issue being sent.',
  'A reviewed issue is submitted only after local confirmation.',
  'Show the exact prepared summary and details with destination before an icon confirms the send.',
  'Editing returns to the retained issue draft. This preview simulates submission only.',
  {file:'CarKnowledgeUi',kind:'review',facts:[['Car','Mitsubishi Montero · 2002'],['Destination','GarageAid package issue service']],info:'Your prepared summary and description will be shown here. Nothing is sent by this browser preview.',save:'Submit sample package issue',returnTo:'knowledge',oldActions:['Submit issue','Edit','Cancel']});
page('sync-review','Cars','Sync cars','Review the scope of a car sync.',
  'Native Cars asks for confirmation before sending saved details, VINs and notes to the account and retrieving its cars.',
  'Keep a focused review, readable data scope and explicit sync/cancel icons. Show the result without discarding local edits.',
  'No sync on selection, navigation or page load. Failure keeps local car details and drafts.',
  {file:'VehiclesScreen',kind:'review',facts:[['Send','Saved car details, VINs and notes'],['Retrieve','Cars from your GarageAid account']],info:'Local edits are kept if sync fails. This is a simulated review; it does not access an account.',save:'Confirm sample car sync',returnTo:'cars',oldActions:['Sync cars','Cancel']});

page('clients','Workshop','Clients','Find a workshop client.',
  'Native Clients places Add client above a search field and uses simple name/phone/car-count rows.',
  'Use the same list/search rhythm as Settings, with one add icon and compact client records.',
  'Creating a job belongs in Worklog. Client editing opens its own form.',
  {file:bench,kind:'rows',search:'Search clients',rows:[r('clients','Maya Rivera','2 cars · +1 555 0101','client'),r('clients','Daniel Ortiz','1 car · +1 555 0102','client')],actions:[['plus','Add client','client-editor','primary']],oldActions:['Add client']});
page('client','Workshop','Client','Review this client’s contact information.',
  'The native client page mixes contact details, Edit client, New job, linked car management and a complete work history.',
  'Keep the contact record, notes and edit icon. Give linked cars and work history their own destinations instead of embedding their full workflows.',
  'New job moves to Worklog. Add/link car moves to the client’s Cars page. Existing associations are preserved.',
  {file:bench,kind:'rows',context:'Maya Rivera',facts:[['Phone','+1 555 0101'],['Email','maya@example.com'],['Notes','Call before additional work.']],rows:[r('car','Linked cars','2 cars','client-cars'),r('clipboard','Client work history','Jobs and completed work','client-history')],actions:[['edit','Edit client details','client-editor']],oldActions:['Edit client','New job','Add or link a car']});
page('client-editor','Workshop','Client details','Create or edit one client.',
  'A standard workshop form has name, phone, email and notes, with a text Save client action.',
  'Use the same fields and bottom icon actions as Car details. Only the client name is required.',
  'Car linking and job creation stay out of this contact form. A failed save retains the draft.',
  {file:bench,kind:'form',fields:[f('Name','Maya Rivera','text',{required:true}),f('Phone · optional','+1 555 0101','tel'),f('Email · optional','maya@example.com','email'),f('Notes · optional','Call before additional work.','textarea')],save:'Save client',returnTo:'client',oldActions:['Save client']});
page('client-cars','Workshop','Client cars','Review and assign this client’s cars.',
  'Linked cars and Add or link a car currently live within Client details.',
  'Move the existing association task here. Reuse Cars records and the standard add/link icon.',
  'This is a new focused destination. Editing contact details and creating jobs stay elsewhere.',
  {file:bench,newPage:true,kind:'rows',context:'Maya Rivera',rows:[r('car','Mitsubishi Montero','2002 · Linked to Maya Rivera','cars'),r('car','Toyota Camry','2020 · Linked to Maya Rivera','cars')],actions:[['plus','Add or link a car','car-editor','primary']],oldActions:['Add or link a car']});
page('client-history','Workshop','Client work history','Find this client’s recorded work.',
  'The client page currently renders the client’s entire job history below its contacts and cars.',
  'Use the same job rows and status filter as Worklog, scoped to this client.',
  'Contact editing and car assignment return to their own pages. Opening a record never changes its status.',
  {file:bench,newPage:true,kind:'rows',context:'Maya Rivera',filter:true,rows:[r('clipboard','Investigate lean code','Open · Montero · Dec 10','job'),r('clipboard','Replace front brake pads','Completed · Camry · Dec 8','job')],oldActions:['New job']});
page('worklog','Workshop','Worklog','Find or create a work record.',
  'Native Worklog has a text New job button, a status choice and a list of jobs. Personal uses the same data as Maintenance history.',
  'Use one add icon, one labeled status filter and the same record-row anatomy as Cars and Clients.',
  'Work entry composition and job status changes stay in their own task pages. Personal retains the Maintenance history title.',
  {file:bench,kind:'rows',filter:true,rows:[r('clipboard','Investigate lean code','Open · Montero · Maya Rivera','job'),r('clipboard','Replace front brake pads','Completed · Camry · Maya Rivera','job')],actions:[['plus','Create work record','job-editor','primary']],oldActions:['New job']});
page('job','Workshop','Job','Review the findings and work recorded for one job.',
  'The current job screen combines details, Edit details, Add work entry, the work-entry list and a button for every other status.',
  'Keep the concern, linked car/client and chronological work entries. Use consistent edit and add-entry icons, plus one status destination.',
  'Status selection moves to Job status. Editing identity and notes moves to Job details. No row of competing status buttons.',
  {file:bench,kind:'job',actions:[['edit','Edit job details','job-editor'],['plus','Add work entry','work-entry','primary']],oldActions:['Edit details','Add work entry','Mark completed','On hold']});
page('job-editor','Workshop','Job details','Create or edit one work record.',
  'A workshop form combines title, notes, optional client/car and status, ending in Save job.',
  'Reuse the Car details form rhythm. Keep optional assignments visible and label each choice; the save control is the same everywhere.',
  'Recording actual work remains in Work entry. Existing entry history is retained when details change.',
  {file:bench,kind:'form',fields:[f('Title / concern','Investigate lean code','text',{required:true}),f('Client · optional','Maya Rivera','select',{options:['No client assigned','Maya Rivera','Daniel Ortiz']}),f('Car · optional','Mitsubishi Montero','select',{options:['No car assigned','Mitsubishi Montero','Toyota Camry']}),f('Status','Open','select',{options:['Open','In progress','On hold','Completed']}),f('Notes · optional','Intermittent warning light at idle.','textarea')],save:'Save job details',returnTo:'job',oldActions:['Save job']});
page('job-status','Workshop','Job status','Change the status of this job.',
  'Every alternative job status currently appears as its own text button below the entry history.',
  'Use one standard choice list and a single confirm icon. The current state is readable and selected.',
  'This is a new focused destination. Viewing the choices does not change the job.',
  {file:bench,newPage:true,kind:'choices',context:'Investigate lean code',choices:[['Open','Work has not started.'],['In progress','Work is under way.'],['On hold','Waiting before continuing.'],['Completed','Recorded work is finished.']],selected:'Open',save:'Save job status',returnTo:'job',oldActions:['In progress','On hold','Mark completed']});
page('work-entry','Workshop','Work entry','Record one finding or piece of completed work.',
  'The work-entry form has type, description and optional hours followed by Save entry.',
  'Use the shared full-page editor with type as a labeled select, description as a textarea and hours with an explicit unit.',
  'No job-status changes or client editing here. Draft and validation failures preserve what was typed.',
  {file:bench,kind:'form',context:'Investigate lean code · Montero',fields:[f('Entry type','Inspection','select',{options:['Inspection','Work','Part','Note']}),f('What happened?','','textarea',{required:true}),f('Time spent · hours, optional','','number',{min:0,max:999,step:'0.25'})],save:'Save work entry',returnTo:'job',oldActions:['Save entry']});

page('diagnostics','Diagnostics','Diagnostics','Choose the diagnostic task.',
  'Diagnostics mixes a car recommendation, Read and monitor, Saved readings and Adapter and vehicle setup.',
  'Keep a compact optional-car context and three standard destination rows: connection, metrics and saved evidence.',
  'No acquisition on navigation. Pairing, connection tests and vehicle reads remain separate explicit actions.',
  {file:'DiagnosticsWorkspace',kind:'rows',rows:[r('car','Car context','Montero · Optional for new readings','cars'),r('connection','Adapter connection','Configure and check the adapter','adapter'),r('activity','Live metrics','Choose signals and explicitly start recording','metrics'),r('folder','Saved readings','Inspect retained ECU evidence','saved-scans')],oldActions:['Change car for next session','Read and monitor']});
page('adapter','Diagnostics','Adapter connection','Review the configured OBD connection.',
  'OBD settings combines adapter configuration, car setup, connection testing, snapshots, monitoring and guided help.',
  'Keep the adapter identity and connection state, with separate setup and test actions. Saved-car identity remains optional context.',
  'Metric recording moves to Live metrics; evidence reads move to Read plan. No pairing or acquisition simply by opening this page.',
  {file:'ObdSettings',capture:'obd-connection',kind:'rows',facts:[['Adapter','OBDLink CX'],['Transport','Bluetooth LE'],['State','Not tested']],rows:[r('settings','Configure adapter','Guided local setup','dongle-type'),r('connection','Test connection','Explicit check; no diagnostic read','connection-test'),r('scan','Read plan','Review before reading the ECU','read-plan')],oldActions:['Connect OBD dongle','Test connection','Read snapshot','Start monitoring']});
const dongleBase={file:'ObdDongleSetup',kind:'dongle'};
page('dongle-type','Adapter guide','Adapter type','Choose the adapter transport you actually have.',
  'The native illustrated guide lists supported transport profiles and adapts later steps to the selected transport.',
  'Reuse camera-style choice rows. Continue routes through the selected Bluetooth, Wi-Fi or USB branch.',
  'Do not present arbitrary BLE or unsupported adapters as working. No pairing or reads during transport selection.',
  {...dongleBase,step:1,choices:[['Bluetooth Classic','Supported SPP adapter'],['Bluetooth LE','OBDLink CX profile'],['Wi-Fi','TCP adapter on its own network'],['USB','FTDI serial adapter']],selected:'Bluetooth LE',next:'dongle-physical',oldActions:['Continue','Help']});
page('dongle-physical','Adapter guide','Plug in the adapter','Confirm the adapter is physically connected.',
  'The guide explains plugging the adapter into the vehicle diagnostic port, with a local Adapter is plugged in confirmation.',
  'Keep the connection diagram and a concise physical instruction. The standard check action confirms this one step.',
  'This does not confirm pairing, power, vehicle protocol or a successful ECU read.',
  {...dongleBase,step:2,body:'Plug the adapter into the car’s diagnostic port. Follow the adapter instructions for ignition and power. Continue when it is physically connected.',diagram:true,next:'dongle-access',oldActions:['Adapter is plugged in','Help']});
page('dongle-access','Adapter guide','Nearby device access','Review access needed to discover this adapter.',
  'The guide requests the Android permissions required for the selected Bluetooth transport.',
  'Explain the reason and current permission state before the single stateful access icon opens simulated Android settings or consent.',
  'Android owns permission consent. Denial keeps this guide and its draft usable.',
  {...dongleBase,step:3,body:'Nearby-device access lets GarageAid discover and connect to a supported Bluetooth adapter.',grant:true,accessKey:'Bluetooth',next:'dongle-devices',oldActions:['Allow nearby devices','Open Android settings']});
page('dongle-devices','Adapter guide','Choose the adapter','Select one discovered device by identity.',
  'Discovery and listed device selection occur in a dedicated guide step.',
  'Use the same selected-record treatment as Cars. Refresh is an explicit icon action; show transport and device identity.',
  'Do not auto-select a device because its name contains OBD. Pairing remains a later step.',
  {...dongleBase,step:4,choices:[['OBDLink CX','Bluetooth LE · Sample identity …7A:21'],['Garage adapter','Bluetooth Classic · Sample identity …2B:40']],selected:'OBDLink CX',next:'dongle-pair',actions:[['refresh','Refresh sample discovery','@discover']],oldActions:['Scan devices','Continue']});
page('dongle-pair','Adapter guide','Pair the adapter','Review and request pairing for the selected adapter.',
  'The guide gives pairing/PIN help and explicit Pair selected adapter or check-pairing actions.',
  'Keep the exact selected identity and pairing state visible. A pair icon requests the simulated Android pairing step.',
  'Android retains PIN and pairing consent. Pairing does not establish a vehicle connection or read ECU data.',
  {...dongleBase,step:5,context:'OBDLink CX · …7A:21',body:'Review the adapter identity before pairing. If Android asks for a PIN, use the adapter manufacturer’s instructions.',actions:[['link','Pair selected sample adapter','@pair','primary']],next:'dongle-review',oldActions:['Pair selected adapter','Check pairing']});
page('dongle-network','Adapter guide','Adapter Wi-Fi','Join and acknowledge the adapter’s network.',
  'The Wi-Fi branch opens Android Wi-Fi settings and requires a local acknowledgment before entering the endpoint.',
  'Use a single network task page with a settings icon and an explicit next-step acknowledgment.',
  'This branch follows Physical connection instead of Bluetooth access/pairing. Joining Wi-Fi does not verify TCP or ECU access.',
  {...dongleBase,step:3,body:'Join the adapter’s Wi-Fi network using Android settings. The network may not provide internet; AI can be unavailable while local controls remain usable.',actions:[['settings','Open Android Wi-Fi settings','@android-wifi']],next:'dongle-endpoint',oldActions:['Open Wi-Fi settings','I joined the adapter network']});
page('dongle-endpoint','Adapter guide','Adapter endpoint','Enter the adapter’s TCP address.',
  'The Wi-Fi guide asks for host and port before review.',
  'Use the same field dimensions and units as other editors. Keep address and port together because they identify one connection.',
  'These are adapter network settings, not the GarageAid backend. Normal installs still never ask for an AI key or backend URL.',
  {...dongleBase,step:4,fields:[f('Adapter host','192.168.0.10','text',{required:true}),f('TCP port','35000','number',{required:true,min:1,max:65535})],next:'dongle-review',oldActions:['Continue']});
page('dongle-usb','Adapter guide','USB access','Grant local access to the selected USB adapter.',
  'The USB branch lists supported hardware and exposes an explicit Android USB access request.',
  'Use an identity row with one stateful access action for the selected USB device. Unplugged or unsupported hardware has an honest unavailable state.',
  'This branch follows device selection instead of Bluetooth pairing. USB access does not authorize ECU reads.',
  {...dongleBase,step:4,context:'FTDI USB serial adapter · Sample device',body:'Android asks whether GarageAid may access this USB adapter. Review the selected hardware before allowing access.',grant:true,accessKey:'USB',next:'dongle-serial',oldActions:['Allow selected USB adapter','Check USB access']});
page('dongle-serial','Adapter guide','Serial speed','Confirm the USB adapter’s serial speed.',
  'The USB guide has a dedicated baud-rate step with explicit confirmation.',
  'Use one labeled numeric field and the same bottom confirmation control as Endpoint.',
  'The value must match the adapter. This is not a vehicle protocol selector and does not start a connection.',
  {...dongleBase,step:5,fields:[f('Serial speed · baud','115200','number',{required:true,min:1})],next:'dongle-review',oldActions:['Confirm serial speed']});
page('dongle-review','Adapter guide','Review adapter','Approve the prepared adapter configuration.',
  'The guide reviews the selected transport and draft values before Save.',
  'Show only the selected branch’s identity and values in a consistent key/value review. Save remains an explicit local action.',
  'Saving never starts pairing, a connection test, acquisition or an upload. The test is a separate page.',
  {...dongleBase,step:6,kind:'review',facts:[['Adapter','OBDLink CX · …7A:21'],['Transport','Bluetooth LE'],['Access','Review on this phone']],save:'Save sample adapter configuration',returnTo:'adapter',oldActions:['Save adapter','Back']});
page('connection-test','Diagnostics','Test connection','Check adapter communication.',
  'The existing connection controls test adapter and vehicle communication alongside other OBD actions.',
  'Use a focused check page with explicit start/retry and individual results. Idle is labeled Not checked rather than success.',
  'No ECU evidence read, monitoring or upload is implied by a successful adapter test.',
  {file:'ObdSettings',kind:'check',facts:[['Adapter access','Not checked'],['Adapter communication','Not checked'],['Vehicle protocol','Not checked']],actions:[['play','Run sample connection test','@test','primary']],oldActions:['Test connection']});
page('read-plan','Diagnostics','Read plan','Review and start one diagnostic read.',
  'Read once and monitoring are available from the evidence workspace; adapter settings can also start a snapshot.',
  'Put scope, optional car and acquisition action on one review page. Clearly distinguish one read from ongoing metric recording.',
  'Read-only inspection never starts acquisition. Monitoring remains in Live metrics.',
  {file:'ObdEvidence',kind:'review',facts:[['Car context','Mitsubishi Montero · Optional'],['Adapter','OBDLink CX'],['Action','Read once'],['Retention','Saved on this phone']],info:'The car label provides context; it does not verify the vehicle or protocol. No automatic fault clearing or upload.',save:'Start sample diagnostic read',returnTo:'scan-summary',oldActions:['Read once','Start monitoring']});
page('saved-scans','Diagnostics','Saved readings','Choose retained diagnostic evidence.',
  'The current Saved readings route opens a multi-lens OBD evidence workspace with current-car context and acquisition controls.',
  'Use a saved-session list first. Every record carries its original car, time, origin and collection state.',
  'Read once moves to Read plan. Monitoring moves to Live metrics. Changing car context never relabels retained sessions.',
  {file:'ObdEvidence',kind:'rows',rows:[r('scan','Montero · Dec 10, 10:42','Saved sample · ECU 7E8 · Partial coverage','scan-summary'),r('scan','Camry · Dec 8, 14:12','Saved sample · ECU 7E8 · Read complete','scan-summary')],oldActions:['Read once','Start monitoring','Change car for next session']});
page('scan-summary','Diagnostics','Reading summary','Understand the scope of one retained reading.',
  'OBD evidence uses Overview, Fault evidence, Signals, Readiness, Comparison, Costs and Coverage lenses.',
  'Keep an honest summary of one session and standard rows to each evidence task. Car and timestamp are immutable context.',
  'No read/monitor controls in retained evidence. No promise that absent, stale or unsupported values are zero.',
  {file:'ObdEvidence',kind:'rows',context:'Montero · Dec 10, 10:42 · Saved sample',rows:[r('alert','Fault evidence','Codes and retained freeze frames','faults'),r('activity','Signals','Values labeled by ECU and time','signals'),r('check','Readiness','Monitor support and completion','readiness'),r('compare','Repair comparison','Compare two retained readings','comparison'),r('clipboard','Running costs','Assumptions and available evidence','costs'),r('info','Coverage','Supported, unavailable and unknown','coverage')],oldActions:['Read once','Start monitoring']});
page('faults','Diagnostics','Fault evidence','Inspect fault codes and their retained evidence.',
  'Fault evidence shares the multi-lens workspace with acquisition and other diagnostic summaries.',
  'Show code, ECU, status and timestamp as the record. Open freeze-frame details without mixing live readings into the saved evidence.',
  'A code is evidence, not a failed-part diagnosis. No clear-code control or new diagnostic capability is introduced.',
  {file:'ObdDataView',kind:'rows',context:'Montero · Saved sample · ECU 7E8',rows:[r('alert','P0171','Stored · System too lean, bank 1','freeze-frame')],info:'A fault code alone does not identify the failed part. Check the retained evidence and vehicle-specific information.',oldActions:['Overview','Signals','Readiness']});
page('freeze-frame','Diagnostics','Freeze frame','Inspect the retained conditions associated with a fault.',
  'Freeze-frame details are part of the native fault-evidence lens.',
  'Use labeled values with units, ECU identity and the retained observation time. Missing measurements say Not captured.',
  'Do not blend this snapshot with newer live values or another ECU’s reply.',
  {file:'ObdDataView',kind:'facts',context:'P0171 · ECU 7E8 · Saved sample',facts:[['Engine speed','812 rpm'],['Coolant','86 °C'],['Short-term fuel trim','+14.8%'],['Vehicle speed','Not captured']],oldActions:['Back']});
page('signals','Diagnostics','Signals','Inspect saved values by ECU.',
  'Signals appears as one lens in the retained-evidence workspace, with different data presentations.',
  'Use compact measurement records with value, unit, ECU and observed time. Detail opens a focused metric page.',
  'Do not merge identical PIDs from different ECUs. Unknown and unsupported remain distinct.',
  {file:'ObdDataView',kind:'metrics',context:'Saved sample · Dec 10, 10:42',metrics:[['Engine speed','812','rpm','7E8'],['Coolant temperature','86','°C','7E8'],['Short-term fuel trim','+14.8','%','7E8']],oldActions:['Summary','Graph','Table']});
page('readiness','Diagnostics','Readiness','Inspect monitor support and completion.',
  'Readiness is one of the evidence workspace’s lenses.',
  'Use explicit status rows: complete, incomplete, unsupported or unknown, each with ECU and observation context.',
  'No pass/fail claim for a vehicle inspection; no unsupported monitor shown as complete.',
  {file:'ObdDataView',kind:'facts',context:'Saved sample · ECU 7E8',facts:[['Misfire','Complete'],['Fuel system','Complete'],['Catalyst','Incomplete'],['Evaporative system','Unknown'],['Secondary air','Not supported']],oldActions:['Overview','Fault evidence','Coverage']});
page('comparison','Diagnostics','Repair comparison','Compare two retained readings.',
  'Repair comparison is a lens inside the shared OBD evidence view.',
  'Start with two labeled session selectors and a matched-measurement comparison. Keep timestamps, ECU identity and units visible.',
  'Unmatched signals remain unmatched; no interpolation or automatic claims that a repair succeeded.',
  {file:'ObdDataView',kind:'comparison',fields:[f('Before reading','Dec 8 · Montero','select',{options:['Dec 8 · Montero']}),f('After reading','Dec 10 · Montero','select',{options:['Dec 10 · Montero']})],oldActions:['Repair comparison']});
page('costs','Diagnostics','Running costs','Review what running-cost evidence can support.',
  'The Costs lens combines available diagnostic context with cost-related assumptions.',
  'Keep assumptions and coverage explicit. Use a clear unavailable state when inputs are missing rather than a convincing invented total.',
  'Fuel-price input and consumption evidence must be known before any cost estimate. This preview makes no financial estimate.',
  {file:'ObdDataView',kind:'facts',facts:[['Fuel price','Not provided'],['Consumption evidence','Insufficient data'],['Cost estimate','Unavailable']],info:'A cost estimate needs valid inputs. Missing or unsupported readings are not zero.',oldActions:['Running costs']});
page('coverage','Diagnostics','Coverage','Understand what the session did and did not capture.',
  'Coverage is a separate evidence lens but shares navigation and acquisition controls.',
  'Use one status vocabulary and rows for supported, unknown, unsupported and failed signals, with per-ECU identity.',
  'Coverage is scoped to the retained connection segment. Selecting another car does not change it.',
  {file:'ObdDataView',kind:'facts',context:'Saved sample · ECU 7E8 · Retained segment',facts:[['Engine speed · 010C','Reply retained'],['Coolant · 0105','Reply retained'],['Fuel pressure · 010A','Support unknown'],['Secondary oxygen · 0115','Not supported']],oldActions:['Coverage']});

page('metrics','Metrics','Selected metrics','Monitor the signals selected for this session.',
  'Native OBD metrics already has icon recording, selected measurements, a category navigator, history switching and arrange controls.',
  'Keep graphs and source truth. Standardize action sizes, separate metric selection from inspection, and keep recording status visible.',
  'History is a separate destination. Navigation, choosing metrics and opening detail never start recording.',
  {file:'ObdMetricsWorkspace',kind:'metrics',live:true,metrics:[['Engine speed','812','rpm','7E8'],['Coolant temperature','86','°C','7E8']],actions:[['record','Start sample OBD recording','@record','primary'],['plus','Choose metrics','metric-choose'],['clock','View metric history','metric-history']],oldActions:['Selected metrics','History','Choose metrics']});
page('metric-choose','Metrics','Choose metrics','Select and order measurements to record.',
  'The native chooser has selectable metrics, support information, ordering controls and Apply (count).',
  'Use consistent selectable rows with support state and two fixed-size up/down controls per selected item. One check applies the draft.',
  'Opening or changing the selection does not start recording. Unsupported and unknown metrics stay labeled honestly.',
  {file:'ObdMetricsWorkspace',kind:'metric-choose',save:'Apply metric selection',returnTo:'metrics',oldActions:['Apply (2)']});
for(const [id,title,desc,metrics] of [
  ['metric-warmup','Warm-up','Inspect temperature and run-time signals together.',[['Coolant','86','°C','7E8'],['Intake air','31','°C','7E8'],['Engine run time','324','s','7E8']]],
  ['metric-fuel','Fuel & air','Inspect fuel trim and airflow for the selected ECU.',[['Short-term trim','+14.8','%','7E8'],['Long-term trim','+6.2','%','7E8'],['Mass airflow','3.42','g/s','7E8']]],
  ['metric-electrical','Electrical','Inspect retained voltage and engine speed.',[['Control module voltage','13.9','V','7E8'],['Engine speed','812','rpm','7E8']]]
]) page(id,'Metrics',title,desc,'This is an existing named category within the native metrics workspace.','Keep a focused category page with the same measurement, chart and source components as Selected metrics.','Metric selection, recording controls and history keep the same behavior; categories never imply acquisition.',{file:'ObdMetricsWorkspace',kind:'metrics',metrics,oldActions:['Selected metrics','History']});
page('metric-detail','Metrics','Metric details','Inspect one signal from one ECU.',
  'Native detail presents a trace with a history cursor and raw retained context.',
  'Use one value, a labeled time plot, an accessible table disclosure and exact ECU/request identity.',
  'No mixing responders, filling missing gaps or interpolating unsupported readings.',
  {file:'ObdMetricsWorkspace',kind:'metrics',detail:true,metrics:[['Engine speed','812','rpm','7E8']],oldActions:['Earlier','Latest']});
page('metric-history','Metrics','Metric history','Choose and inspect a retained metric session.',
  'History is a mode switch inside Metrics with a session menu and time navigation.',
  'Use a standard retained-session list. Opening a session retains its own car and origin and exposes the same focused signal detail.',
  'History never resumes acquisition. Live recording, if already running, continues until explicitly stopped.',
  {file:'ObdMetricsWorkspace',kind:'rows',rows:[r('clock','Montero · Dec 10, 10:42','Saved sample · Stopped · ECU 7E8','metric-detail'),r('clock','Montero · Dec 8, 09:20','Saved sample · Stopped · ECU 7E8','metric-detail')],oldActions:['Choose a saved session','Earlier','Latest']});

page('capture','Capture & library','Capture media','Capture a photo or narrated video.',
  'Capture mixes shared-camera information, Change camera, Take photo, Record video, Browse saved files and conditional access recovery.',
  'Keep a labeled source and photo/video icon actions. Use the same 48dp controls for capture, stop and source selection.',
  'File browsing moves to Library. Camera configuration lives in Camera; show a recovery destination only when capture is blocked. Sending stays separate.',
  {file:main,kind:'capture',oldActions:['Change shared camera','Take photo','Record narrated video','Browse saved files']});
page('library','Capture & library','Library','Choose the kind of saved work to browse.',
  'Native Library is already a focused list of saved scans, files and conversations.',
  'Keep its purpose and match Settings row size, icon alignment and type. One row per saved-work category.',
  'No live capture, new recording or assistant promotion here.',
  {file:main,kind:'rows',rows:[r('scan','Saved readings','Retained scans and ECU evidence','saved-scans'),r('folder','Files','Photos, video and documents','media'),r('chat','Conversations','Saved questions and replies','conversations')],oldActions:[]});
page('media','Capture & library','Files','Find a saved file.',
  'Saved local media is browsed through Android Files and attachment workflows; car-specific files have their own native page.',
  'Keep Android Files as the system browser. An optional app entry page provides context and one folder icon to open it.',
  'The sample rows below explain the proposed visual treatment only. This proposal does not claim a new native file manager has shipped.',
  {file:main,kind:'rows',rows:[r('image','Intake hose.jpg','Photo · On this phone','media-detail'),r('video','Cold start.mp4','Video · 00:32 · On this phone','media-detail'),r('file','Inspection notes.pdf','Document · On this phone','media-detail')],actions:[['folder','Open Android Files','@android-files']],oldActions:['Files']});
page('media-detail','Capture & library','File preview','Inspect one saved file.',
  'Existing viewers and attachment flows show a local file with management or sending options.',
  'Give the file the main viewport, identify its origin and keep consistent attach/send icons. Image content is never fabricated as a saved capture.',
  'Deletion and sending each require their own review. Opening a file does not attach or send it.',
  {file:'GarageAidUi',kind:'media-detail',actions:[['attach','Attach sample file to conversation','@attach'],['send','Review sending this file','send-review'],['trash','Review file deletion','delete-review','danger']],oldActions:['Attach','Send','Delete']});
page('send-review','Capture & library','Review send','Approve the exact file and destination.',
  'Attachment and sending are separate actions; native review retains local consent for uploads.',
  'Show file identity, size and the current destination in one focused decision, then use the standard send/cancel controls.',
  'No upload on attach, preview or AI suggestion. An uncertain send is not replayed during provider fallback.',
  {file:'GarageAidUi',kind:'review',facts:[['File','Intake hose.jpg · Sample'],['Destination','Current GarageAid conversation'],['Action','Send the selected file']],info:'This browser preview never uploads a file.',save:'Confirm sample file send',returnTo:'conversation',oldActions:['Send','Cancel']});
page('delete-review','Capture & library','Review deletion','Confirm deletion of the identified item.',
  'Native deletion interrupts with a title, item description and text Delete / Cancel controls.',
  'Preserve the interrupting review and show the exact item and consequences. Two familiar, equal-size icon actions carry cancel and delete hints.',
  'Never delete on long press, focus or page load. Deleting a conversation keeps its saved files as the native warning explains.',
  {file:main,kind:'review',facts:[['Selected item','Intake hose.jpg · Sample'],['Scope','Only the identified item']],info:'Review the exact item before deletion. The preview only removes synthetic state, not any real file.',save:'Delete sample item',returnTo:'media',destructive:true,oldActions:['Delete','Cancel']});

page('conversations','Conversations','Conversations','Find a saved conversation.',
  'Native Dialogs has search, creation, opening/closing and deletion controls; Library links here.',
  'Use standard two-line records, one add icon and a separate destructive review. Keep search as a labeled field.',
  'Conversation history is auxiliary saved work. No capture or settings workflow in the conversation list.',
  {file:'GarageAidUi',kind:'rows',search:'Search conversations',rows:[r('chat','Investigating the lean code','Today · 10:42 · 4 messages','conversation'),r('chat','Getting the Montero ready','Yesterday · 2 messages','conversation')],actions:[['plus','Create conversation','conversation-new','primary']],oldActions:['New dialog','Close','Delete']});
page('conversation-new','Conversations','New conversation','Name and create a conversation.',
  'Creation currently uses a modal with “What are we working on?”, Create and Cancel.',
  'Use the same full-page editor as other creation tasks, with one required title and a fixed confirm/cancel pair.',
  'This is a proposed replacement of the creation modal. Creating a conversation does not send a question or start listening.',
  {file:'GarageAidUi',kind:'form',fields:[f('What are we working on?','','text',{required:true,maxlength:160})],save:'Create sample conversation',returnTo:'conversation',oldActions:['Create','Cancel']});
page('conversation','Conversations','Conversation','Read and continue one conversation.',
  'Native conversation has retained messages, an attachment tray and Type a question / Attach files text controls below the shared toolbar.',
  'Keep message history and one composer with 48dp attach/send controls. The global microphone remains where it is.',
  'Camera, car management and configuration stay on their task pages. Recovery appears only for a blocked action; accepted work is never replayed.',
  {file:'GarageAidUi',kind:'conversation',oldActions:['Type a question','Attach files']});

page('settings','Settings','Settings','Find the setting you want to change.',
  'The current native overview has search, an automatic-voice summary and four groups of two-line destination rows.',
  'Keep this as the system’s visual anchor. Carry its typography, spacing, semantic colors and navigation anatomy into all other pages.',
  'No editing or provider questionnaire on the overview. Search clearing becomes a small standard icon.',
  {file:settings,capture:'configuration',kind:'settings',oldActions:['Clear']});
page('appearance','Settings','Appearance','Choose the app theme.',
  'Theme choices and Android text-size guidance share a full-page settings editor with Save changes and Cancel.',
  'Keep theme choice rows and one contextual accessibility link. Use consistent icon actions for save, cancel and Android display settings.',
  'No custom fixed text-size preference in native Android. Respect system font/display scaling and dark contrast.',
  {file:settings,capture:'appearance',kind:'choices',choices:[['Use device theme','Follow the phone’s light or dark appearance.'],['Light','Bright surfaces with dark text.'],['Dark','Dark surfaces with light text.']],selected:'Use device theme',save:'Save appearance',info:'Text and display size follow Android accessibility settings.',actions:[['text','Open Android display settings','@android-display']],oldActions:['Text size in Android settings','Save changes','Cancel']});
page('voice','Settings','Voice & helper','Find a voice preference or recovery task.',
  'The current page mixes name and assistance links, recovery, recognition and an immediate Enable local voice commands action.',
  'Keep an index of voice tasks using the Settings row style. Show automatic voice state as readable information.',
  'Direct local-start action moves out of this navigation page. Local command use remains explicit through the existing microphone behavior.',
  {file:settings,capture:'voice-settings',kind:'rows',rows:[r('mic','Helper name','Bob · “Bob, wake up”','helper-name'),r('chat','Voice assistance','Automatic Gemini with Vosk fallback','voice-assistance'),r('volume','Local playback','Android voice and speech rate','playback'),r('shield','Check voice','Microphone and local recovery','voice-check')],info:'Gemini is preferred automatically. Vosk keeps local commands useful when AI is unavailable; it does not provide offline AI answers.',oldActions:['Enable local voice commands']});
page('helper-name','Settings','Helper name','Change the name used in the wake phrase.',
  'The native name editor shows a persistent draft, optional short names and Save / Cancel controls.',
  'Reuse the initial name field, guidance and readable wake-phrase preview. Optional suggestions use a select, not text buttons.',
  'A suggested name remains a draft until confirmed. No recognition-provider options here.',
  {file:main,capture:'helper-name',kind:'form',fields:[f('Helper name','Bob','text',{required:true,maxlength:24}),f('Optional suggestion','Bob','select',{options:['Bob','Sam','Max','Jack']})],save:'Save helper name',info:'Wake phrase: “Bob, wake up”. Use one or two words, 2–24 English letters and spaces; avoid command words. Unusual names may need the Talk control.',oldActions:['Bob','Sam','Max','Jack','Save name','Cancel']});
page('voice-assistance','Settings','Voice assistance','Review automatic AI assistance and its fallback.',
  'The existing Voice assistance page combines provider preference, server availability, local speech rate and Android voice settings.',
  'Keep assistance preference and active availability here. Use standard choice rows and explain exactly what local fallback can do.',
  'Local speech playback moves to its own page. Provider preference remains an advanced later choice; setup never asks for it.',
  {file:main,capture:'tts',kind:'choices',choices:[['Automatic · Recommended','Gemini first; bundled Vosk commands when unavailable.'],['Local commands only','Fixed English commands, without offline AI answers.']],selected:'Automatic · Recommended',save:'Save voice assistance',info:'Audio for AI assistance goes through the server and requires internet and account access. Provider keys stay on the backend. Accepted work is never replayed.',oldActions:['Voice in Android settings','Save changes','Cancel']});
page('playback','Settings','Local speech playback','Adjust the local spoken-answer speed.',
  'Local voice and the speech-rate slider currently live inside Voice assistance.',
  'Use one labeled rate control, preview icon and Android voice-settings icon. Keep the same standard save/cancel pair.',
  'This is a new focused destination. It changes local Android playback only, not Gemini’s voice or microphone routing.',
  {file:main,newPage:true,kind:'playback',save:'Save local speech rate',oldActions:['Voice in Android settings','Save changes']});
page('camera','Settings','Camera','Choose one shared default camera.',
  'The native editor combines device choices, active source, camera-memory explanation, access checks, recovery and text Save camera / Cancel.',
  'Use one stateful camera-access button before the shared-source rows: show configured, access needed or cannot verify, and open Android settings or consent from that same button. Active camera and memory rules live in a compact explanatory disclosure.',
  'Refresh permission state passively where supported; the one access button opens the relevant system screen. No separate Check, Allow or Settings controls. No separate photo/video selector; inspecting a source does not select it.',
  {file:main,capture:'devices',kind:'choices',choices:[['Rear camera','Phone · Photos and video · Available'],['Front camera','Phone · Photos and video · Available'],['USB camera','No supported USB camera connected',true]],selected:'Rear camera',save:'Save shared camera',cameraMemory:true,cameraAccess:true,oldActions:['Check cameras and access','Save camera','Cancel']});
page('recording-limits','Settings','Recording limits','Set the maximum duration and file size.',
  'Duration and file size are two labeled native sliders with Save changes and Cancel.',
  'Keep both limits together; use accessible labeled numeric fields for precise input and explicit units. Save uses the shared icon.',
  'No storage cleanup here. While recording or finalizing, explain why the save control is unavailable.',
  {file:main,capture:'limits',kind:'form',fields:[f('Maximum duration · seconds','120','number',{required:true,min:5,max:120}),f('Maximum file size · MB','200','number',{required:true,min:5,max:200})],save:'Save recording limits',info:'Recording stops at whichever limit is reached first. These limits apply to the next recording.',oldActions:['Save changes','Cancel']});
page('permissions','Settings','Permissions','Review and manage access.',
  'The native page has microphone, camera, nearby devices and notification blocks, each with explanations and text permission actions.',
  'Use one stateful access button per microphone, camera, selected USB device and Bluetooth capability. Passively show configured, access needed or cannot verify, and open the appropriate system settings or consent screen from the same button.',
  'OS dialogs remain native and unchanged. No bulk grant; denial retains local recovery and touch access.',
  {file:settings,capture:'permissions',kind:'permissions',oldActions:['Allow microphone','Allow camera','Allow nearby devices','Allow notifications','Open Android app permissions']});
page('connections','Settings','Connection status','Identify which service or device needs attention.',
  'Native ConnectionHealth shows independent backend, AI and adapter-access checks.',
  'Use standard result rows and one explicit recheck control. Give each blocked component a targeted recovery link.',
  'AI availability is not adapter connectivity. Adapter access is not verified ECU communication.',
  {file:'RecoveryUi',capture:'connections',kind:'rows',rows:[r('connection','GarageAid server','Sample status · Available','server'),r('chat','AI assistance','Sample status · Gemini unavailable','voice-assistance'),r('mic','Local commands','Vosk available · No offline AI answers','voice-check'),r('scan','OBD adapter','Not tested','connection-test')],actions:[['refresh','Run sample connection checks','@test','primary']],oldActions:['Check again']});
page('storage','Settings','Recording space','Review local space and recover blocked recording.',
  'StorageRecovery combines space information, saved-media navigation and a recording-start action.',
  'Keep readable storage facts and a destination for managing files. Show whether there is enough space for another recording.',
  'Starting a recording moves to Capture media. Opening storage or returning from cleanup does not start recording.',
  {file:'RecoveryUi',capture:'storage',kind:'facts',facts:[['Free space','Sample · 8.4 GB'],['Recording limit','200 MB'],['Next recording','Review camera and microphone access']],actions:[['folder','Manage files in Android','@android-files']],oldActions:['Open saved media','Start recording']});
page('advanced','Settings','Advanced','Find deployment and recognition controls.',
  'Advanced links to speech recognition and server access, with a note about normal preconfigured installs.',
  'Keep it as a small navigation page, using exactly the same row family as the Settings overview.',
  'No credentials or provider-key prompts on this page or in normal setup. Keys stay on the backend.',
  {file:settings,capture:'advanced',kind:'rows',rows:[r('mic','Speech recognition','Local input and managed transcription','recognition'),r('connection','Server access','Preconfigured app connection','server')],info:'Most people can leave these as they are. Normal installations are ready without entering an address, token or AI key.',oldActions:[]});
page('recognition','Settings','Speech recognition','Configure the local input path.',
  'The existing focused settings page exposes recognition options and saved selection using native choice rows.',
  'Keep supported local/server input choices and explain their scope. Standardize save/cancel icons and truthful availability.',
  'This setting does not replace automatic Gemini/Vosk behavior in the assistant or become a first-run provider question.',
  {file:main,capture:'recognition',kind:'choices',choices:[['Vosk','Bundled English recognition for local commands.'],['Android recognition','Availability depends on the installed Android service.'],['Server transcription','Managed service; requires a working connection.']],selected:'Vosk',save:'Save recognition preference',info:'These choices concern the local input path. Gemini remains the preferred assistant with automatic local fallback when unavailable.',oldActions:['Save changes','Cancel']});
page('server','Settings','Server access','Inspect managed server access.',
  'The private native deployment editor allows local review and editing of preconfigured server access.',
  'Explain the preconfigured connection first. Keep any exceptional deployment editing in a local native review; never expose real tokens in this preview.',
  'No AI key field. Normal setup remains ready without credentials. UI assistance cannot confirm private credential edits.',
  {file:main,kind:'external',body:'Normal installs use the built-in GarageAid server access. Provider keys stay on the backend. Managed installations can review private server configuration locally on the phone.',actions:[['lock','Review local managed server settings','@server-local']],oldActions:['Save','Cancel']});
page('help','Settings','Help','Find the guide or a recovery task.',
  'Help & about currently combines voice/camera recovery, setup guidance and version information.',
  'Keep only guidance and recovery destinations, in the same quiet grouped rows used by Settings.',
  'Version and platform information move to About. No duplicated settings controls or background device actions.',
  {file:settings,capture:'settings-help',kind:'rows',rows:[r('mic','Check voice','Microphone and local command recovery','voice-check'),r('camera','Recover camera','Access and supported sources','camera-recovery'),r('chat','Open onboarding guide','Separate first-run flow · Resumable choices','setup-welcome')],oldActions:[]});
page('about','Settings','About GarageAid','Read app and platform information.',
  'App version and Android compatibility currently appear at the bottom of Help & about.',
  'Use a focused read-only page with version, platform requirement and saved-work behavior.',
  'This is a new destination from Settings. Recovery and setup links stay in Help.',
  {file:settings,newPage:true,kind:'facts',facts:[['App','GarageAid'],['Version','Read from installed app'],['Platform','Android 11 and later'],['Offline work','Saved work and local controls remain available']],oldActions:[]});
page('voice-check','Recovery','Check voice','Recover microphone and local voice controls.',
  'Native recovery cards check microphone access, audio input, speech volume and fallback, with contextual text actions.',
  'Use one stateful microphone-access button for status and system settings; keep optional audio tests separate from access configuration. Every result names its scope.',
  'No AI-answer promise while offline. Opening this page does not start continuous listening; tests require deliberate action.',
  {file:'VoiceCheck',capture:'voice-check',kind:'check',accessKey:'Microphone',facts:[['Microphone','Access needed'],['Audio input','Not tested'],['Speech volume','Not tested'],['Local fallback','Bundled Vosk commands']],actions:[['play','Run a sample voice test','@voice-test','primary']],oldActions:['Allow microphone','Open Android settings','Try voice','Use touch controls']});
page('camera-recovery','Recovery','Recover camera','Recover access to a supported camera.',
  'Native recovery combines source status, permission repair and supported-camera checks.',
  'Use the same single stateful access button as Camera. Its status reflects verified access where possible, and the same button opens system settings or consent after denial.',
  'Selecting a default happens in Camera. Do not claim disconnected USB, IP or headset cameras are usable.',
  {file:'CameraRecovery',capture:'camera-recovery',kind:'rows',cameraAccess:true,rows:[r('camera','Rear camera','Supported · Camera access needed','camera'),r('usb','USB camera','No supported camera connected','camera')],oldActions:['Allow camera','Check cameras','Open Android settings']});
page('add-device','Recovery','Add device','Choose the type of supported device to configure.',
  'The fallback Add device page links to camera discovery and OBD dongle configuration.',
  'Keep two ordinary destination rows using the same Settings navigation component.',
  'Actual access, discovery and configuration happen on the selected task page, never on entry.',
  {file:main,kind:'rows',rows:[r('camera','Camera','Phone or supported USB/UVC camera','camera'),r('scan','OBD adapter','Supported Bluetooth, Wi-Fi or FTDI USB','dongle-type')],oldActions:['Close']});

const settingGroups=[
  ['Your workspace',[r('home','App view','Workshop','app-view'),r('appearance','Appearance','Use device theme','appearance')]],
  ['Voice & capture',[r('mic','Voice & helper','Bob · Automatic AI with local fallback','voice'),r('camera','Camera','Rear camera · Photos and video','camera'),r('video','Recording limits','120 seconds · 200 MB','recording-limits')]],
  ['Devices & access',[r('scan','OBD adapter','Configure and test a supported adapter','adapter'),r('shield','Permissions','Microphone, camera and device access','permissions'),r('connection','Connection status','Server, AI and independent device checks','connections')]],
  ['Storage & app',[r('folder','Recording space','Local storage and capture recovery','storage'),r('settings','Advanced','Recognition and managed server access','advanced'),r('chat','Help','Guidance and recovery','help'),r('info','About GarageAid','App and platform information','about')]]
];
