# MOE OS

Android-first, user-controlled personal agent. The initial prototype is an ordinary Android app, not an operating-system replacement.

## v0.1 prototype
- Android 8 (API 26) or newer; exact test device compatibility not yet verified.
- Text and system speech input, deterministic local planner, restricted HTTPS browser and approval dialog, stop button.
- Example: `Suche nach Android`, `Öffne https://example.com`, `Karte Offenbach`.
- No cloud model, cross-app control, autonomous multi-step execution, or system flashing yet.
- The restricted browser disables JavaScript and cookies, so some sites may not work. Speech recognition may use the device's recognition provider.

## Build and install
Open [Actions](https://github.com/charlierothschild76-create/MOE-OS/actions), select a successful Android prototype run, and download the MOE-Agent-debug artifact. Extract its ZIP and install app-debug.apk on a spare device only. Allow installation from the selected file manager only if needed. No successful build is claimed until CI reports success. Debug builds are for testing, not public distribution.

## Collaboration
- [Architecture](docs/ARCHITECTURE.md)
- [Agent work packages](docs/AGENTS.md)
- [Claude review](https://github.com/charlierothschild76-create/MOE-OS/issues/1)
- [Gemini review](https://github.com/charlierothschild76-create/MOE-OS/issues/2)

No secrets or personal data belong in this public repository. No project license selected yet.
