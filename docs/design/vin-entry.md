# Native VIN entry

The Cars editor puts two 48dp icon controls at the right edge inside the VIN input:
Scan VIN with camera and Read VIN from image. Ordinary VIN text remains editable. The owner
requested removal of the Paste and Dictate buttons. The scanner also accepts an
existing photo through Android’s image picker without broad media permissions.
Acquired text always opens an editable review. Using it changes only the private
car draft; Save car remains separate.
Replacing a nonempty VIN is named explicitly. Syntax excludes I, O and Q and
requires 17 characters. A separate US-algorithm check-digit warning does not
establish market applicability, vehicle identity, engine or ECU compatibility.

Tapping Scan opens the working scanner immediately, requesting Android camera
permission in context if needed. Granting permission continues the same scan
without a second Start tap. The scanner explains local processing and Google SDK
metrics alongside the preview. Bundled Latin ML Kit processes transient frames
locally; scanner media is neither saved nor uploaded. Android camera permission and USB consent remain
local actions. Permission denial, unavailable sources, interruption and unreadable
markings retain manual entry and the shared camera/access recovery screen.

CameraX and supported USB/UVC sources use one shared camera selection. Successful
preview frames refresh the existing active-camera period; screen lifecycle does
not set its expiry. A source-selection revision prevents an old scan from
refreshing a newer explicit choice. A process-wide camera lease prevents scanner
and assistant captures/recordings from taking over one another's physical camera.
USB ownership remains held through UVCAndroid's queued native and connection
release, including cancellation while opening.
The next source waits up to 10 seconds for closing ownership, so sequential
inspection can continue safely. A live capture or recording still rejects takeover.

The 16:9 preview uses centered cropping without stretching. Its guide maps to
the exact bitmap region passed to recognition, including portrait camera frames.
The scanner is a live viewfinder with a framing guide, status and local-processing
notice. It has no bottom Start, image or manual-entry buttons. Back exits and
releases the camera, returning to the same VIN input. Camera retry, shared camera
and access recovery appear only after an error. Image selection starts directly
from the VIN input; cancelling its picker returns to the unchanged draft without
opening a camera.
Recognition processes the framed region with one OCR request in flight. Image
luminance/detail hints guide lighting and focus; they are not calibrated OCR
confidence. At least three fresh matching observations over 600 ms are required;
a gap over 1200 ms, conflicting candidates, invalid syntax or insufficient image
quality resets agreement. These initial tuning values need physical-camera
qualification. Repetition does not prove text correctness. A detection advances
once to review and supplies an accessibility announcement and notification tone.
Rescan creates fresh acquisition state. Backgrounding releases the camera;
returning to that active scanner resumes the
requested scan without another Start tap. Navigating to another page leaves the
scanner and returns to the retained VIN field. Activity recreation also returns
to the draft and does not replay acquisition.

Selected photos are decoded with their orientation and bounded dimensions, then
read by the bundled recognizer. No image copy is retained. Exactly one complete,
syntactically valid VIN must be found; partial or multiple markings request
another photo or manual entry. Photo results use the same editable review and
explicit draft replacement as live scans. Cancellation discards pending OCR
results without changing the original draft. ML Kit retains ownership of its
input until processing completes, including cancellation and timeouts.

Car fields and pending VIN review are retained in account-scoped private editor
preferences, separately from saved profiles. Cancel scanner/review leaves the
previous draft VIN unchanged. Provider changes cannot replay a confirmed draft
update. On the owner's request, AI and touch now use the same native Scan VIN
control and immediately start the shared camera. The invitation-only
`vehicles.scan_vin` API and capability are removed, including its backend tool
schema, dispatch, receipt branch and native navigation hook. Old tool calls are
rejected. AI discovers the mounted Cars UI through `app.ui`, preserves an existing
draft (or edits the selected car, otherwise Add car), and activates the VIN
field's Scan control. An explicit scan request authorizes navigation to Cars and
this one camera action, without a second local Start. Other local-confirmation
controls remain protected, including Android permissions, image choice and VIN
review. Accepted device/UI actions retain the existing authenticated at-most-once
receipts and stale-UI protection; fallback cannot replay them. Disabled Scan during
saving remains authoritative. Scanning does not save a car or upload images.

## Verification boundary

JVM fixtures cover syntax/check-digit separation, temporal agreement, stale,
partial, conflicting and ambiguous candidates, repeated detection, dictated
character parsing and camera lease ownership. Native tests exercise the actual
bundled recognizer on synthetic readable/partial images and detail/light fixtures,
plus direct AI/touch scanning, photo/replacement confirmation, cancellation, camera
permission denial and activity recreation. Authenticated backend
fixtures cover the removed scanner API rejection, general UI capability/setup
gates, stale receipts and turn replay.

Run `VinOcrDeviceTest`, the `vin*` methods,
`aiVinUiStartsPreviewWithoutAnotherTapWhileAssistantTurnIsActive`,
`directImageVinUsesLocalOcrAndReturnsToTheSameCarForm`,
`savingDisablesVinAcquisition`,
`leavingTheScannerReleasesCameraAndKeepsDraft`,
`backgroundingTheScannerReleasesCameraAndResumesOnReturn` and
`cancellingTheVinImagePickerKeepsCameraClosedAndDraftIntact` in
`VehicleUiDeviceTest`. The denial
scenario requires CAMERA denied before instrumentation;
restore device permission state after the run. Captures under the test app's
`independent-cars` directory are synthetic UI evidence. Physical windshield glare,
etched/dirty markings, USB focus, device latency and spoken-character accuracy
must be recorded separately; these scripted tests establish no physical accuracy
or vehicle compatibility rate.
