---
name: tracker-phase-planner
description: Break a planned Shiftwork feature into balanced, blocker-free `tracker/<feature>/phaseN.md` files for separate Backend and Frontend agents, with collapsible per-agent guides, self-contained phase recaps, and nested collapsible Coordination & Doubts. Use when the user asks to plan/divide a feature into tracker phase files or generate `tracker/<feature>/phase1.md`, `phase2.md`, etc.
---

# Tracker Phase Planner

Create a folder `tracker/<feature-slug>/` containing `README.md` (short index) and balanced `phase1.md`, `phase2.md`, ... files ready to hand directly to independent **Backend** and **Frontend** agents.

Before writing phase files, align on key architecture choices with the user (without prematurely eliminating viable options) and inspect `docs/planning/STATUS.md`, `docs/planning/DECISIONS.md`, and the relevant existing modules/migrations so starting pointers are accurate.

## Phase Sizing & Order

- Divide the feature into **moderate, consistent phases** (typically 3–5 features per phase—never tiny 1-feature files or overloaded mega-files).
- Order phases so **zero phase depends on a later phase**.
- Do **not** implement application code unless asked; your role here is planner/guide for the user and the two execution agents.

## Required Structure for Every `phaseN.md`

1. **Header & Goal:** Title, link to `README.md`, previous/next phase links, and a concise plain-English goal.
2. **Recap of Previous Phases (for `phase2.md`+):** Short self-contained bullet summary of prior phases so agents do **not** need to read earlier `phaseN.md` files.
3. **Agent Initial Context (Collapsible):**
   - `<details><summary>Backend Agent Initial Context ...</summary>...</details>`
   - `<details><summary>Frontend Agent Initial Context ...</summary>...</details>`
   - Give enough context (architecture rules, latest Flyway `V*` migration check, UI/design-skill checks, verification commands) that an agent handed *only* this file knows how to start right away.
4. **Functionalities (`Feature N.1`, `Feature N.2`, ...):**
   - **Visible top-level (for the human):** Keep raw code file names out of top-level prose. Clearly state:
     - What the company/user gets,
     - Key requirements and design decisions to remember,
     - Critical edge cases and anti-bug invariants so mistakes are avoided from day one.
   - **Collapsible per-agent guides (`<details>`):** Provide both a **Backend Agent Guide** and a **Frontend Agent Guide** for every functionality. Frame file paths and symbol names strictly as **non-strict starting pointers** and instruct agents to research the codebase and external specs freely.
5. **Phase N Exit Criteria:** Plain-English verifiable checklist before moving to the next phase.
6. **Coordination & Doubts (Nested Collapsibles):**
   - Include brief workflow rules (`OPEN` → `ANSWERED` → `COMPLETED`) so Backend, Frontend, and the Human can ask questions, align on contracts, and edit responses in place.
   - Include a summary table (`ID | Raised By | Ask Whom | One-Liner Summary | Status`).
   - Format each doubt with **both the doubt AND its solution collapsible**, leaving only a one-liner visible in each `<summary>`:

```markdown
<details>
<summary>[OPEN] P1-D01 — Short one-liner summary of the doubt</summary>

- **Raised By:** Backend · **Ask Whom:** Frontend / Human
- **Question / Context:** Full details here.

<details>
<summary>Solution / Answer (Click to expand)</summary>

- Confirmed contract, decision, or verification note here.

</details>

</details>
```
