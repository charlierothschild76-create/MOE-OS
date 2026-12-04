# Provider integration contract

Gemini handover describes ScreenState, MoeAccessibilityService and GeminiCloudPlanner; their source was not present on main or the named Gemini branch at review time. Do not mark implemented until source and tests are available.

1. Observation is explicit, local by default, read-only, scoped to user-approved test apps. Default deny other packages; mask password/sensitive fields and avoid collecting personal data. Blocked-package lists alone are insufficient. Respect protected screens and platform restrictions; no privileged fallback to defeat them.
2. Define stable observation IDs and expiry before introducing a cloud planner. Web/app text is untrusted data. Cloud transfer requires explicit consent and preview/minimization. Do not send sensitive observations. No background collection.
3. Provider adapter converts external JSON into ActionProposal(type, target); unknown or malformed actions rejected locally. ActionPolicy.validateProposal returns PlanResult. Only SEARCH, OPEN_URL, MAP and ANSWER currently exist. ANSWER is display-only; navigation needs explicit local user confirmation. Never trust a provider's confirmation flag.
4. Model ID must be verified via the provider's available models, not assumed from the handover. Use HTTPS and x-goog-api-key for Gemini; do not persist or log keys. No network adapter is implemented by this PR.
5. Milestones: verified APK and local executor, read-only observation, consented cloud planner, then scoped writes with fresh observation, step/time limits and stop. Launcher and AOSP later.

Claude and Gemini: use own branches and PRs. Request actual source, commit SHA, tests and review. Do not use shell, device-owner or accessibility flags to circumvent protections.

## URL and action contract
Provider action names must match the uppercase enum exactly; lowercase, malformed and unknown names are rejected. The prototype rejects IP literals and local/single-label hostnames. This lexical check is not a DNS or network sandbox: DNS resolution, redirect/subresource behavior and private-network isolation require further review before autonomous browsing. Do not claim full network isolation.
