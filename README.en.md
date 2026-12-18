# Xunlian (巡链) — Web Link Auditing & Quality Inspection Tool

[中文](README.md) | **English**

[![Verify](https://github.com/zangbigsea/xunlian/actions/workflows/verify.yml/badge.svg)](https://github.com/zangbigsea/xunlian/actions/workflows/verify.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
[![Java 17+](https://img.shields.io/badge/Java-17%2B-orange.svg)](pom.xml)
[![Release](https://img.shields.io/github/v/release/zangbigsea/xunlian?display_name=tag)](https://github.com/zangbigsea/xunlian/releases)

**Xunlian** is an open-source Java 17 desktop application for auditing authorized websites. It combines multi-threaded HTTP crawling with headless **Firefox 142 (WebDriver BiDi)** dynamic rendering to find broken links, XHR/fetch failures, sensitive pattern exposure, and Chinese typo/compliance issues—complete with durable checkpoints, scheduled scans, historical comparison, and offline searchable HTML/CSV reports.

---

## Authorized Use & Verification Notice

- **Authorized websites only**: Use Xunlian solely on websites you own or have explicit permission to audit. Respect site terms, rate limits, and access controls—do not bypass logins, CAPTCHAs, or security challenges.
- **Human verification required**: Automated findings (broken links, access warnings, sensitive patterns, and text issues) may contain false positives or incomplete coverage due to transient network errors, access restrictions, or dynamic page behavior. Always verify results before remediation or reporting.
- On startup, the application displays an authorized-use notice that must be accepted before entering the main window.

---

## Key Features

### 1. Multi-Site Crawling & Link Auditing
- **Batch scanning**: Audit single or multiple sites from manual input, TXT/CSV import, or a persistent site library with per-site crawl settings and subdirectory scoping.
- **Comprehensive failure detection**: Detects 404, 5xx, timeouts, DNS/SSL errors, redirect loops, and SNI handshake rejections (`unrecognized_name`) without silently downgrading explicit HTTPS URLs.
- **CSS & resource parsing**: Optional resource checking parses HTML tags, CSS `url(...)`, `@import`, `<style>` blocks, and inline styles, with customizable regex exclude rules (static assets excluded by default).
- **Delayed retry scheduling**: Handles rate limits (`Retry-After` seconds or HTTP dates) and transient errors via a timed retry queue without blocking active HTTP workers.

### 2. Dynamic Rendering & XHR/fetch Capture (Firefox 142 + BiDi)
- **SPA & interactive navigation**: Supports Vue/React dynamic rendering, tab switching, "Next page", and "Load more" pagination with loop/stability guards and configurable limits.
- **Access restriction review**: Automatically re-checks HTTP 412/430 or JS/Cookie challenge responses in Firefox 142 while preserving the original HTTP status as evidence. Visible CAPTCHA prompts are never bypassed and remain flagged for manual review.
- **XHR/fetch inspection**: Captures actual runtime `fetch`/XHR requests via WebDriver BiDi (URL, method, status, failure reason, and text payload within budget) without replaying requests or converting `POST` to `GET`.

### 3. Sensitive Pattern & Chinese Text Checking
- **Sensitive pattern detection**: Scans retrieved text responses and DOM snapshots for mainland China mobile numbers and 18-digit ID card patterns (with structural, birth-date, and checksum validation). Findings are deduplicated per page and stored in masked form.
- **Dictionary & optional LLM text proofreading**:
  - **Built-in dictionary + HanLP**: Ships with 2,395 default rules stored in an independent H2 table (`wcm_detect_word`), supporting CSV/TSV import, whitelist (`red`) ranges, and local HanLP dictionary segmentation to reduce false positives—zero external API calls required.
  - **Optional LLM mode**: Connects to any OpenAI-compatible Chat Completions endpoint (`/chat/completions`, cloud or local/intranet) with masked text chunks, strict locating verification, rate-limit backoff, and local credential encryption via Windows DPAPI.

### 4. Durable Checkpoints, Rechecks, Schedules & History
- **Pause & auto-checkpoint recovery**: Saves durable checkpoints every 20 seconds to the embedded H2 database so interrupted scans can be resumed cleanly.
- **Targeted anomaly recheck & historical diffing**: Re-scan only failed/warning items after remediation and compare two historical runs (`New`, `Persistent`, `Recovered`, `Uncovered`) with evidence-based criteria.
- **Manual review & false-positive management**: Confirm issues, mark false positives, or ignore findings per scan or for future scans of the same URL/method with expiration policies.
- **Scheduled tasks & SMTP alerts**: Built-in visual Cron builder (Quartz expressions) with automated report archiving and per-owner aggregated HTML email notifications (SMTP credentials protected via Windows DPAPI or `XUNLIAN_SMTP_PASSWORD`).
- **Read-only SQL Explorer**: Query the embedded H2 database directly inside the UI using read-only `SELECT` / `WITH` / `VALUES` statements with schema browsing and CSV export.

### 5. Offline Reporting
- Export **summary HTML reports**, **per-site HTML reports**, and **UTF-8 CSV** files with search, filtering, source-page chains, DOM locations, and UTF-16 text offsets.

---

## Requirements

- **JDK 17+** and **Maven 3.8+**
- **Firefox 142.0** + **GeckoDriver 0.37.1** (optional; required only when dynamic rendering or browser review is enabled, deployed under `browser/firefox142/core/` and `browser/geckodriver.exe`, or configured via `-Dxunlian.firefox=...` / `-Dxunlian.geckodriver=...`)
- **Node.js** (development/testing only, for running pagination script unit tests with zero npm dependencies)

---

## Build & Run

```shell
# Build fat JAR and run Java unit tests
mvn clean verify

# Run the desktop application
java -jar target/xunlian.jar

# Run browser pagination script tests (optional, dev only)
node src/test/js/browser-pagination.cjs
```

On Windows, you can also launch via `run.bat` (auto-detects a compatible JDK 17+ and isolates a temporary JAR copy while running):

```bat
run.bat -CheckJava
run.bat
```

---

## Local Data, Logs & Backups

- **Database**: Embedded H2 database stored at `data/xunlian.mv.db` (created automatically on first run). Daily online backups are written to `data/backups/xunlian-YYYYMMDD.zip` (last 7 kept).
- **Logs**: Rotating UTF-8 logs in `logs/xunlian-0.log` (up to 5 × 5 MB) with query strings, fragments, and common credential fields redacted.
- **Git hygiene**: `data/`, `logs/`, `reports/`, `browser/`, `work/`, and local `.env`/config files are ignored by `.gitignore` and should never be committed.

---

## Documentation & Community

- [User Manual (Chinese)](docs/使用手册.md)
- [Contributing Guidelines](CONTRIBUTING.md)
- [Security Policy](SECURITY.md)
- [Dictionary Build & Governance](dict/README.md)

---

## License

Original source code is licensed under the [MIT License](LICENSE), Copyright (c) 2026 zanghaibin.
Third-party dependencies remain subject to their respective licenses.
