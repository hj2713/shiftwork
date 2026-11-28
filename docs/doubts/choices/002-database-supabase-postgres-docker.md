# 002 — Database: Supabase Postgres via Docker Compose

Status: Decided (`D-108`).

## Decision

- **Primary DB:** **Supabase Postgres via Docker Compose** + **Flyway SQL migrations**, accessed over standard JDBC (`DATABASE_URL` / `SPRING_DATASOURCE_URL`).
- **Raw logs & artifacts:** Stored on **local disk** behind a `StorageService` interface (swappable to S3 or Supabase Storage later), keeping DB rows lean.

## Why This Fits Shiftwork

- Shiftwork is a strongly consistent relational control plane: company boundaries (`ORG-01`), cycle-free org trees (`ORG-03`), atomic task locks (`RUN-02`), revision-bound approvals (`RUN-07`), and exact budget accounting (`RUN-11`).
- **Over SQLite:** Avoids single-writer lock contention (`SQLITE_BUSY`) and missing `FOR UPDATE` / `NUMERIC` / `LISTEN-NOTIFY` features once concurrent runs start.
- **Over MongoDB / DynamoDB / Cassandra:** Avoids awkward multi-entity joins, rigid single-table key design, and eventual consistency.
- **Easy future expansion:** Using standard Postgres/JDBC locally in Docker means moving to **hosted Supabase Postgres** (or RDS/Neon) later requires **zero code or schema rewrite**—only updating connection env vars.

## Current context

This records the original local development choice. The hosted product now plans to use Supabase for sign-in and Postgres, with private cloud storage as needed. Hosted setup requires migration and sign-in verification. [Current sign-in and storage plan](../../../backend/README.md#sign-in-and-storage)
