# Doorman (AndroidUsageControl) — Antigravity Session Rules

These rules apply automatically to Antigravity sessions working in Doorman (`MetaCoding-io/AndroidUsageControl`).

- **Project Manager & Backlog:** Activate **`doorman-project-manager`** (`.agents/skills/doorman-project-manager/SKILL.md`) when triaging features/ideas, planning parallel work across disjoint module lanes, or updating the backlog.
- **Coding & Verification Workflow:** Activate **`doorman-agent-workflow`** (`.agents/skills/doorman-agent-workflow/SKILL.md`) when implementing tasks, running Gradle verification, or merging branches.

## Unified Backlog & `.meta/` System

- **Single source of truth:** [`.meta/backlog.json`](.meta/backlog.json) tracks feature ideas, bugs, and milestone follow-ups (`P0`–`P3`) mapped to parallel module lanes.
- **Generated views:** [`.meta/MANAGER.md`](.meta/MANAGER.md) and [`.meta/dashboard.html`](.meta/dashboard.html) are generated — do not hand-edit them. Regenerate with:
  ```bash
  python3 scripts/render_backlog.py           # local render
  python3 scripts/render_backlog.py --sync-gh # sync GitHub issues + render
  python3 scripts/render_backlog.py --check   # verify generated files are fresh
  ```
- **Worker branch rule:** Never edit `.meta/backlog.json`, `.meta/MANAGER.md`, or `.meta/dashboard.html` on feature branches (`agent/<slug>`). Only the manager/merge step on the integration branch updates them.
- **Release bump intent:** Stored in [`.meta/release.json`](.meta/release.json) (`"bump": "patch"|"minor"|"major"`, optional `"target_version"`).

## Key Architectural Invariants

- See [`.gsd/DECISIONS.md`](.gsd/DECISIONS.md) and [`.gsd/REQUIREMENTS.md`](.gsd/REQUIREMENTS.md).
- **Local-first (D014):** No accounts, no push, Room storage on-device. Only `service-bridge` may hold `INTERNET`, strictly opt-in.
- **App identity (D010):** User-facing app name is **Doorman**; `applicationId` stays `com.usagecontrol` and Kotlin packages are not renamed.
