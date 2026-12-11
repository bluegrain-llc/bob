# Native VIN entry

The Cars editor offers one Scan button and ordinary editable VIN text. The owner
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
Choose photo, manual entry and the inactive Start control stay outside scrolling
content. Back exits and releases the camera. Camera settings and permission
recovery appear only after an error. Choosing a photo releases the live camera;
cancelling the picker resumes it only if it was running before selection.
Recognition processes the framed region with one OCR request in flight. Image
luminance/detail hints guide lighting and focus; they are not calibrated OCR
confidence. At least three fresh matching observations over 600 ms are required;
a gap over 1200 ms, conflicting candidates, invalid syntax or insufficient image
quality resets agreement. These initial tuning values need physical-camera
qualification. Repetition does not prove text correctness. A detection advances
once to review and supplies an accessibility announcement and notification tone.
Rescan creates fresh acquisition state. Leaving/backgrounding or covering Cars
with another screen releases the camera; resuming requires Start scanning again.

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
update. The authenticated, capability-gated `vehicles.scan_vin` action requests
navigation to the consent screen, using the existing at-most-once action receipt.
It does not grant permission, start capture, return a scanned VIN or save a car.
Repeated requests in one model turn do not reopen the scanner.
Scanner requests bring consent above existing settings/recovery dialogs, or reuse
an already-visible Cars picker. Only the foreground Cars screen consumes an
invitation. Invitations wait for an in-flight car save to finish. Scan is disabled
during saving. AI invitations do not start the camera or request permission without a
local Start tap; foregrounding a previously covered scanner also requires Start.
While inactive, the preview says Camera is off and the scanner explains that
Start scanning turns on the shared camera. The fixed Start action pairs the
shared filled icon button with a visible caption, so an AI invitation does not
look like a failed live preview. Error and pause messages remain visible.

## Verification boundary

JVM fixtures cover syntax/check-digit separation, temporal agreement, stale,
partial, conflicting and ambiguous candidates, repeated detection, dictated
character parsing and camera lease ownership. Native tests exercise the actual
bundled recognizer on synthetic readable/partial images and detail/light fixtures,
plus scanner invitations, photo/replacement confirmation, cancellation, camera
permission denial and activity recreation. Authenticated backend
fixtures cover capability/setup rejection, stale receipts and turn replay.

Run `VinOcrDeviceTest`, the `vin*` methods,
`aiVinInvitationStartsLiveCameraOnlyAfterLocalConsent`,
`aiVinToolStartsPreviewWhileAssistantTurnIsStillActive`,
`savingDisablesVinAcquisitionAndDefersScannerInvitations`,
`onlyTheVisibleCarsPickerConsumesScannerInvitations`,
`coveringTheScannerWithObdReleasesCameraAndRequiresExplicitRestart` and
`cancellingThePhotoPickerResumesOnlyThePreviouslyRunningCamera` in
`VehicleUiDeviceTest`. The denial
scenario requires CAMERA denied before instrumentation;
restore device permission state after the run. Captures under the test app's
`independent-cars` directory are synthetic UI evidence. Physical windshield glare,
etched/dirty markings, USB focus, device latency and spoken-character accuracy
must be recorded separately; these scripted tests establish no physical accuracy
or vehicle compatibility rate.
