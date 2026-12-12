---
name: garageaid-native-ui
description: Implement, review, or preview GarageAid's native Android phone and tablet UI, including Personal and Workshop availability.
---

# GarageAid native UI

Read root AGENTS.md and DESIGN.md before changing native UI. Read the binding app-view and onboarding documents when the change touches those flows.

- Start in `android/app/src/main/java/com/bluegrain/garageaid/ui/phone` for phone screens and `ui/tablet` for tablet screens. Update both when a feature belongs on both. Run the actual app at each device size to verify its layout.
- Keep screens, widgets, navigation chrome, dialogs, themes and onboarding layouts inside their device family. Share data, services, AI integration, accessibility semantics, test utilities and icon assets. The Android host selects a root at 600dp smallest width and builds one APK.
- Gate Clients, client assignment, Worklog, jobs, work entries and registered Adapters with `WORKSHOP_ONLY`. Keep Personal's single Adapter flow. Apply `AppViewPolicy` to touch entry points, direct routes, restoration and AI discovery/actions. Preserve mode-specific data and drafts when changing modes.
- Run `python3 scripts/ui_catalog.py` after changing widgets or their availability. Verify both device families in both modes. Run Android lint and the native surface check.
- Use real Android emulator or device captures for requested previews. Label their device family and app view and deliver them through the configured show-to-human skill. Keep browser mockups, browser review files and browser assets out of the repository.
