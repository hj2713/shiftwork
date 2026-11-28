# 001 — Multi-Agent Repo Isolation and Java vs. Go

Status: Decided (Java 21+ / Spring Boot for control plane).

## Core Principle: Control Plane vs. Execution Workspace

- **Control Plane (Shiftwork):** Manages companies, org charts, tasks, approvals, budgets, and live streams. Compiled once; mostly I/O-bound.
- **Execution Workspaces:** Where agents edit and build target projects. Build speed depends on the target repo's language and runner hardware, not Shiftwork's backend language.

## Decisions

1. **Code isolation (`RUN-05`):** **1 Project = 1 Git Repo**, **1 Task/Run = 1 isolated workspace** (`git worktree` + dedicated branch locally; ephemeral containers/clones if scaled to remote runners later). Never create a separate repo per agent or task.
2. **Backend language:** **Java (Spring Boot)** over Go—mature governance/DB/migration tooling and Java 21+ Virtual Threads handle concurrent SSE/I/O cleanly, while execution runners remain decoupled behind an adapter contract.

## Current context

This records the original Java/Go and worktree discussion. The worktree requirement was deferred. The fresh backend proposal is in the [backend guide](../../../backend/README.md#why-one-spring-boot-application).
