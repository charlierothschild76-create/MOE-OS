# MOE Agent / MOE OS

## Milestone 0.1
Native Android APK, Android 8+ baseline (test device model still unknown). Text and system voice input, a local command parser, optional cloud planner behind a provider interface, integrated browser, explicit approval for each proposed action, stop and local activity log. No root, no system replacement.

## Milestone 0.2
Opt-in accessibility-based test-device control restricted to explicitly selected apps and actions. No password collection, financial transactions, permissions changes, or unattended sending. Stop immediately on scope changes. Treat page and app contents as untrusted data. Review Android and distribution policies before implementation.

## Architecture
UI -> Planner -> typed Action -> local Policy Gate -> user confirmation -> Executor -> observation. Provider output is untrusted. Never execute arbitrary code or shell commands from a model. API credentials are never committed. Cloud calls require opt-in and must minimize user data. AOSP and launcher are separate later milestones.

## Build and testing
GitHub Actions should compile debug APK and execute unit tests. Test on a spare phone first, not the daily driver. Acceptance tests: invalid action rejected, stop prevents further actions, offline local planning works, sensitive action rejected, cloud consent respected. Device model and Android version must be verified before any OS flashing.

## Collaboration
ChatGPT coordinates architecture and initial implementation. Claude reviews feasibility and proposes improvements. Gemini reviews Android integration. Use separate branches and PRs for concurrent changes. Never overwrite another contributor's work. No license chosen yet; do not assume public repository grants reuse rights.

## Status
Repository initialized. No verified APK or autonomous app-control implementation yet.
