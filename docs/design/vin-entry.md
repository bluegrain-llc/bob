# Native VIN entry

The Cars editor offers live-camera scanning, local character dictation, clipboard
paste and ordinary editable VIN text. Acquired text always opens an editable
review. Using it changes only the private car draft; Save car remains separate.
Replacing a nonempty VIN is named explicitly. Syntax excludes I, O and Q and
requires 17 characters. A separate US-algorithm check-digit warning does not
establish market applicability, vehicle identity, engine or ECU compatibility.

The scanner explains camera processing and Google SDK metrics before Start
scanning. Bundled Latin ML Kit processes transient frames locally; scanner media
is neither saved nor uploaded. Android camera permission and USB consent remain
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
Start/Pause stays outside scrolling content; active scanning brings the preview
to the top and collapses the already-read processing explanation.
Recognition processes the framed region with one OCR request in flight. Image
luminance/detail hints guide lighting and focus; they are not calibrated OCR
confidence. At least three fresh matching observations over 600 ms are required;
a gap over 1200 ms, conflicting candidates, invalid syntax or insufficient image
quality resets agreement. These initial tuning values need physical-camera
qualification. Repetition does not prove text correctness. A detection advances
once to review and supplies an accessibility announcement and notification tone.
Rescan creates fresh acquisition state. Leaving/backgrounding or covering Cars
with another screen releases the camera; resuming requires Start scanning again.

Dictation explains local processing before microphone permission and Start
dictation. Bundled Vosk accepts character names, NATO words and digit words for
up to 30 seconds, or until Finish dictation. When the assistant already owns the
microphone, a bounded local PCM consumer receives its input and ordinary question
recognition is suppressed for that interval. Otherwise dictation owns its own
microphone. Audio is not saved or transmitted. Unrecognized words remain a
reported transcription failure; they are not silently deleted or guessed.
Finish stops accepting audio, closes its input and consumes already-accepted PCM
before finalizing the transcript. Cancel discards the acquisition.

Car fields and pending VIN review are retained in account-scoped private editor
preferences, separately from saved profiles. Cancel scanner/review leaves the
previous draft VIN unchanged. Provider changes cannot replay a confirmed draft
update. The authenticated, capability-gated `vehicles.scan_vin` action requests
navigation to the consent screen, using the existing at-most-once action receipt.
It does not grant permission, start capture, return a scanned VIN or save a car.
Repeated requests in one model turn do not reopen the scanner.
Scanner requests bring consent above existing settings/recovery dialogs, or reuse
an already-visible Cars picker. Only the foreground Cars screen consumes an
invitation. Invitations wait for an in-flight car save or
dictation to finish. VIN tools are disabled during saving; Save car is disabled
while dictation owns its input, including cancellation cleanup.

## Verification boundary

JVM fixtures cover syntax/check-digit separation, temporal agreement, stale,
partial, conflicting and ambiguous candidates, repeated detection, dictated
character parsing and camera lease ownership. Native tests exercise the actual
bundled recognizer on synthetic readable/partial images and detail/light fixtures,
plus scanner invitations, paste/replacement confirmation, cancellation, dictation
cancellation, permission denial and activity recreation. Authenticated backend
fixtures cover capability/setup rejection, stale receipts and turn replay.

Run `VinOcrDeviceTest`, the `vin*` methods,
`savingDisablesVinAcquisitionAndDefersScannerInvitations`,
`onlyTheVisibleCarsPickerConsumesScannerInvitations` and
`coveringTheScannerWithObdReleasesCameraAndRequiresExplicitRestart` in
`VehicleUiDeviceTest`. The denial
scenario requires CAMERA denied and RECORD_AUDIO granted before instrumentation;
restore device permission state after the run. Captures under the test app's
`independent-cars` directory are synthetic UI evidence. Physical windshield glare,
etched/dirty markings, USB focus, device latency and spoken-character accuracy
must be recorded separately; these scripted tests establish no physical accuracy
or vehicle compatibility rate.
