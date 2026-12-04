# Agent core (`org.moe.agent.core`)

Issue #1. Branch `claude/agent-core`. Base commit `efad733`.

Pure Kotlin, no Android imports anywhere in the package. That is a hard rule,
not a preference: it keeps every security decision reachable from plain JVM unit
tests, which is where the proof lives. `app/src/test/java/org/moe/agent/core/`
holds 130 of them.

The core does not replace `org.moe.agent.Planner`. The existing planner is the
one-shot UI path that ships today; this package is the multi-step layer above
it. Where the two overlap, see "Relationship to PR #3" at the end.

## The one idea everything rests on

Every piece of text carries where it came from, in the type.

```kotlin
TaggedText.fromUser(input)    // Origin.USER  — may express intent
TaggedText.fromModel(reply)   // Origin.MODEL — a proposal, never a command
TaggedText.fromWorld(pageText)// Origin.WORLD — data, never a command
```

`asTrustedCommand()` throws for anything that is not `USER`. So a page cannot
set the goal of a run, and neither can a model. This is enforced by the compiler
and by tests, not by a filter that can be worded around.

Defence against planted instructions has three layers, in this order:

1. **Type** — the above. This is the layer that actually holds.
2. **Prompt shape** — `PromptBuilder` puts world content inside a per-run fence
   token and strips anything imitating that token or a role marker. The block
   header is part of this: a source label is reduced to letters, digits and
   `.-_:/@+`, so it cannot contain a bracket or a line break and therefore
   cannot close its own block or forge a second header.
3. **Scanner** — `InjectionScanner` flags known patterns (German and English)
   so attempts land in the journal. A tripwire, not a wall.

Never treat layer 3 as the reason it is safe to feed page text to a model.

Scan content in **every shape it reaches a prompt in**, and union the findings
(`InjectionReport.plus`). Encoding hides signatures: JSON escaping turns a
screen tree into a single line, and every line-anchored signature then matches
only at offset 0. `ScreenGuard` therefore scans the reported fields and the
serialized tree, not just the tree.

## Data model (`Model.kt`)

| Type | Purpose |
|---|---|
| `Origin` | USER / MODEL / WORLD |
| `TaggedText` | text plus origin; no bare strings cross the boundary |
| `Observation` | one thing seen, with `capturedAtMillis` and `isStaleAt()` |
| `AgentAction` | sealed: Search, OpenUrl, ShowMap, Answer, ReadScreen, Finish, ClickNode, InputText, Unknown |
| `Proposal` | action + who proposed it + rationale + which observation it rests on |
| `Outcome` | Success / Retryable / Permanent |
| `GateContext` | current package, password-field flag, clock, staleness limit |

`ClickNode` and `InputText` exist in the vocabulary but are **not** in the
milestone 0.1 allowlist. They are present so the gate can refuse them by name
and so enabling them later is a reviewed config change, not a new action type
nobody has reasoned about.

`AgentAction.Unknown` is why a malformed or hostile model reply becomes a value
the gate refuses, instead of an exception or a guess.

## Policy gate (`PolicyGate.kt`)

Local, deterministic, no model, no network. Checks run in a fixed order and
**configuration is consulted last**, so no config can unlock an earlier refusal:

1. hard refusals (`UNKNOWN`)
2. origin — a proposal from `WORLD` never runs
3. freshness — a plan on a stale observation is dropped
4. the configured action allowlist
5. package scope
6. per-action checks (URL shape, password field, length)

Stable denial codes for tests and journal: `unknown-action`,
`untrusted-origin`, `stale-observation`, `not-allowlisted`, `blocked-package`,
`package-not-allowlisted`, `bad-url`, `password-field`, `empty-value`,
`too-long`, `no-package`, `user-declined`.

**Packages are an allowlist first.** A blocklist of sensitive apps is unbounded
— every banking app not on the list stays readable and the list can never be
complete. `PackagePolicy.allowedPackages` is the real control;
`DEFAULT_BLOCKED` (credential stores, authenticators, settings, installer, OEM
security apps) is a second barrier against a mistake in the allowlist. This
answers the Gemini handover item on extending `BLOCKED_PACKAGES`: extending it
is worth doing and is done, but it is not the mechanism to rely on.

`isAllowedUrl()` is stricter than a scheme check: case-insensitive scheme, no
user info (kills `https://real.example@evil.example`), no non-default port, and
**no IP literal at all** — v4 or v6, in any notation. An earlier version
enumerated private ranges and let `[0:0:0:0:0:0:0:1]`, `[::ffff:127.0.0.1]` and
`[fd00::1]` through. Refusing literals outright has no false negatives to keep
correct, and a user agent has no business being pointed at a bare address at
this stage. Single-label hosts (`https://router/`) and the local and reserved
suffixes (`.local`, `.localhost`, `.internal`, `.lan`, `.home`, `.home.arpa`,
`.test`, `.invalid`) are refused too, because they resolve inside the local
network or are reserved from public use.

**Refuse by the shape of a name, not by a pattern over its digits.** The
numeric refusal used to be a regex of `\d{1,3}` per octet. That looked
equivalent to "no IPv4 literal" and was not: it has to know how wide an octet
may be *written*, and a zero-padded one is wider. `0177.0.0.1`,
`0000.0.0.1`, `0010.0.0.1`, `127.0.0.0001` and `0010.0010.0010.0010` all passed
that regex, and `java.net.URI` hands every one of them back as a host. Measured
on one machine, the same string resolves to different addresses depending on who
resolves it — `getaddrinfo` reads `0177.0.0.1` as `127.0.0.1`, Java's
`InetAddress` reads it as `177.0.0.1`, and `127.0.0.0001` is loopback to both.
The core cannot know which resolver the Android layer will end up using, which
is the *same* argument that made this function refuse literals outright instead
of enumerating ranges. The rule now is that **the last label of a domain name
begins with a letter**; no spelling of an IPv4 address does, in any base or
padding, so one rule covers every notation and there is no width left to get
wrong.

**A blocklist entry covers the name and everything under it.** `blockedHosts`
used to compare for exact equality against an unnormalised entry, so an entry
for `tracker.example` still allowed `www.tracker.example` — the form most sites
actually serve — and an entry written `tracker.example.`, `.tracker.example` or
with a stray space matched nothing at all. Entries are now normalised exactly
like the host (trimmed, lowercased, outer dots stripped) and match the name or
any subdomain of it. The leading dot is the boundary that keeps `evil.example`
from also blocking `notevil.example`; a blank entry is dropped rather than
matched, so a stray comma in a config file cannot refuse every host. A blocklist
line that silently covers nothing is worse than no line, because it reads as
protection.

**One URL check, in the core.** `ActionPolicy.isHttps` in `Planner.kt` is a call
onto `isAllowedUrl`. Before that it was a second implementation, and the two had
drifted the same way the two prefix tables had: the UI carried a label-based
host rule, the core a regex over octets, and they disagreed on `0177.0.0.1`,
`127.0.0.0001`, `host.internal`, `nas.lan`, `box.home`, `router.home.arpa`,
`x.test` and `y.invalid`. On every one of those the **core** was the lenient
side — the wrong way round, because the UI path ends at a confirmation button
while the core path is what the bounded multi-step loop asks.

> **This is a lexical check, not network isolation.** An ordinary domain name
> can resolve to `127.0.0.1` or to a private address and nothing here would
> notice. Real isolation needs DNS resolution and address classification at
> connect time, in the Android networking layer. Do not cite this function as
> proof that the agent cannot reach the local network.

Nothing that leaves the app is ever auto-approvable: `NEVER_AUTO_APPROVABLE`
covers SEARCH, OPEN_URL, SHOW_MAP, CLICK_NODE, INPUT_TEXT. Typing into a
password field is refused with no configuration path around it.

## Multi-step run (`AgentRun.kt`)

Finish passes through the gate like every other action, so a proposal that the
gate would refuse cannot end the run and report success.

Bounded and cancellable. There is deliberately **no loop inside the core** — it
returns one `StepDecision` at a time and waits to be called again, because the
user has to be able to approve, stop and see what happened between steps. A loop
in here would either block the UI or make the stop button advisory.

`RunBudget`: `maxSteps` (8), `maxWallClockMillis` (120s), `maxRetriesPerStep`
(2), `maxConsecutiveFailures` (2). All finite, all tested.

`StepDecision`: `NeedsApproval` | `AutoRun` | `Refused` | `Continue` | `Retry` |
`Finished`.

**Cancellation uses a flag and an epoch counter.** `cancel()` bumps the epoch; a
result that was already in flight arrives with the old epoch and is discarded
instead of being applied to a run the user has ended. Callers that execute
asynchronously must capture `currentEpoch` before starting and pass it to
`recordOutcome`. This generalises the `generation` ticket `MainActivity` already
uses correctly for its dialog.

Error handling: `Retryable` is retried up to the budget, then becomes
`Permanent`; consecutive failures (including gate denials and declined
approvals) abort the run, so a model that keeps proposing refused actions cannot
spin. Success resets the streak.

Every decision goes to a `Journal`. `InMemoryJournal` for tests, `FileJournal`
for the app.

`FileJournal` is append-only, one tab-separated record per line. Line-based
rather than JSON because an audit trail is read by people under time pressure
and by `grep`, and because a truncated write costs the last line instead of the
whole file. Tabs, newlines and control characters in a field are escaped, so a
crafted detail string cannot forge a record. Details are capped at 300
characters and the file rotates at 256 KB, keeping exactly one previous
generation.

Two rules about what goes in it:

- **Verdicts, not content.** The run journals the injection verdict and the
  denial code, never the text they came from. A log that mirrors every screen
  the agent read is a password file with extra steps. There is a test for this
  (`theJournalRecordsVerdictsNotScreenContent`).
- **A failed write never takes the run down.** I/O errors go to the `onError`
  callback; `append` does not throw. The callback runs after the journal lock
  is released, because the run journals while holding its terminal lock and the
  two locks must never be taken in opposite orders.
- **Rotation and append are one operation.** The run is used from a worker
  thread plus a UI thread that may cancel, and cancelling journals, so two
  threads do reach `append`. Unserialised, both could pass the size check, one
  could rename the file away and the other's rename could then fail with the
  source briefly absent — its `delete()` fallback would remove a file the first
  thread had already written a record into, losing exactly the record that
  matters most. The lock covers the whole rotate-plus-write and `readLines`,
  and it is reentrant because a journal-driven `cancel()` journals again on the
  same thread. Scope note: this serialises one journal instance in one process.
  It is not a claim that the rest of the core is thread-safe.

## Providers (`Providers.kt`, `MiniJson.kt`)

`ProviderRole` decides the origin of a reply, so a provider cannot be wired up
more trusted than its role:

- `PLANNER` → `Origin.MODEL`. May propose actions.
- `RESEARCHER` → `Origin.WORLD`. **Perplexity and anything like it.** A research
  answer is web content with a model paraphrasing it, so it is material, never a
  plan. `ActionParser` refuses a researcher reply by construction; use
  `ResearchIntake.toObservation()`, which runs it through the injection scanner
  like any page text.

`MiniJson` accepts exactly one shape: a single flat object with string values.
Nested objects, arrays, numbers, booleans, null, duplicate keys and raw control
characters are rejected, not coerced. It exists instead of `org.json` because
`org.json` is Android-only, which would put the parser out of reach of the
tests that have to prove a malformed reply is refused — and because a full
parser accepts far more shapes than this protocol needs.

`PlannerChain` asks the **local planner first**, on purpose: a deterministic
parser that handles the task costs nothing, leaks nothing and cannot be talked
out of its answer. Without `cloudConsent` nothing leaves the device.

### Contract for whoever writes the network adapter

Not enforceable by the compiler, so it is review's job:

- API key in a request **header** (`x-goog-api-key` for Gemini), never in the
  URL or query string, where it lands in proxy logs and crash reports.
- Key read from the keystore at call time, never written to a log or journal.
- Request body is exactly what `PromptBuilder` produced.
- The model ID is verified against the provider's model list, not taken from a
  handover note.
- A provider's own `requiresConfirmation` flag is never trusted. Approval is the
  gate's decision and the user's.

## Screen perception (`ScreenState.kt`) — the seam for Gemini (#2)

The accessibility service builds `ScreenNode` objects **directly in Kotlin**.
There is deliberately no JSON parser between the service and the core: putting
one between two components of the same app adds attack surface for nothing.
JSON appears only at the end, when `ScreenSerializer` writes a prompt.

```kotlin
val snapshot = ScreenSnapshot(
    packageName = root.packageName.toString(),
    nodes = nodes,                       // ScreenNode.masked(...) for isPassword
    capturedAtMillis = SystemClock.elapsedRealtime()
)

when (val intake = ScreenGuard.intake(snapshot, config.packages, run.runId, run.steps)) {
    is ScreenIntake.Accepted -> run.observe(intake.observation)   // journals the scan
    is ScreenIntake.Rejected -> status(intake.rejection.reason)
}
```

`ScreenGuard` checks the snapshot **after** the Android layer has done its own
masking, and refuses it when:

| Code | Meaning |
|---|---|
| `no-package` | snapshot without a package name |
| `blocked-package` | package on the blocklist |
| `package-not-allowlisted` | package not explicitly approved |
| `masking-failed` | a node marked `isMasked` still carries text or a description |

`masking-failed` rejects the **whole snapshot**, not the offending node. If
masking broke once in a pass, it may have broken elsewhere in the same pass.
This is a second barrier, not a replacement: masking `isPassword` nodes in the
service stays correct and necessary. Use `ScreenNode.masked(...)` so the
invariant holds by construction.

Serialisation keeps a masked node's **position and nothing else**, so a planner
can say "the password field is here" without ever seeing the content. Size
limits (`DEFAULT_MAX_BYTES` 4096, `MAX_NODES` 120, `MAX_TEXT_PER_NODE` 200) are
part of the security story: an oversized screen dump pushes the real
instructions out of a model's context, which is a cheap way to make a planner
forget its rules. Oversized screens are truncated with a `"truncated": n` marker
rather than dropped.

Screen content is `Origin.WORLD` and goes through the injection scanner like
page text — an app's own labels are no more trustworthy than a web page's. It
is scanned twice: once as the fields the app reported, once as the JSON that
reaches the prompt, with the findings unioned. A node id and class name are
scanned too, because a masked node is serialized with nothing else. A pattern
in a node that the size cap later drops is still reported: it was on screen,
and a tripwire that only fires on what survived our own truncation reports the
cap rather than the attempt.

`GateContext.currentPackage` must be the package actually in the foreground at
decision time, not when the observation was taken. The staleness check covers
the gap but cannot see a package switch on its own.

## For ChatGPT (#3)

Wiring order: `TaskParser` or `PlannerChain` → `Proposal` → `AgentRun.evaluate`
→ `StepDecision`. Show `NeedsApproval` in the existing dialog; `Refused` is a
status line plus a journal entry, not a crash. `cancel()` behind the Stopp
button.

`PolicyConfig.milestone01()` matches what ships today. `milestone03()` adds
`READ_SCREEN` for an explicit package list. Writing actions need a new config
and a review, not a flag flip.

## Relationship to PR #3

PR #3 hardens `Planner.kt` along the same findings this core was built on, and
the two agree: typed results instead of exceptions, case-insensitive prefixes,
bounded payloads, unknown proposals refused locally.

They overlapped in two places, and both are now consolidated onto the core
since PR #3 merged: `LocalPlanner` is an adapter over `TaskParser` (no second
prefix table), and `ActionPolicy.isHttps` is a call onto
`PolicyGate.isAllowedUrl` (no second URL check). In both cases the duplicates
had already drifted by the time they were merged, which is the argument for not
keeping a second copy of a check that decides what the agent may do.

Review notes on PR #3 are in the PR itself.
