# Files attached to a car

Each saved car has a Files action, separate from selection, editing and offline
knowledge. It opens Car files with Add files and Browse files actions. Imports
accept photos, video, documents, binary files and other types through Android’s
document picker. Files are copied into account-scoped local storage; originals
are kept. Adding files does not send a question or upload data. Car profile sync
does not include file contents or notes.

Browse files opens this car’s writable folder in the regular Android file browser.
The documents provider supports creating files and subfolders, reading, writing,
renaming and deletion. Each saved car is its own root, identified by its immutable
profile ID. The provider checks the current account and saved car on every lookup.
External apps need Android document grants. Car folders cannot be renamed or
deleted through the browser; car files and subfolders can be managed there.

The app lists files, including those inside subfolders, and permits an optional
note of up to 4,000 UTF-8 bytes per file. Add files and Browse files stack on
narrow screens or when larger text needs more room. Notes are edited locally and kept outside
the browser’s content. Stable document IDs preserve notes across file renames;
removing a file removes its note. The app refreshes after browser changes and on
returning to the foreground. Duplicate names receive a numeric suffix. An
interrupted import removes its incomplete temporary copy and keeps completed
imports. File content and note metadata use separate directories, so a browser
cannot expose or overwrite private metadata as an attachment.

`CarFileStoreTest` covers arbitrary bytes, note persistence, renamed and duplicate
files, car isolation, subfolders, interrupted imports and invalid paths.
`VehicleUiDeviceTest.carFilesAcceptArbitraryAttachmentsKeepNotesAndOpenTheirNativeFolder`
exercises the native picker, file note editor, document reads/writes, stable
rename, cross-car checks, folder deletion and Android Files navigation using
isolated synthetic records.

## Native verification

Debug APK, instrumentation APK, lint and all 233 JVM tests pass. Seven focused
native checks pass together for scanner lifecycle, picker cancellation, photo
review/replacement, save deferral, recreation and car file management. Additional
checks pass on a 320dp dark screen at 130% text scale, an expanded tablet layout,
and with camera permission denied. The narrow file-action layout was adjusted
after visual review, then rebuilt and recaptured successfully. Screenshots in
`artifacts/vehicle-files-review/` contain isolated synthetic fixtures from the
API 36 emulator. These checks do not establish physical-camera OCR accuracy.

Finish review: ready for review. The scanner has one user-initiated entry action,
file management uses native Android controls, notes survive rename, and both
normal and enlarged text keep actions readable. No new raster assets ship.
