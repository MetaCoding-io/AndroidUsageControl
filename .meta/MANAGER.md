# Doorman — AI Project Manager & Unified Backlog

> **Generated file — do not hand-edit.** Source of truth: [`.meta/backlog.json`](backlog.json).  
> Regenerate with `python3 scripts/render_backlog.py` (or `--sync-gh` to sync GitHub Issues).  
> Interactive HTML view: [`.meta/dashboard.html`](dashboard.html)

## Status Snapshot

| Metric | Value | Notes |
|---|---|---|
| **GSD Milestones** | **1 / 7** (14%) | Active milestone tracked in `.gsd/STATE.md` |
| **App Version & Releases** | **v0.1.0** (last tag: `none`, GH Releases: `0`, next: `bump=minor`) | Resolve M008 validation and proceed through M009 (Modes & SemPKM bridge) toward v1.0 |
| **Active Backlog Items** | **5** active · **0** in progress · **0** done | P0: 0, P1: 3, P2: 1, P3: 1 |
| **Tracked Open GitHub Issues** | **0** | Just-in-time issues opened when dispatching unfiled items |
| **Unmerged Remote Branches** | **0** | Tracked in `.meta/backlog.json` |
| **Last Synced** | `2026-12-13` | Integration: `main` · Prod: `main` |

## Parallel Execution Lanes

Dispatch at most **one active agent branch/worktree per lane** to avoid merge conflicts. Workers never edit `.meta/backlog.json`, `MANAGER.md`, or `dashboard.html` on feature branches — only the manager/merge step updates them on the integration branch.

| Lane | State | File Ownership | Active Queue | Top Next Candidates |
|---|---|---|---|---|
| `core-data` | 🟢 Free | core/core-common/, core/core-model/, core/core-database/, core/core-rules/ | 0 | — |
| `core-ui` | 🟢 Free | core/core-ui/, app/ navigation, theme, M3 Expressive tokens | 0 | — |
| `notif-service` | 🟢 Free | service/service-notification/, tools/reply-probe/ (NLS, mirroring, batching, decay, RemoteInput) | 1 | — |
| `notif-ui` | 🟢 Free | feature/feature-notifications/, feature/feature-rules/, feature/feature-learning/ | 1 | `P2` IDEA-001: Attachable notification actions & workflows (gestures / me |
| `screentime-modes` | 🟢 Free | feature/feature-screentime/, feature/feature-lockcontrol/, service/service-usage/, service/service-context/ | 1 | `P1` M009 / R005-R006: M009 S01-S02: Modes (AutomaticZenRule + context) and pause |
| `sempkm-bridge` | 🟢 Free | service/service-bridge/ (opt-in INTERNET module: context push, persona switches, workflow targets) | 1 | `P1` M009 / R017: M009 S03: Opt-in service-bridge module for SemPKM context  |
| `onboarding-settings` | 🟢 Free | feature/feature-onboarding/, feature/feature-settings/ | 0 | — |
| `docs-qa` | 🟢 Free | docs/, .maestro/, .gsd/, README.md, PROJECT.md | 1 | `P1` M008: Resolve M008 (v0.4 Lanes) milestone validation attention i |

## Prioritized Backlog

### P0 — Fix Now (Blockers, Crashes & Validation Gates) (0)

_No active items._

### P1 — Active Milestone & High-ROI Core Capabilities (3)

| Status | Ref | Lane | Item | Next Action |
|---|---|---|---|---|
| ⚪ Open | `M008` | `docs-qa` | **Resolve M008 (v0.4 Lanes) milestone validation attention items** | Inspect 08-VALIDATION.md and re-run milestone validation |
| ⚪ Open | `M009 / R005-R006` | `screentime-modes` | **M009 S01-S02: Modes (AutomaticZenRule + context) and pause-before-open screen-time friction** | Start after M008 validation passes |
| ⚪ Open | `M009 / R017` | `sempkm-bridge` | **M009 S03: Opt-in service-bridge module for SemPKM context push & persona switches** | Design service-bridge module boundary after M009 S01 |

### P2 — Planned Features, Workflows & Polish (1)

| Status | Ref | Lane | Item | Next Action |
|---|---|---|---|---|
| ⚪ Open | `IDEA-001` | `notif-ui` | **Attachable notification actions & workflows (gestures / menu items: send to friend, AI bot, SemPKM inbox)** | Design action/workflow schema (triggers, swipe/menu bindings, local Share Intents vs opt-in SemPKM/AI bridge targets) |

### P3 — Future Milestones & Strategic Bets (1)

| Status | Ref | Lane | Item | Next Action |
|---|---|---|---|---|
| ⏸ Deferred | `R015` | `notif-service` | **Third-party mirrored notification reply matrix (Gmail, WhatsApp, Signal, Telegram, Slack)** | Revisit in post-M009 device testing pass |

## Workflow & Mandatory Definition of Done

1. **Dispatch:** Pick items in disjoint `lane`s, open a GitHub issue (just-in-time) if unfiled, label `status:in-progress`, and work on an isolated branch/worktree (`agent/<slug>`).
2. **Docs & Architecture Sync (Required):** Update applicable docs (`docs/`, `PROJECT.md`, `.gsd/CODEBASE.md`, `.gsd/REQUIREMENTS.md`) in the same branch.
3. **Build & Verification Gate (Required):** Run `./gradlew testDebugUnitTest` (and `./gradlew assembleDebug` / Maestro or emulator UAT flows for UI & service changes) before merging.
4. **Closeout:** Merge `--no-ff` into the integration branch, close the GitHub issue with a structured summary (Changes, Docs Updated, Verification), then update `.meta/backlog.json` and run `python3 scripts/render_backlog.py --sync-gh`.
