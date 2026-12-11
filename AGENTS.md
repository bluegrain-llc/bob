# GarageAid product rules

Read [docs/design/onboarding.md](docs/design/onboarding.md) before changing setup,
voice providers, speech recognition, fallback, permissions or defaults. Its
**Binding product rules** are mandatory owner requirements, including:

- Gemini AI is the default; automatically fall back to Vosk when unavailable.
- Never ask for an AI/provider choice in initial configuration.
- Initial setup must be an illustrated assistant-led guide that explains every
  setting it establishes, with explicit consent and accessible local recovery.
- Use one shared camera setting for photos and video; never separate selectors.
- Persist the active camera for 120 seconds after last successful use; explicit
  user/AI selection takes precedence. Never tie expiry to dialog/wake lifecycle.
- Expose supported cameras and source-labeled inspection honestly to AI.
- Preserve progress and never replay accepted actions during provider fallback.
- Normal installs use baked-in server access; AI keys stay on the backend.
- Microphone, camera, selected USB device and Bluetooth access each use one
  stateful button: show verified status when possible, otherwise unknown, and
  open the relevant Android settings or consent screen from that same button.
  Never add separate Check/Allow/Settings access buttons. See
  [DESIGN.md](DESIGN.md#device-access--binding-owner-rule).

- Keep onboarding as its own illustrated assistant-led flow, separate from regular
  configuration and recovery UI. Shared components do not merge their pages.

Do not violate or weaken these rules without an explicit owner instruction.
The browser design in `design/onboarding/` is a prototype; do not describe its
simulated behavior as shipped native functionality.
