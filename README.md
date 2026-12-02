<div align="center">

# FixCampus

**Full-Stack Campus Repair Management Platform (Web / PWA)**

3-Role Access Isolation · Pessimistic Row Locking & Persistent Idempotency · Zero-Dep EXIF Stripping · Docker Compose

[![CI](https://github.com/lifuxiaojiedegou/FixCampus-Showcase/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/lifuxiaojiedegou/FixCampus-Showcase/actions/workflows/ci.yml)
[![Java 25 + Spring Boot 3.5](https://img.shields.io/badge/Backend-Java%2025%20%2B%20Spring%20Boot%203.5-6DB33F?logo=springboot&logoColor=white)](pom.xml)
[![React 19 + PWA](https://img.shields.io/badge/Frontend-React%2019%20%2B%20TypeScript%20%2B%20PWA-61DAFB?logo=react&logoColor=black)](frontend/package.json)
[![Tests](https://img.shields.io/badge/Tests-458%20Backend%20%2B%20160%20Frontend-2EA043)](.github/workflows/ci.yml)
[![JaCoCo Line Coverage](https://img.shields.io/badge/JaCoCo%20Line-95.05%25-2EA043)](docs/se/03-TEST-PLAN-AND-REPORT.md)
[![Historical Local Benchmark](https://img.shields.io/badge/Historical%20100K%20Pagination-P95%20%E2%86%9368%25-2EA043)](docs/benchmark.md)
[![Docker Compose](https://img.shields.io/badge/Deploy-Docker%20Compose-2496ED?logo=docker&logoColor=white)](docker-compose.yml)

**English** | [简体中文](README.zh-CN.md)

[Architecture](#system-architecture) · [Engineering Highlights](#why-this-design) · [UI Previews](#ui-previews) · [Tech Stack & CI](#tech-stack-and-verification) · [Quick Start](#quick-start) · [Documentation](#documentation)

</div>

---

> **Overview**: An end-to-end campus facility repair workflow platform supporting **Student submission & photo upload → Admin triage, analytics & assignment → Worker repair & completion photo → Student in-app notification & confirmation**, built with strict concurrency control, reproducible SQL performance tuning, defense-in-depth security, transactional file storage, and 3-job automated CI.

---

## System Architecture

```mermaid
flowchart LR
    WEB["React 19 · TypeScript · Minimal PWA"] --> API["Same-Origin REST /api/v1"]
    API --> SEC["Spring Security · Session · CSRF · Origin · Rate Limit"]
    SEC --> READ["JDBC Read Path · Deep Pagination / Analytics / Notifications"]
    SEC --> WRITE["Spring Transactional Write Path · JPA Orders & Events / JDBC Idempotency, Notifications & Attachment Metadata"]
    READ --> DB[("MySQL 8.4 · Flyway V1–V6 Schema")]
    WRITE --> DB
    WRITE --> FS[("Managed Attachment Dir · EXIF-Stripped PNG/JPEG")]
```

> Full layered architecture, 3-role state machine, and sequence diagrams: [SYSTEM-DIAGRAMS.md](docs/portfolio/SYSTEM-DIAGRAMS.md).

---

## Why This Design?

Rather than stopping at basic CRUD, FixCampus addresses five common production failure modes with verifiable implementations:

| Production Failure Mode | Typical CRUD Demo | FixCampus Implementation & Verified Result |
| :--- | :--- | :--- |
| **Duplicate orders on flaky retries** | Disables submit button in UI only; network retry creates duplicates | Persistent `Idempotency-Key` unique constraint + request fingerprint verification; safely replays the original order and preserves unsaved drafts on `401` |
| **Concurrent assign / cancel races** | Plain read-modify-write updates overwrite state silently | Strict 6-state machine protected by `@Transactional` + `PESSIMISTIC_WRITE` row locks and `3s` lock timeout (mapping `409` state conflict vs. `503` lock timeout), plus `@Transactional(MANDATORY)` idempotent notifications |
| **Deep-offset pagination slowdown** | `SELECT * ... LIMIT offset, 20` causes massive clustered-index lookups | A composite covering index and deferred join reduced P95 latency (**123.02 ms → 39.88 ms (-68%)**) for the unfiltered admin last page on 100K orders in a [historical local MySQL 8.4 benchmark](docs/benchmark.md). |
| **Spoofed uploads, EXIF leaks & orphan files** | Checks file extension only; leaves orphan files on DB rollback | Pure-JDK `ImageIO` magic-byte & pixel-bound validation, decode + EXIF-stripped re-encoding, Linux POSIX `0700` directory guard, and transaction commit/rollback cleanup callbacks. The 64 MiB quota tracks DB-registered attachment bytes. |
| **Cross-role IDOR & resource enumeration** | Hides UI buttons only; modifying URL IDs leaks other users' data | Spring Security server-side sessions (`HttpOnly`/`SameSite=Lax`), CSRF & `Origin` checks, per-route rate limiting (`429`), `403` for cross-role routes, and unified `404` anti-enumeration for unauthorized orders/attachments/notifications |

---

## UI Previews

Captured from a clean isolated MySQL 8.4 + React production build environment (synthetic demo accounts & orders):

| Unified Login | Student Order Creation |
| --- | --- |
| ![Unified Login](docs/portfolio/screenshots/web-login.png) | ![Student Order Creation](docs/portfolio/screenshots/web-student-create-order.png) |

| Admin Multi-Status Workbench | Student Notification Center |
| --- | --- |
| ![Admin Workbench](docs/portfolio/screenshots/web-admin-workbench.png) | ![Student Notifications](docs/portfolio/screenshots/web-student-notifications.png) |

| Student Order Detail & Attachment | Worker Repair Result & Dual Attachments |
| --- | --- |
| ![Student Order Attachment](docs/portfolio/screenshots/web-student-order-attachment.png) | ![Worker Repair Attachment](docs/portfolio/screenshots/web-worker-repair-attachment.png) |

### Admin Operations Analytics & Dual Resolution-Time Metrics

![Admin Statistics Dashboard](docs/portfolio/screenshots/web-admin-statistics.png)

---

## Tech Stack and Verification

| Layer | Technology & Engineering Choices |
| :--- | :--- |
| **Frontend** | React 19 · TypeScript · Vite · CSS Modules · Minimal PWA (Service Worker precaches static app shell only; API requests remain network-only) |
| **Backend** | Java 25 · Spring Boot 3.5 · Spring Security · Spring Data JPA / JDBC · Pure-JDK `ImageIO` |
| **Database & Migrations** | MySQL 8.4 · Flyway (`V1–V6` 6-table schema with separated DDL migration and DML application accounts) |
| **Container & Proxy** | 3-service Docker Compose stack (MySQL 8.4 + non-root Java backend + Nginx same-origin reverse proxy) |

The three jobs below run on pull requests targeting `main` and pushes to `main` via the current [GitHub Actions CI workflow](.github/workflows/ci.yml).

| CI Job | Scope | Verified Result |
| :--- | :--- | :--- |
| **`Maven / MySQL`** | Full unit & integration suite on JDK 25 + isolated MySQL 8.4.11 container with JaCoCo coverage | **458 / 458 passed**; **95.05%** line coverage (`1595/1678`) |
| **`Frontend / Checks`** | Strict TypeScript, ESLint (0 warnings), Prettier, Vitest, static no-external-origin check, production build | **160 / 160 passed** (0 errors / 0 warnings) |
| **`Docker / Compose Smoke`** | 3-container build, health checks, login, idempotent order creation, live PNG attachment upload, admin analytics | **End-to-end passed** |

---

## Quick Start

### Option 1: Docker Compose One-Command Stack (Recommended — no local JDK / Node / MySQL needed)

```bash
cp .env.example .env    # Replace all REPLACE_WITH_* placeholders using the password rules below.
docker compose up --build
```

- The MySQL init script rejects single quotes (`'`) and backslashes (`\`) in `FIXCAMPUS_DB_PASSWORD` and `FIXCAMPUS_MIGRATION_PASSWORD`. [`docker/mysql-init/01-init.sh`](docker/mysql-init/01-init.sh)
- Passwords for `student01`, `admin01`, and `worker01` must each be 8–64 characters long and mutually distinct.

Once healthy, open `http://127.0.0.1:5173/app/` and sign in with a seeded demo account using the password configured in `.env`. To stop and wipe demo volumes: `docker compose down -v`.

### Option 2: Native Local Run / Offline Frontend Mock

- **Full local stack (JDK 25 + Node 24 + MySQL 8.4)**: See [WEB-DEMO.md](docs/portfolio/WEB-DEMO.md) (`scripts/run-web-slice.ps1` runs Flyway `V1–V6` and demo seeding automatically).
- **Offline frontend preview (no DB required)**: In `frontend/`, run `npm ci --ignore-scripts --no-audit --no-fund` then `npm run dev:mock`.

---

## Documentation

*(Technical and software engineering docs in `docs/` are written in Chinese for the original course deliverable.)*

- **Architecture & Benchmarks**: [ARCHITECTURE.md](docs/technical/ARCHITECTURE.md) · [SYSTEM-DIAGRAMS.md](docs/portfolio/SYSTEM-DIAGRAMS.md) · [ENGINEERING-STORY.md](docs/portfolio/ENGINEERING-STORY.md) · [IMPLEMENTATION.md](docs/technical/IMPLEMENTATION.md) · [benchmark.md](docs/benchmark.md)
- **Software Engineering Suite**: [01-SRS](docs/se/01-REQUIREMENTS-SPECIFICATION.md) · [02-Design](docs/se/02-SYSTEM-AND-DATABASE-DESIGN.md) · [03-Test Report](docs/se/03-TEST-PLAN-AND-REPORT.md) · [04-Deployment Manual](docs/se/04-USER-AND-DEPLOYMENT-MANUAL.md) · [05-Iteration Log](docs/se/05-DEVELOPMENT-PROCESS-AND-ITERATION-LOG.md)
- **Operations & Licenses**: [LOCAL-RUN.md](docs/technical/LOCAL-RUN.md) · [frontend/README.md](frontend/README.md) · [THIRD-PARTY.md](docs/technical/THIRD-PARTY.md)
