<div align="center">

# FixCampus · 校园报修管理平台

**面向高校后勤报修场景的全栈 Web / PWA 应用**

三角色权限隔离 · 悲观行锁与持久化幂等 · 零外依 EXIF 净化 · Docker 一键编排

[![CI](https://github.com/lifuxiaojiedegou/FixCampus-Showcase/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/lifuxiaojiedegou/FixCampus-Showcase/actions/workflows/ci.yml)
[![Java 25 + Spring Boot 3.5](https://img.shields.io/badge/Backend-Java%2025%20%2B%20Spring%20Boot%203.5-6DB33F?logo=springboot&logoColor=white)](pom.xml)
[![React 19 + PWA](https://img.shields.io/badge/Frontend-React%2019%20%2B%20TypeScript%20%2B%20PWA-61DAFB?logo=react&logoColor=black)](frontend/package.json)
[![Tests](https://img.shields.io/badge/Tests-458%20Backend%20%2B%20160%20Frontend-2EA043)](.github/workflows/ci.yml)
[![JaCoCo Line Coverage](https://img.shields.io/badge/JaCoCo%20Line-95.05%25-2EA043)](docs/se/03-TEST-PLAN-AND-REPORT.md)
[![历史本机基准](https://img.shields.io/badge/Historical%20100K%20Pagination-P95%20%E2%86%9368%25-2EA043)](docs/benchmark.md)
[![Docker Compose](https://img.shields.io/badge/Deploy-Docker%20Compose-2496ED?logo=docker&logoColor=white)](docker-compose.yml)

[English](README.md) | **简体中文**

[系统架构](#系统架构) · [工程难点与方案](#工程难点与方案) · [界面预览](#界面预览) · [技术栈与验证](#技术栈与验证) · [本地运行](#本地运行) · [项目文档](#项目文档)

</div>

---

> **项目定位**：完整覆盖**学生提交报修与传图 → 管理员统计与派单 → 维修人员接单处理与传完工照 → 学生收到站内通知并确认完成**的三角色业务闭环，重点打磨并发状态机、SQL 深分页性能、纵深安全、事务化附件存储与端到端自动化验证。

---

## 系统架构

```mermaid
flowchart LR
    WEB["React 19 · TypeScript · 最小 PWA"] --> API["同源 REST /api/v1"]
    API --> SEC["Spring Security · Session · CSRF · Origin · 限流"]
    SEC --> READ["JDBC 只读路径 · 深分页 / 统计聚合 / 通知读取"]
    SEC --> WRITE["Spring 事务写路径 · JPA 工单与事件 / JDBC 幂等、通知与附件元数据"]
    READ --> DB[("MySQL 8.4 · Flyway V1~V6 六表")]
    WRITE --> DB
    WRITE --> FS[("托管附件目录 · PNG/JPEG 无 EXIF")]
```

> 完整分层架构图、三角色状态机与关键时序图见 [系统架构图与时序图](docs/portfolio/SYSTEM-DIAGRAMS.md)。

---

## 工程难点与方案

相比常规增删改查示例，FixCampus 围绕真实生产环境中的 5 类高频故障场景设计并验证了对应工程方案：

| 真实工程痛点 | 常规 CRUD 示例的做法 | FixCampus 实测落地与验证 |
| :--- | :--- | :--- |
| **弱网重试导致重复建单** | 前端仅禁用按钮，网络超时重试仍写入脏数据 | 持久化 `Idempotency-Key` 唯一键与请求指纹校验，同键并发安全回放原工单，支持断网恢复与 401 草稿保留 |
| **并发派单 / 撤销状态覆盖** | 普通读改写更新状态，无锁保护易互相覆盖 | 六状态单向机均在 `@Transactional` 中加 `PESSIMISTIC_WRITE` 悲观行锁与 `3s` 短锁超时（区分 `409` 状态冲突与 `503` 锁超时），并以 `@Transactional(MANDATORY)` 同事务写入幂等站内通知 |
| **10 万级工单深分页性能退化** | 直接 `SELECT * ... LIMIT offset, 20` 触发海量回表 | 使用联合覆盖索引与延迟关联优化分页。MySQL 8.4 历史本机基准测得，10 万条工单的管理员无筛选末页 **P95 从 123.02 ms 降至 39.88 ms（-68%）**。 [基准报告](docs/benchmark.md) |
| **附件伪造、EXIF 泄露与孤儿文件** | 仅校验后缀名直接落盘，事务回滚后残留垃圾文件 | 纯 JDK `ImageIO` 校验 PNG/JPEG 魔数与像素上限，解码剥离 EXIF 重编码落盘。Linux POSIX `0700` 私有目录守卫与事务提交/回滚回调负责文件保护和清理。64 MiB 配额按数据库登记的附件字节数计算。 |
| **跨角色越权与资源枚举** | 仅前端隐藏菜单，改 URL ID 即可查看他人工单 | Spring Security 服务端 Session（`HttpOnly`/`SameSite=Lax`）、CSRF 与同源 `Origin` 校验、路由限流（`429`）；跨角色返回 `403`，越权访问他人工单/附件/通知统一返回 `404` |

---

## 界面预览

以下截图采自本机隔离 MySQL 8.4 + React 生产构建运行环境（账号与工单均为测试数据）：

| 统一登录入口 | 学生新建报修单 |
| --- | --- |
| ![统一登录入口](docs/portfolio/screenshots/web-login.png) | ![学生新建报修表单](docs/portfolio/screenshots/web-student-create-order.png) |

| 管理员多状态工单工作台 | 学生站内通知中心与未读角标 |
| --- | --- |
| ![管理员工单列表工作台](docs/portfolio/screenshots/web-admin-workbench.png) | ![学生站内通知中心与未读角标](docs/portfolio/screenshots/web-student-notifications.png) |

| 学生工单详情与故障图片附件 | 维修人员完工结果与双角色附件 |
| --- | --- |
| ![学生工单详情与故障图片附件](docs/portfolio/screenshots/web-student-order-attachment.png) | ![维修人员完工结果与双角色附件](docs/portfolio/screenshots/web-worker-repair-attachment.png) |

### 管理员统计概览与两类独立耗时

![管理员统计概览与状态分类分布](docs/portfolio/screenshots/web-admin-statistics.png)

---

## 技术栈与验证

| 层级 | 技术选型与架构要点 |
| :--- | :--- |
| **前端** | React 19 · TypeScript · Vite · CSS Modules · 最小 PWA（Service Worker 仅预缓存静态应用壳，业务 API 始终走网络） |
| **后端** | Java 25 · Spring Boot 3.5 · Spring Security · Spring Data JPA / JDBC · 纯 JDK `ImageIO` |
| **数据库与迁移** | MySQL 8.4 · Flyway（`V1～V6` 六表模型，DDL 迁移账号与 DML 业务账号权限分离） |
| **容器与代理** | Docker Compose 三容器编排（MySQL 8.4 + 非 root 后端容器 + Nginx 同源反代） |

以下三项作业由当前工作流执行，触发条件包括以 `main` 为目标的 PR 和推送到 `main`。 [GitHub Actions CI](.github/workflows/ci.yml)

| CI 作业 | 验证范围 | 实测结果 |
| :--- | :--- | :--- |
| **`Maven / MySQL`** | JDK 25 + 隔离 MySQL 8.4.11 容器全量单元/集成测试与 JaCoCo 覆盖率 | **458 / 458 通过**；行覆盖 **95.05%**（`1595/1678`） |
| **`Frontend / Checks`** | TypeScript 严格检查、ESLint（0 warnings）、Prettier、Vitest、静态禁外网校验与生产构建 | **160 / 160 通过**（0 错误 / 0 告警） |
| **`Docker / Compose Smoke`** | 三容器构建、健康检查、学生登录、幂等建单、真实 PNG 附件落盘与管理员统计聚合 | **全链路端到端通过** |

---

## 本地运行

### 方式一：Docker Compose 一键启动（跨平台推荐，无需本机安装 JDK / Node / MySQL）

```bash
cp .env.example .env    # 按下方规则替换 .env 中的所有 REPLACE_WITH_* 占位值。
docker compose up --build
```

- MySQL 初始化脚本会拒绝 `FIXCAMPUS_DB_PASSWORD` 和 `FIXCAMPUS_MIGRATION_PASSWORD` 中的单引号（`'`）和反斜杠（`\`）。 [`docker/mysql-init/01-init.sh`](docker/mysql-init/01-init.sh)
- `student01`、`admin01`、`worker01` 三个演示账号的密码各为 8～64 个字符，且必须互不相同。

等待容器就绪后访问 `http://127.0.0.1:5173/app/`，使用任一演示账号和 `.env` 中设置的密码登录。停止并清空演示数据：`docker compose down -v`。

### 方式二：本机原生运行 / 纯前端 Mock

- **本机完整全栈运行（JDK 25 + Node 24 + MySQL 8.4）**：详见 [Web/PWA 启动与接口指南](docs/portfolio/WEB-DEMO.md)（支持 `scripts/run-web-slice.ps1` 自动执行 Flyway `V1～V6` 与预置演示账号初始化）。
- **离线纯前端预览（无需数据库）**：进入 `frontend/` 执行 `npm ci --ignore-scripts --no-audit --no-fund` 后运行 `npm run dev:mock`。

---

## 项目文档

- **架构与设计**：[系统架构与六表数据模型](docs/technical/ARCHITECTURE.md) · [系统架构图与时序图](docs/portfolio/SYSTEM-DIAGRAMS.md) · [工程设计说明](docs/portfolio/ENGINEERING-STORY.md) · [实现与测试索引](docs/technical/IMPLEMENTATION.md) · [深分页性能基准](docs/benchmark.md)
- **软件工程文档**：[需求规格说明书](docs/se/01-REQUIREMENTS-SPECIFICATION.md) · [概要与详细设计](docs/se/02-SYSTEM-AND-DATABASE-DESIGN.md) · [测试计划与报告](docs/se/03-TEST-PLAN-AND-REPORT.md) · [用户与部署手册](docs/se/04-USER-AND-DEPLOYMENT-MANUAL.md) · [开发过程与迭代总结](docs/se/05-DEVELOPMENT-PROCESS-AND-ITERATION-LOG.md)
- **运行与许可**：[本地运行与全量测试指南](docs/technical/LOCAL-RUN.md) · [前端说明](frontend/README.md) · [第三方许可](docs/technical/THIRD-PARTY.md)
