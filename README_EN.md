**English** | [中文](README.md)

<div align="center">

<img src="web/src/main/resources/static/leo-logo.png" alt="LeoAI Logo" width="120" />

# LeoAI

**AI-Powered Post-Exploitation Management Platform**

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17%2B-orange)](https://openjdk.org/)
[![PHP Runtime](https://img.shields.io/badge/PHP%20Agent-5.6%2B-777BB4)](https://www.php.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.13-brightgreen)](https://spring.io/projects/spring-boot)
[![LangChain4j](https://img.shields.io/badge/LangChain4j-1.23.0-purple)](https://github.com/langchain4j/langchain4j)

LeoAI is a post-exploitation management platform designed for red team operators and security research workflows. v3.0.1 introduces equal Java and PHP Agent runtimes: the platform discovers each node's capabilities and assembles the console and AI tools accordingly. LeoAI combines AI-assisted decision making, multi-protocol communication, node operations, and team collaboration in a built-in web interface.

<img src="docs/images/screenshot-dashboard.png" alt="Dashboard Screenshot" width="800" />

*Main interface: node list, detail panel, and traffic disguise strategy configuration*

</div>

> **Node naming**: execution nodes use Agent / AgentNode; AI interfaces use NodeAiAgent / PlatformAiAgent.
>
> **Development baseline**: this version is not officially released. Only the current `schema.sql` is maintained; no old-database migrations are bundled. Use a fresh database path or data directory after schema changes. Startup does not delete existing databases or VFS files.

---

## Table of Contents

- [v3.0.1 Highlights](#v301-highlights)
- [Java/PHP Dual Runtime](#javaphp-dual-runtime)
- [Features](#features)
- [Tech Stack](#tech-stack)
- [Requirements](#requirements)
- [Quick Start](#quick-start)
- [Build and Verify from Source](#build-and-verify-from-source)
- [Configuration](#configuration)
- [Usage Guide](#usage-guide)
- [Node and session terminology (Chinese)](docs/agent-terminology.md)
- [FAQ](#faq)
- [Security Recommendations](#security-recommendations)
- [Disclaimer](#disclaimer)
- [License](#license)

---

## v3.0.1 Highlights

The current v3.0.1 development baseline spans runtimes, components, platform services, the web console, and deployment. It unifies Agent terminology and maintains only the current database structure.

| Area | What changed in v3.0.1 |
|------|-------------------------|
| **PHP Agent** | Adds a PHP 5.6+ single-file entry point, HTTP RPC, on-demand Components, and runtime capability registration for commands, files, terminals, databases, networking, tunnels, and core system administration |
| **Dual-runtime architecture** | Java and PHP use the same `AgentRuntimeModule` SPI, Capability contracts, and RPC response protocol; upper layers depend on capabilities rather than a concrete runtime |
| **Component reliability** | Java/PHP Components now use bounded tasks, TTLs, resource deregistration, cache limits, and unified lifecycle cleanup; Java artifacts also remove redundant debug metadata and constants |
| **Console and AI** | Agent routing, plugins, file transfer, SQL, proxies, background tasks, and AI SSE use shared service boundaries; the UI exposes features from each node's Runtime Profile |
| **Database baseline** | `schema.sql` creates the current structure directly; `data.sql` idempotently seeds base configuration, while web setup creates the administrator and its team in one transaction |
| **Release packaging** | Maven modules, frontend assets, Docker configuration, and artifacts use version `3.0.1`; the release artifact is `LeoAi-3.0.1.jar` and a fresh deployment sets its administrator password through web setup |

> **Installation baseline:** v3.0.1 is distributed as a fresh installation. Use a new data directory for the official release; database files, Component caches, and generated artifacts from development builds are not upgrade inputs.

---

## Java/PHP Dual Runtime

Java and PHP are equal Agent runtimes. Shared modules define protocols, sessions, and capability contracts; concrete implementations live in `javacore` and `phpcore`, while `web` is the application composition root. Generator AI tools and the concrete artifact cache live in `web.adapter.ai`; `service` and `ai` use shared contracts without depending on `jmg`. HTTP and AI entry points share Java generator metadata from `GeneratorCatalog`, keeping capability lists in one place.

```mermaid
graph TD
    web["web: application composition and console"] --> service["service / ai: shared business and orchestration"]
    web --> java["javacore: Java Agent Runtime"]
    web --> php["phpcore: PHP Agent Runtime"]
    service --> core["core: Runtime SPI / Capability / RPC / Session"]
    java --> core
    php --> core
    web --> jmg["jmg: Java shell and memory-shell generation"]
```

| Capability | Java Agent | PHP Agent |
|------------|-------------|------------|
| **Entry point** | Java Core plus container/script generators | PHP 5.6+ single-file HTTP entry point |
| **Component loading** | Independent Java Component bytecode loaded on demand | Independent PHP Components loaded lazily by digest |
| **Commands and terminal** | `ProcessBuilder`, PTY/pipe sessions | `proc_open`, Python PTY/command backend |
| **Files** | Browse, edit, chunked transfer, archive, and hash | Browse, edit, chunked transfer, archive, and hash |
| **Database** | Shared connection description converted to JDBC parameters | Shared connection description converted to a PDO DSN |
| **Networking** | HTTP, scans, SOCKS5/HTTP proxies, local/reverse tunnels | HTTP, scans, SOCKS5/HTTP proxies, local/reverse tunnels |
| **Discovery** | Declared dynamically through Runtime Profile | Declared dynamically through Runtime Profile |

The exact PHP feature set depends on the target environment: database operations require the matching PDO driver, archives require `ZipArchive`, and persistent proxy/tunnel workers require at least one of `shell_exec`, `exec`, or `popen`.

---

## Features

### AI & Intelligence

| Feature | Description |
|---------|-------------|
| **AI Agent Automation** | Built on LangChain4j, supports multi-turn tool calls with parallel execution to automatically plan and execute post-exploitation operations |
| **Multi-Model Support** | Compatible with OpenAI, Qwen, DeepSeek, Claude, and OpenAI-compatible APIs; hot-swappable at runtime |
| **Large Context Window** | Dynamically adapts to model context windows (up to 1M tokens); auto-compresses history to preserve key information |
| **Tool Result Paging** | Large tool results are archived per conversation for paged reads; the archive cache retains at most 256 entries, evicting the oldest insertion when full. Entries expire after 30 minutes by default, configurable through each AI execution setting's `tool-archive-ttl-ms` |
| **Task Planning** | AI auto-plans multi-step tasks with result writeback and real-time progress tracking; reloading a Node AI thread restores unfinished plans and step progress |
| **100+ AI Tools** | Atomic capabilities callable by the AI Agent — covering command execution, files, networking, credentials, scanning, HTTP requests, databases, scripting, plugins, and more |
| **Built-in AI Skills** | Pre-configured agent-node / platform task prompts for launching reconnaissance, credential hunting, privilege escalation, persistence, lateral movement, disguise development, fingerprint development, and exploit suggestion workflows |
| **Skill Manager** | Visually manage Skills: view/edit content and descriptions, tag categorization, enable/disable, full-text search, import/export — changes take effect immediately without restarting |
| **Context Accumulation** | Reconnaissance summaries accumulate and compress automatically; AI context grows richer as operations deepen |
| **Operation Report Generation** | AI automatically generates operation summaries and risk analysis reports |

AI workspace local commands are limited to administrators working in their own task directories. They share 2 workers and a queue of up to 32 commands globally. Submissions fail immediately without a run ID when the queue is full or the service is shut down; pending and running tasks are cancelled during shutdown.

<img src="docs/images/screenshot-ai-assistant.png" alt="AI Assistant Demo" width="800" />

*AI assistant automatically invoking recon tools, analyzing results, and generating a reconnaissance summary*

### Node Management

| Feature | Description |
|---------|-------------|
| **Multi-Protocol Communication** | HTTP, HTTP Chunked (large file transfer), WebSocket (real-time interaction) |
| **Traffic Concealment** | TLS fingerprint spoofing, header noise injection, URL randomization, custom request/response encoding |
| **Proxy & Tunneling** | HTTP proxy, SOCKS5 proxy, local port forwarding (ssh -L style), reverse tunneling (ssh -R style) |
| **Team Collaboration** | Nodes can be shared among team members with controllable permissions |
| **Batch Node Management** | Node grouping, tag management, bulk operations |

### Operations Console Toolset

#### Interactive & Command Execution
- **Virtual Terminal**: Multi-session interactive shell based on xterm.js, with real-time streaming output, session search, clear, interrupt, close, and backend process lifecycle cleanup
- **Background Tasks**: Asynchronous execution of long-running commands, with output polling and task cancellation

#### Files & Storage
- **File Manager**: Tree-style directory browsing, upload/download, online editing, compress/decompress, preview (text/image/PDF), chunked transfer for large files
- **User File Space**: Independent local file storage area for each user

#### Database & Information Systems
- **Database Console**: Supports MySQL, PostgreSQL, Oracle, SQLite, SQL Server — with SQL editor and table structure browser
- **Registry Manager** (Windows): Browse and modify registry keys and values
- **Event Log Viewer**: Query Windows system event logs
- **Firewall Manager**: View and modify firewall rules

#### Network & Scanning
- **Port Scanner**: TCP port scanning, host discovery (Ping Sweep)
- **Fingerprint Identification**: Web service identification from HTTP request and response evidence, with support for custom rules
- **Reconnaissance Scanning**: Concurrent multi-target, multi-rule recon with results automatically aggregated into AI context
- **HTTP Requester**: Repeater (single request) and Fuzzer (bulk fuzzing)
- **Proxy & Tunneling**: Use HTTP proxy, SOCKS5 proxy, local port forwarding (ssh -L), or reverse tunnel (ssh -R) through target nodes — with connection count and traffic monitoring

#### System Management
- **Screenshot**: Real-time capture of target desktop
- **Process Manager**: List, kill, and create processes
- **Scheduled Tasks**: Windows scheduled task management
- **Service Manager**: Start, stop, restart Windows services
- **Docker Manager**: List, start, stop, and inspect containers and images
- **Java Web Runtime Management**: runtime profiles for Tomcat 6–11, WebLogic 10/12/14, Jetty, Undertow, JBoss/WildFly, WebSphere, Spring MVC, and Spring WebFlux; supports removing Filter / Servlet / Valve / Listener / Controller / Interceptor

#### Security & Permissions
- **Credential Harvesting**: System credentials and browser data
- **SUID/Capability Check**: Quickly identify Linux privilege escalation vectors
- **User Account Management**: Enumerate and manage users on target hosts
- **Network Connection Viewer**: View active connections, network shares, and installed software

#### Other Tools
- **Class Bytecode Viewer**: Extract and decompile classes loaded in the JVM
- **Class & Resource Browser**: Read any classpath resource the agent process can see (`.class` files inside jars, `application.yml`, `META-INF/MANIFEST.MF`, etc.) by class name or path. Auto-detects binary/text/`.class` and decompiles to Java source. When the agent is injected into Tomcat's global ClassLoader, falls back to scanning every WebappClassLoader so webapp-private classes remain reachable.
- **HostId Switching**: Manage multiple intranet hosts under a single node

<img src="docs/images/screenshot-console.png" alt="Operations Console Screenshot" width="800" />

*Operations console: basic info overview, AI skill quick-launch panel, and chat area*

### Shell Generator

#### Memory Shell Generation
- Supported types: Filter, Servlet, Listener, Valve, Interceptor, Controller, WebSocket, HTTP UpgradeProtocol, WebFlux WebFilter/HandlerMethod/HandlerFunction, Netty Handler, and Dubbo Service
- Supported middleware: Tomcat, Jetty5, Jetty, JBoss/JBossAS, JBossEAP6, JBossEAP7, Wildfly, Undertow, Resin2, Resin, Glassfish, Payara, WebLogic, WebSphere, SpringWebMVC, Apusic, BES, InforSuite, TongWeb, Struts2, SpringWebFlux, XXL-JOB, and Dubbo (24 total)
- TongWeb Valve runtime contracts are selected by major version: 6 → `com.tongweb.web.thor`, 7 → `com.tongweb.catalina`, and 8 → `com.tongweb.server`; the UI and API require `serverVersion`
- Agent mounts cover FilterChain and ContextValve for Tomcat/JBoss/GlassFish/Payara/InforSuite/TongWeb, Jetty Handler, Undertow ServletHandler, Resin FilterChain, WebLogic ServletContext, WebSphere FilterManager, Spring MVC FrameworkServlet, Apusic, and BES. Jetty 7–11 also provides an ordinary root Handler mount. Tomcat WebSocket includes a reverse-proxy-compatible mount that supplies Upgrade headers through a single-class JDK Proxy Valve. Tomcat 8.5–11 also exposes a connector-level `UpgradeInjector`; generated metadata reports the `Connection: Upgrade` and dynamic `Upgrade: <shellClassName>` activation headers while retaining header gates, custom response codes, HTTP Chunk, and Lambda class-name suffixes.
- `AgentJarBase64` emits a `premain`/`agentmain` manifest for `-javaagent` and Attach API loading
- XXL-JOB 2.2–2.5 uses `XxlJob`/`XxlJobJson` request bodies, while 2.0–2.1 uses `XxlJobHessian`; the capability catalog validates the Packer against `serverVersion`
- Packers: OGNL, SpEL, EL, Groovy, Freemarker, MVEL, BeanShell, Velocity, Thymeleaf, JEXL, Jinjava, JXPath, Rhino, Aviator, ScriptEngine, BCEL, Translet, XmlDecoder, H2, Base64, Hex, JarBase64, AgentJarBase64, XXL-JOB JSON/Hessian, and more (49 total)
- Build strategies: Lambda-shaped class suffixes, Injector static initialization, optional class shrinking, and automatic JDK 9+ module compatibility. Capability metadata hides URL configuration for global mounts and disables static initialization for Agent mounts. Packers receive Core, Shell, and Injector class entries together.

#### WebShell Generation
- Supported formats: JSP, JSPX, Groovy
- AI-generated results are retrieved by `resultId`, with content and metadata read together. The temporary cache holds at most 256 results for up to 30 minutes and evicts the oldest insertion when full; download or archive results promptly.

Every Java build keeps the final Packer text and also exposes downloadable Core,
Shell, and Injector class artifacts with byte sizes and server-generated SHA-256 digests.

### Fingerprint & Identification Rules

- **Built-in Rule Library**: HTTP fingerprint rules that can match request data, response headers, status codes, and response bodies
- **Custom Rules**: Add, edit, enable/disable fingerprint rules via the "Identification Rules" page
- **Rule Tags**: Supports tag grouping for selective use during scanning
- **Import/Export**: Export individual rules or batch-export as `.json` / `.zip`; import with conflict policies (skip/overwrite/rename) to easily share rule libraries across teams

### Plugins & Script Execution

- **Unified execution console**: the "Scripts & Plugins" module hosts both script editing and bytecode execution
    - **Script editor**: JavaScript / Groovy / Python; run ad-hoc without saving, or save as a script plugin in one click
    - **Java class execution**: drag-and-drop a `.class` file or paste base64 bytecode (URL-safe / whitespace / padding cleanup, `cafebabe` magic check); run ad-hoc or save as a Java plugin
- **Unified plugin library**: Java bytecode and js/groovy/python script plugins coexist with type badges; script plugins can be reloaded into the editor with one click
- **Hot-loading Java plugins**: dynamically load and execute custom Java plugins
- **AI-ready built-in skills**: script execution, command execution, WebLogic password retrieval, heap-dump analysis, and more out of the box
- **Import/Export**: single-file `.plugin` or batch `.zip`; conflict policies (skip / overwrite) on import

ZIP imports for fingerprints, plugins, and disguises share decompression limits: at most 1000 entries, 5 MiB per entry, and 50 MiB in total. Filtered-out files and directory entries count toward the same budget.

### Management Features

| Feature | Description |
|---------|-------------|
| **User Management** | Create users, role assignment, permission control |
| **Team Management** | Create teams, invite members, share nodes |
| **AI Configuration** | Multi-LLM channel configuration, model switching, API key management |
| **Audit Logs** | Operation auditing (command execution, file operations, etc.), AI conversation auditing |
| **Session Management** | Session records, result export, operation report generation |

Before deleting an account, transfer any teams and projects it leads or owns, including archived projects. Administrators can call `POST /platform/projects/transfer` with `projectId` and `newOwnerUserId`. The new owner must be enabled. Transfers preserve the project's sharing scope and archived state.

Team audit statistics use the team recorded when each log entry was written. Moving a member or deleting an account or team leaves historical attribution intact. Retention uses the application's local time, matching the stored timestamps.

---

## Tech Stack

| Layer | Technology |
|-------|-----------|
| **Web Framework** | Spring Boot 3.5.13 |
| **Frontend** | Vue 3, Vite |
| **AI Framework** | LangChain4j 1.23.0 |
| **LLM APIs** | Chat Completions / Responses; available features depend on the provider and model |
| **Database** | SQLite (embedded, no separate deployment needed) |
| **ORM** | MyBatis 3 |
| **HTTP Client** | OkHttp 4 |
| **Bytecode Manipulation** | Javassist 3.30 |
| **Build Tool** | Maven (multi-module) |
| **Platform Runtime** | Java 17+ |
| **Agent Runtimes** | Java Components, PHP 5.6+ entry point (individual components may require newer versions) |

---

## Requirements

| Item | Requirement |
|------|-------------|
| **Java Version** | 17 or higher (JDK or JRE) |
| **Operating System** | Linux, macOS, Windows |
| **Memory** | 4 GB or more recommended |
| **Disk Space** | At least 500 MB available |
| **Browser** | Modern browsers: Chrome, Firefox, Edge, etc. |
| **PHP Agent** | PHP 5.6+ for the single-file entry point; PDO/ZipArchive and related extensions as required. The network probe component requires PHP 7.0+ |

> No separate database installation needed: SQLite is embedded and auto-initialized on first launch.  
> No separate frontend deployment needed: the web interface is bundled inside the JAR.

---

## Quick Start

### Step 1: Get the JAR

> Validate this development version as a fresh installation. Use a new working directory or SQLite path; startup creates the current schema directly without adding columns to old databases or migrating them.
>
> Historical databases, old configuration packages, and old session caches are incompatible. [Back up your data and keys](#backup-and-restore) before redeployment, deploy matching frontend and backend versions, and recreate node configurations. Rebuild node scripts, plugins referencing old Java package names, and cached artifacts. For rollback, restore the old version together with its matching data directory.
>
> For Docker, use a fresh persistent data volume or data directory. Restarting or rebuilding a container still reuses its existing data volume and does not rebuild the database.

If the matching JAR is available in [Releases](https://github.com/cha0upup/LeoAI/releases), download it there. Otherwise, see [Build and Verify from Source](#build-and-verify-from-source). The following examples use `LeoAi-3.0.1.jar`.

### Step 2: Launch

A fresh database seeds system defaults and the built-in model capability catalog, but no accounts or passwords. On the first visit, the web initialization wizard creates the administrator and built-in team. Installations already using the current schema retain their login flow and credentials.

```bash
java --add-opens java.base/java.lang=ALL-UNNAMED -jar LeoAi-3.0.1.jar
```

> The `--add-opens java.base/java.lang=ALL-UNNAMED` flag is **required** — it grants the necessary internal Java module access.

### Step 3: Access

Open your browser and navigate to:

```
http://localhost:8082
```

### Step 4: Initialize

On first launch, the system automatically:

1. Initializes the SQLite database (creates `data.db` in the working directory)
2. Initializes VFS, built-in resources and base configuration; restarts preserve configured values
3. Creates the administrator and its team transactionally after the password is set through web setup

**Administrator account**: `admin`. Set and confirm its password on the first web visit, then sign in with that password; no additional forced password change is needed. Setup closes permanently after completion, including across restarts and account renames or removals. Existing credentials are preserved. Restrict network access until setup is complete and use HTTPS for remote deployments.

Startup resolves one absolute VFS path (blank configuration uses `root` under the working directory), creates it and probes actual reads/writes. Fingerprints only fill missing files. Managed bundled Skill paths synchronize by content, retain timestamps when unchanged, and leave custom Skill directories untouched. Complete resources are published from same-directory temporary files; storage must support atomic replacement and hard links. Required resource failures stop startup instead of marking the service ready.

APIs return HTTP 503 with `Retry-After` until database initialization, resource synchronization and startup listeners finish. The browser retries at most three times when the server supplies a valid retry hint. Manual retry remains available, and other connection failures never imply that setup has finished. When a setup submission is acknowledged or its response is lost, the browser checks server status instead of automatically resubmitting the form. An in-app destination is retained until sign-in completes.

---

### Docker Startup

If you'd rather skip the Java environment setup, Docker gets you running with a single command. The image pulls the JAR from the Releases page at build time — no local JDK or Maven required, and no source compilation.

#### Step 1: Install Docker

| OS | Action |
|----|--------|
| **Windows / macOS** | Download [Docker Desktop](https://www.docker.com/products/docker-desktop/) and install it; keep Docker Desktop running in the background |
| **Linux** | Follow the [official docs](https://docs.docker.com/engine/install/) to install the Docker engine and the Compose plugin |

After installation, open a terminal and verify (from any directory):

```bash
docker --version
docker compose version
```

As long as version numbers appear, you're good.

> **Tip**: Avoid `sudo` when possible. On Linux, if you see `permission denied`, add your user to the `docker` group (`sudo usermod -aG docker $USER`, then re-login), or prefix commands with `sudo`.

#### Step 2: Get the Project

Choose either:

```bash
# Option A: git (recommended — easy to update later)
git clone https://github.com/cha0upup/LeoAI.git
cd LeoAI

# Option B: Download ZIP
# Go to https://github.com/cha0upup/LeoAI, click Code → Download ZIP
# Extract and cd into the extracted directory
```

#### Step 3: One-Command Start

From the project root (where `Dockerfile` and `docker-compose.yml` live):

```bash
docker compose up -d --build
```

Start the container directly, then set the admin password through the web initialization page. No password environment variable is required.

Flags explained:
- `up`: start services
- `-d`: detached mode (background) — closing the terminal won't stop the container
- `--build`: builds the image on first launch or after updates; can be omitted for routine starts

The first launch pulls the base image, downloads the JAR, and installs runtime dependencies — **expect 3–10 minutes on typical networks**. Success looks like:

```text
[+] Running 2/2
 ✔ Network leoai_default     Created
 ✔ Container leoai           Started
```

#### Step 4: Access the Web Interface

```text
http://localhost:8082
```

**Administrator account**: `admin`. The first visit opens setup; choose and confirm a password, then return to the login page. Existing installations sign in normally and the setup entry stays closed.

#### Common Commands

```bash
# Check running status
docker compose ps

# Follow live logs (Ctrl+C to exit; container keeps running)
docker compose logs -f

# Stop services (data preserved)
docker compose stop

# Restart services
docker compose start

# Stop and remove containers (data volume preserved)
docker compose down

# Full cleanup including data (⚠️ irreversible)
docker compose down -v

# Upgrade to the latest version (pull new code + rebuild JAR)
git pull
docker compose up -d --build
```

#### Data Persistence

Compose mounts the `leoai-data` volume at `/app/data`. The default database, VFS, and local key files are all stored there. Recreating the container reuses the volume; `docker compose down -v` deletes it.

The actual volume name is usually `<Compose project name>_leoai-data`. Use `docker volume ls` to find it. See [Backup and Restore](#backup-and-restore) before moving or deleting a volume.

#### Custom Configuration

The simplest approach is to create a `.env` file in the project root — Docker Compose picks it up automatically:

```bash
# Change the web port (if 8082 is already in use)
LEOAI_PORT=9090

# For production, change this to a strong random string (16+ characters)
LEO_PLUGIN_ENCRYPT_KEY=please-change-me-to-a-strong-key

# Pin to a specific JAR version; the default is defined in docker-compose.yml / Dockerfile
# JAR_URL=https://github.com/cha0upup/LeoAI/releases/download/vX.Y.Z/LeoAi-X.Y.Z.jar
```

After editing `.env`, run `docker compose up -d` to apply changes. **Note**: changing `JAR_URL` requires `--build` to re-fetch the JAR.

You can also override the port inline:

```bash
LEOAI_PORT=9090 docker compose up -d
```

#### Troubleshooting

**Port conflict: `Bind for 0.0.0.0:8082 failed: port is already allocated`**
- Set `LEOAI_PORT=9090` (or any free port) in `.env`, then re-run `docker compose up -d`

**Image build hangs while downloading the JAR**
- Usually a GitHub connectivity issue. Use a proxy and retry `docker compose build`, or download the JAR manually and update the `JAR_URL` in the Dockerfile to point to a local mirror

**Forgot the admin password**
- Recreating the data volume removes its business data. [Back up your data and keys](#backup-and-restore) first, then use the web initialization page when provisioning a fresh volume; normal password changes use user management.

**Inspect files inside the container**
- Run `docker compose exec leoai sh` to enter the container; data is in `/app/data`

---

## Build and Verify from Source

From the backend repository root, package the application with **JDK 17** and the included Maven Wrapper:

```bash
./mvnw -pl web -am -DskipTests package
```

The JAR is written to `web/target/LeoAi-3.0.1.jar` and uses the frontend assets already bundled in the backend repository. If you change the frontend source, rebuild and synchronize the assets before verifying the package.

For full verification, check out the matching frontend into `../LeoVueAi` or pass its actual path. Use the Node.js version in its `.nvmrc`, and have Python 3 and JDK 8 available for component checks (set `JAVA8_HOME` if needed). To run the PHP integration tests, install PHP CLI and `pdo_sqlite`.

```bash
python3 tools/verify_release.py --frontend ../LeoVueAi
```

The script installs locked frontend dependencies, runs lint, tests and builds, compares bundled assets, packages the backend, and checks initial setup, sign-in, and restart with a temporary database. If the locked dependencies are already installed, add `--skip-install`. See the [contribution guide](CONTRIBUTING.md) for details.

---

## Configuration

### Changing the Port

The default port is `8082`. Override it via a startup argument:

```bash
java --add-opens java.base/java.lang=ALL-UNNAMED -jar \
  LeoAi-3.0.1.jar --server.port=9090
```

### Changing the Database Location

The default database file is `data.db` in the working directory:

```bash
java --add-opens java.base/java.lang=ALL-UNNAMED -jar \
  LeoAi-3.0.1.jar \
  --spring.datasource.url=jdbc:sqlite:/path/to/data.db
```

### Backup and Restore

- By default, the working directory contains the SQLite database (`data.db`) and the file workspace (VFS, `root/`). If you changed the datasource or `VfsPath`, use the configured paths.
- SQLite runs in WAL mode. Stop the service before taking a file-level backup. Do not copy just `data.db` while the service is running; include the `-wal` file if it remains after shutdown.
- Include the VFS and the local keys used to decrypt stored credentials (under `.leo/` by default). If you use external master keys, retain their original values separately in secure storage. Restore the matching data, application version, and keys, then verify the restore in an isolated directory first.

### Configuring AI Models

LeoAI reads Provider and model settings from the admin interface:

1. Log in and go to **Admin → AI Configuration**
2. Click **Add Channel**
3. Fill in the channel name, API key, base URL, and model name
4. Click **Test Connection** to verify, then save

Connection URLs, protocols, API keys, and custom headers are stored on the provider and inherited by its models. Each model retains its own parameters and fallback model.

### Supported AI Models

Compatible with any service that follows the OpenAI API format:

| Provider | Base URL Example |
|----------|-----------------|
| OpenAI | `https://api.openai.com/v1` |
| Qwen (Alibaba) | `https://dashscope.aliyuncs.com/compatible-mode/v1` |
| DeepSeek | `https://api.deepseek.com` |
| Kimi (Moonshot) | `https://api.moonshot.cn/v1` |
| GLM (Zhipu) | `https://open.bigmodel.cn/api/paas/v4` |
| Gemini (OpenAI compatible) | `https://generativelanguage.googleapis.com/v1beta/openai` |
| Xiaomi MiMo | `https://api.xiaomimimo.com/v1` |
| OpenRouter | `https://openrouter.ai/api/v1` |
| Ollama (local) | `http://localhost:11434/v1` |
| Other compatible APIs | Use the corresponding URL from their documentation |

The Kimi preset uses Chat Completions with model discovery and manual model entry. Its built-in capability catalog covers K3.1 Pro, K3, K2.7 Code, and K2.6, with model-specific thinking and sampling parameters. For the international platform, use `https://api.moonshot.ai/v1` and an API key from that platform. See the [official parameter reference](https://platform.kimi.com/docs/api/models-overview).

The chat capability catalog was checked on 2026-11-03 and contains 26 current models across OpenAI GPT-6, DeepSeek, Kimi, Qwen, GLM-5.3, Gemini 4/3, and MiMo V2.6. Each system row records its verification date and official source; audio and image-generation-only models are not seeded as chat models. Provider presets offer unchecked model candidates; model discovery uses the account's actual API response. OpenRouter, Ollama, and custom gateways keep dynamic model lists.

For a local Ollama service, enter the placeholder `ollama` in the shared API Key field; local Ollama does not validate this value. Its model list depends on locally installed models.

Availability varies by account and region: Kimi K2 is limited to existing accounts, and MiMo Ultraspeed requires a custom service agreement. Retired MiMo V2.5 text models are replaced by V2.6 in the system catalog, without rewriting saved model IDs, credentials, or manual capability overrides. Request constraints are shared by the backend and UI. Use Responses for GPT-6 reasoning with tools; its input budget is capped at 922K. Gemini 4 uses the synchronous output limit rather than long decode. Sources: [OpenAI](https://developers.openai.com/api/docs/models), [DeepSeek](https://api-docs.deepseek.com/quick_start/pricing/), [Qwen](https://help.aliyun.com/en/model-studio/text-generation-model/), [GLM](https://docs.bigmodel.cn/cn/guide/start/model-overview), [Gemini](https://aistudio.google.com/docs/models), [MiMo](https://mimo.mi.com/docs/zh-CN/quick-start/summary/model).

### Key Configuration Reference

`web/src/main/resources/application.properties`:

```properties
# Server port
server.port=8082

# Database (SQLite, path relative to working directory)
spring.datasource.url=jdbc:sqlite:data.db

```

---

## Usage Guide

1. **Add a node:** Sign in and go to **Workspace → Node Assets**. Click **Add Node**, enter the connection details, and save.
2. **Open the console:** From the node details, click **Open Console** or **Open Session**. View node information and select a tool from the sidebar.
3. **Use the AI assistant:** After configuring a model, open **Platform AI** in the top-right corner or the **AI Copilot** in the node console, then enter and send your question.
4. **Manage Skills:** Open **Skills** in the workspace to view, edit, or enable Skills.
5. **Manage teams and review audit logs:** Go to **Admin → Team Management** to create teams or view members. In **Audit Logs**, filter records by user, time, or operation type.

---

## FAQ

**Q: `InaccessibleObjectException` on startup**

The `--add-opens` flag is mandatory and cannot be omitted:

```bash
java --add-opens java.base/java.lang=ALL-UNNAMED -jar LeoAi-3.0.1.jar
```

---

**Q: AI features are unresponsive or returning errors**

1. Go to **Admin → AI Configuration** and check the channel settings
2. Click **Test Connection** to verify the API key and base URL
3. Check your API quota and rate limits
4. Review server-side logs for detailed error information

---

**Q: Node connection failing**

Troubleshoot in order:

1. Confirm the target URL is reachable (test with curl)
2. Confirm the protocol matches the shell implementation
3. Confirm the node key matches the shell-side configuration
4. If using traffic disguise, confirm both ends use matching encode/decode logic
5. Check the browser Network panel and server-side logs

---

**Q: How to reset the admin password**

Use another administrator account to reset the password in user management. If all administrator credentials are lost, stop the service and [back up your data and keys](#backup-and-restore) before provisioning a separate fresh database. The web setup wizard only initializes fresh installations; it does not reset existing accounts.

---

**Q: Does it support HTTPS?**

It's recommended to configure SSL via a front-facing Nginx or Apache reverse proxy that forwards HTTPS traffic to LeoAI.

---

**Q: Where is the data.db file?**

By default it's in the JAR's working directory. Specify a custom path via a startup argument:

```bash
--spring.datasource.url=jdbc:sqlite:/custom/path/data.db
```

---

## Security Recommendations

**Deployment Security**

- Deploy in a trusted intranet or VPN environment; do not expose the management port to the public internet
- Set a unique administrator password through web setup on a fresh deployment
- [Back up data and keys](#backup-and-restore) regularly and verify that the backup can be restored
- Restrict access sources using a firewall or IP allowlist

**Operational Security**

- Follow the principle of least privilege — assign only the minimum necessary permissions to each member
- Use separate team accounts for different projects to maintain isolation
- Keep LLM API keys secure; avoid exposing them in logs or screenshots
- Enable traffic disguise in environments with traffic inspection risk
- **Each user should create their own dedicated disguise**, and different projects should use different disguises — disguise is the communication key, and a leaked disguise means communications can be simulated or decrypted

---

## Disclaimer

**This tool is intended solely for security testing, red team exercises, and security research conducted with explicit written authorization from the target system owner.** Users must ensure they have obtained lawful authorization from the owner of any target system. Any unauthorized access, modification, or disruption is illegal. The developers bear no responsibility for any misuse or illegal use. By using this tool, you agree to assume full legal responsibility for your actions.

---

## License

This project is licensed under the [GNU General Public License v3.0](LICENSE).

---

## Contact & Feedback

- Issues: [GitHub Issues](https://github.com/cha0upup/LeoAI/issues)
- Email: chaodovvn@gmail.com
- Project Homepage: [https://github.com/cha0upup/LeoAI](https://github.com/cha0upup/LeoAI)