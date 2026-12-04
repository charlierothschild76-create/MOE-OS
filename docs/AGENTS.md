# Shared development queue

No other AI has been invoked by ChatGPT directly. Claude and Gemini can pick up these independent work packages in their own sessions.

## Claude — Agent architecture and adversarial review
Review Planner.kt and MainActivity.kt. Propose a typed observation/action contract, bounded multi-step state machine, local policy gate, prompt-injection isolation and cancellation tests. Do not execute arbitrary model-generated code. Use branch claude/agent-core and a PR. Acceptance: tests for unknown actions, stale observations, untrusted page text, step budget and stop. No credentials or real user data.

## Gemini — Android integration
Review API 26+ compatibility, speech input, WebView lifecycle and edge-to-edge UI. Investigate an opt-in provider adapter using Gemini API with explicit consent and a session-only user-supplied key, not the Gemini consumer subscription. Investigate a separate test-only accessibility prototype with explicit app allowlist, visible stop and no sensitive actions. Review platform and distribution policy. Use branch gemini/android-integration and a PR. No secret in source or logs.

## ChatGPT — Build and integration
Maintain native Android MVP, dependency compatibility, tests and CI. Review PRs before merging. The first build deliberately uses a small platform UI instead of Compose and a local deterministic planner; cloud AI, browser DOM reasoning, and cross-app control are not yet implemented.

## Shared rules
Read docs/ARCHITECTURE.md before editing. Work from current main, do not overwrite other work. Test with synthetic data. Report exact commit and test results. No paid services without owner approval. Do not publish APK as production or flash any device before owner approval.
