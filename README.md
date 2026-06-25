# RSA-HITL — MCP Human-in-the-Loop Gateway POC

A working proof-of-concept of a **lightweight HITL gateway** that sits between
an MCP client and one-or-more backend MCP servers. The gateway enforces
per-tool human-approval policies — pausing sensitive tool calls until a human
explicitly approves, declines, or cancels — using the MCP spec's standard
[elicitation](https://modelcontextprotocol.io/specification/2025-11-25/client/elicitation)
mechanism.

> **TL;DR:** A backend exposes harmless tools; a gateway in front of it
> proxies every call and enforces policy; a terminal client renders approval
> prompts when the policy demands them. Run a few `mvn` commands, type a few
> prompts, watch the gateway gate. For low-effort flows (FORM, URL):
> 3 processes. For the production-shape CIBA flow (Keycloak + Slack push):
> 5 processes plus an ngrok tunnel — see *"Setting up CIBA"* near the end.

---

## What it demonstrates

- **The chokepoint product shape.** All MCP traffic goes through one gateway.
  Backends are unaware of HITL — they just expose tools. The gateway is the
  policy authority.
- **Three approval surfaces, side by side.**
  - **FORM mode** (MCP elicitation) — in-band confirmation form rendered in the client.
  - **URL mode** (MCP elicitation) — server-issued out-of-band approval URL
    the client opens in the system browser; the gateway hosts the approval
    page and resumes the tool call when the user clicks Approve.
  - **CIBA mode** (OIDC Client-Initiated Backchannel Authentication) — fully
    out-of-band approval via an enterprise IdP. Gateway calls Keycloak's
    CIBA endpoints; a separate "auth-channel" app receives the request,
    pushes a Slack DM to the approver, and reports the decision back. JWT
    is verified against Keycloak's JWKS. Closest to the production shape an
    enterprise deployment would use.
- **Policy as data.** A small JSON manifest declares
  `(agentId, toolName) → elicitationMethod` plus reusable form fields. Adding
  a sensitive tool to an existing backend is a manifest edit, no code change.
- **Operational hygiene.** Bounded timeouts, structured error mapping,
  graceful expiry, virtual-thread executor for waiters, MCP request-timeout
  alignment, request/response audit logs.

---

## Architecture

```
   ┌──────────────────────────────────┐      ┌───────────────────────────────┐
   │  Terminal REPL  (client)         │      │  System browser               │
   │  LLM-driven via Anthropic Claude │      │  URL-mode approval pages      │
   └──────────────┬───────────────────┘      └───────────────┬───────────────┘
                  │                                          │
                  │  MCP over Streamable HTTP                │  GET / POST  /approve/{id}
                  │  ◄── elicitation/create (form, url) ──   │
                  ▼                                          ▼
   ┌─────────────────────────────────────────────────────────────────────────┐
   │                          Gateway   :8080                                │
   │           MCP server  +  MCP client  +  HITL policy registry            │
   │                  +  /approve/{id} approval controller                   │
   │           +  CIBA client (Nimbus JWT validator + JWKS cache)            │
   └────────────┬────────────────────────────────────────────┬───────────────┘
                │  MCP  tools/call (after GRANTED)           │  CIBA initiate + poll
                ▼                                            ▼
  ┌─────────────────────────────────┐         ┌──────────────────────────────┐
  │  Calculator backend   :9001     │         │  Keycloak  :9090             │
  │  pure tools, HITL-unaware       │         │  IdP — CIBA endpoints + JWKS │
  └─────────────────────────────────┘         └────────────┬─────────────────┘
                                                           │  HTTP auth-channel SPI
                                                           ▼
                                            ┌──────────────────────────────┐
                                            │  Auth-channel app   :9091    │
                                            │  receives Keycloak POST →    │
                                            │  posts Slack DM with link    │
                                            │  /authentication-channel/*   │
                                            └────────────┬─────────────────┘
                                                         │  outbound DM (chat.postMessage)
                                                         ▼
                                                    Slack workspace
                                                         │  push → approver's phone
                                                         ▼
                                                  Approver taps link
                                                  Click → browser approval page
                                                  Auth-channel POSTs SUCCEED
                                                  back to Keycloak callback
                                                  → Gateway poll picks up tokens
```

Five processes in the CIBA configuration: REPL (client), Gateway, Calculator,
Keycloak, Auth-channel — plus an ngrok tunnel if you wire Slack interactivity
buttons. The basic FORM/URL flow uses only the first three.

The Calculator is a stand-in for any real backend MCP server (Notion / Slack /
Jira / internal service — same wiring). The Auth-channel is a stand-in for
what an enterprise IdP would handle natively via its mobile authenticator app
(Microsoft Authenticator / Okta Verify / PingID / Auth0 Guardian) — see
`HITL-ARCHITECTURE.md` for the production-target framing.

---

## Prerequisites

| Tool | Why | Quick install (macOS) |
|------|-----|------------------------|
| **JDK 21** | Spring Boot 4 + Java records / virtual threads | `brew install openjdk@21` |
| **Maven Wrapper** | Pinned Maven 3.9.x | bundled (`./mvnw`) |
| **Anthropic API key** | The terminal client uses Claude Sonnet for natural-language tool selection | [console.anthropic.com](https://console.anthropic.com) |
| **A modern browser** (optional) | URL-mode approvals open in `Desktop.browse(...)` | already installed |

Set `JAVA_HOME` so the Maven wrapper finds the right JDK:

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
export PATH="$JAVA_HOME/bin:$PATH"
```

Put that in your shell's `~/.zshrc` if you want it permanent.

---

## Setup

```bash
git clone <repo-url>
cd poc_rsa_hitl_final

# 1) Anthropic API key — copy the template and edit
cp .env.example .env
$EDITOR .env                                    # add ANTHROPIC_API_KEY=sk-ant-...

# 2) Compile + package the jar (used by the stdio gateway variant; also
#    sanity-checks the build)
./mvnw -DskipTests clean package
```

The build produces `target/poc_rsa_hitl_final-0.0.1-SNAPSHOT.jar`.

A `.env` file at the project root is loaded automatically at JVM start —
**only** for local development (it's gitignored). Production deployments
should set real environment variables.

---

## Run

The three processes are wired as named Maven plugin executions. Each in its
own terminal:

```bash
# Terminal A — backend (must be up before the gateway, port 9001)
./mvnw spring-boot:run@calculator

# Terminal B — gateway (HTTP, port 8080; serves /mcp and /approve/{id})
./mvnw spring-boot:run@gateway

# Terminal C — interactive REPL client
./mvnw spring-boot:run@client
```

You should see in terminal B:

```
HITL policy loaded: 5 tools across 1 agents; 2 require elicitation
HitlOrchestrator wired with providers: [FORM, URL]
Gateway registered tool: calculator_add        (from backend ...)
Gateway registered tool: calculator_subtract   ...
Gateway registered tool: calculator_multiply   ...
Gateway registered tool: calculator_divide     ...
Gateway registered tool: calculator_delete_history ...
Gateway tool catalogue ready: 5 tools from 1 backends
Tomcat started on port 8080
```

The REPL (terminal C) drops you into a chat prompt:

```
RSA-HITL chat ready. Ask anything — math questions will hit the MCP calculator tools.
Tools flagged FORM in agents-and-tools.json will pause for an approval prompt here.
Type 'exit' (or Ctrl-D) to quit.

you>
```

---

## Test from the CLI

Three flows demonstrate the three policy paths. The REPL is LLM-driven, so
you can phrase requests naturally.

### 1. No HITL — runs immediately

```
you> what's 19 + 23?
bot> 19 + 23 = 42
```

Gateway log:
```
Gateway forwarding calculator_add to backend (arguments={a=19, b=23})
```

Backend log:
```
>> TOOL CALL  calculator_add(a=19, b=23)
<< TOOL DONE  calculator_add -> 42
```

### 2. FORM elicitation — in-terminal confirmation

```
you> divide 100 by 7
```

The REPL prints:
```
┌─ ELICITATION FROM MCP SERVER ─
│ Approve calculator_divide with arguments {a=100, b=7}?
└───────────────────────────────
  confirm — yes/no
  I confirm this operation [y/N]: y

Submit? [Y / n=decline / c=cancel]: y
bot> The result is 14.
```

Gateway log:
```
>> ELICIT FORM calculator_divide ({a=100, b=7}) wait=PT10M fields=[confirm]
<< ELICIT FORM calculator_divide -> GRANTED (content={confirm=true})
Gateway forwarding calculator_divide to backend
```

Try `n` (decline) or `c` (cancel) at the Submit prompt to see the gate refuse
the call cleanly — chat session stays alive.

### 3. URL elicitation — browser approval

```
you> clear the calculator's history
```

The REPL prints the approval URL and asks consent:

```
┌─ URL ELICITATION ─────────────
│ Approval requested.
│
│ URL: http://localhost:8080/approve/3f9c...
│ ID : 3f9c...
└───────────────────────────────
Open this URL in your default browser? [Y / n=decline / c=cancel]: y
Browser opened. Waiting for you to approve on the page…
```

A simple HTML page opens. Click **Approve** (the page also accepts **Decline**
or **Cancel**). The REPL resumes:

```
bot> Your calculator history has been cleared at 2026-06-08T...
```

Gateway log:
```
>> ELICIT URL  calculator_delete_history () id=3f9c... url=http://localhost:8080/approve/3f9c... wait=PT10M
Pending URL approval registered: 3f9c...
Pending URL approval resolved: 3f9c... -> GRANTED (completed-now=true)
<< ELICIT URL  calculator_delete_history -> GRANTED (evidence={via=url, decisionMode=granted})
Gateway forwarding calculator_delete_history to backend
```

Backend log:
```
>> TOOL CALL  calculator_delete_history()
<< TOOL DONE  calculator_delete_history -> status=ok
```

### Other phrasings the LLM should route correctly

Each of these triggers the right tool because the LLM matches by **intent**
(see `CalculatorTools.deleteHistory()` description for the recognised
synonyms):

| Prompt | Tool | Mode |
|---|---|---|
| `multiply 6 by 7` | `calculator_multiply` | no HITL |
| `100 - 58` | `calculator_subtract` | no HITL |
| `divide 80 by 5` | `calculator_divide` | **FORM** |
| `reset the calculator` | `calculator_delete_history` | **URL** |
| `wipe my past calculations` | `calculator_delete_history` | **URL** |
| `forget what I just computed` | `calculator_delete_history` | **URL** |

---

## How HITL elicitation works (high level)

1. **Client connects** to the gateway over MCP Streamable HTTP and declares
   `elicitation` capability in its `initialize` handshake.
2. **LLM picks a tool.** It calls `tools/call <tool_name>` on the gateway.
3. **Gateway looks up policy** in `agents-and-tools.json` — by
   `(agentId, toolName)`.
   - **No policy** → forward straight to the backend.
   - **FORM** → send `elicitation/create` with a JSON-Schema form, wait for
     the client's typed response.
   - **URL** → mint a one-time `/approve/{id}` URL, send `elicitation/create`
     with `mode=url` (smuggled via `_meta` until the SDK exposes it),
     register a pending future, wait for the browser POST to resolve it.
4. **On `GRANTED`**, the gateway forwards the original `tools/call` to the
   backend and returns the result to the client.
5. **On `DECLINED` / `CANCELLED` / `EXPIRED`**, the gateway returns a tool
   error. The chat session stays alive; the next message works.

A bounded timeout (`rsa.hitl.elicitation.timeout`, default 10 minutes,
clamped into `[min-timeout, max-timeout]`) prevents a stuck approval from
holding the call forever.

---

## Configuration

### Policy: `src/main/resources/agents-and-tools.json`

The single source of truth for which tools require HITL and what form to ask
for.

```jsonc
{
  "formFieldCatalog": {                       // reusable field defs
    "confirm": { "type": "boolean", "title": "I confirm this operation", "default": false },
    "reason":  { "type": "string", "minLength": 3, "maxLength": 200 }
    // ... seven more (email/integer/enum/oneOf/multi-select/anyOf)
  },
  "agents": [{
    "id": "calculator",
    "tools": [
      { "name": "calculator_add",      "elicitationMethod": null },
      { "name": "calculator_subtract", "elicitationMethod": null },
      { "name": "calculator_multiply", "elicitationMethod": null },
      { "name": "calculator_divide",
        "elicitationMethod": "FORM",
        "formFields":     ["confirm"],
        "requiredFields": ["confirm"] },
      { "name": "calculator_delete_history",
        "elicitationMethod": "URL" },
      { "name": "calculator_export_audit_log",
        "elicitationMethod": "CIBA" }
    ]
  }]
}
```

- `elicitationMethod`: one of `FORM`, `URL`, `CIBA`, `BACKCHANNEL`*, or
  `null` (no HITL).
- `formFields`: subset of `formFieldCatalog` keys, in display order. Empty
  list = consent-only (no fields, just the Submit action).
- `formSchema` (alternative to `formFields`): inline JSON Schema, used
  verbatim. Escape hatch for ad-hoc one-offs.

*`BACKCHANNEL` planned (MCP `-32042` retry pattern); not built yet.

### Server / timeouts: `src/main/resources/application-gateway.yaml`

```yaml
spring:
  ai:
    mcp:
      server:
        request-timeout: 15m              # SDK outbound timeout — must exceed max-timeout below

rsa:
  hitl:
    elicitation:
      timeout: 10m                        # effective wait, clamped into [min, max]
      min-timeout: 5s
      max-timeout: 10m
    approval:
      base-url: http://localhost:8080     # used to build /approve/{id} URLs in URL-mode
```

The gateway logs the effective timeout + warns loudly if SDK and HITL
timeouts are misaligned.

### Other profiles

| Maven execution | Profile | Main class | Port |
|---|---|---|---|
| `spring-boot:run@calculator` | `calculator` | `CalculatorApplication` | 9001 (HTTP MCP) |
| `spring-boot:run@gateway` | `gateway` | `GatewayApplication` | 8080 (HTTP MCP + /approve) |
| `spring-boot:run@gateway-stdio` | `gateway-stdio` | `GatewayStdioApplication` | stdio (no port) — for clients that spawn MCP servers as subprocesses |
| `spring-boot:run@authchannel` | `authchannel` | `AuthChannelApplication` | 9091 (HTTP — Keycloak CIBA channel + Slack interactivity) |
| `spring-boot:run@client` | `client` | `ClientApplication` | — (terminal REPL) |

---

## Project layout

```
src/main/java/ai/korza/poc/
├── calculator/                # backend MCP server (HITL-unaware)
│   ├── CalculatorApplication.java
│   ├── config/CalculatorConfig.java
│   └── tools/CalculatorTools.java     # @Tool: add/subtract/multiply/divide/delete_history
│
├── gateway/                   # HITL gateway: MCP server + MCP client + policy
│   ├── GatewayApplication.java        # HTTP variant (:8080)
│   ├── GatewayStdioApplication.java   # stdio variant
│   ├── config/                        # GatewayMcpConfig, StdioTransportConfig
│   ├── controller/ApprovalController.java   # GET/POST /approve/{id}
│   ├── exception/                     # ApiError + GlobalExceptionHandler
│   ├── hitl/                          # the HITL machinery
│   │   ├── ApprovalProvider.java      # port (FORM, URL, CIBA, …)
│   │   ├── FormApprovalProvider.java  # in-band form elicitation
│   │   ├── UrlApprovalProvider.java   # out-of-band URL elicitation
│   │   ├── CibaApprovalProvider.java  # OIDC CIBA — out-of-band via IdP
│   │   ├── KeycloakCibaClient.java    # HTTP wrapper for Keycloak CIBA endpoints
│   │   ├── CibaJwtValidator.java      # Nimbus JOSE+JWT — JWKS-cached JWT validation
│   │   ├── CibaProperties.java        # CIBA config
│   │   ├── CibaProtocolException.java
│   │   ├── PendingApprovals.java      # in-memory state for in-flight URL approvals
│   │   ├── HitlOrchestrator.java      # policy lookup + provider dispatch
│   │   ├── HitlPolicy.java            # port
│   │   ├── JsonFileHitlPolicy.java    # manifest-backed impl
│   │   ├── ElicitationProperties.java # bounded timeouts
│   │   └── HitlConfig.java
│   └── tool/                          # GatewayToolCallback{,Provider} — proxy + HITL gate
│
├── authchannel/               # Keycloak CIBA "phone" app (:9091) — only used in CIBA flow
│   ├── AuthChannelApplication.java
│   ├── config/                        # AuthChannelProperties, Clock/Jackson beans
│   ├── controller/
│   │   ├── AuthChannelController.java       # POST /authentication-channel (Keycloak) + browser /approve
│   │   └── SlackInteractionController.java  # POST /authentication-channel/slack/interact
│   ├── service/
│   │   ├── PendingDecisions.java            # in-memory registry of CIBA pending entries
│   │   └── KeycloakCallbackClient.java      # POSTs SUCCEED/CANCELLED back to Keycloak
│   ├── notification/                        # NotificationChannel port + impls
│   │   ├── NotificationChannel.java         # strategy port
│   │   ├── BrowserOnlyChannel.java          # logs URL only (fallback)
│   │   ├── SlackBotChannel.java             # posts Block Kit DM via chat.postMessage
│   │   ├── SlackSignatureVerifier.java      # HMAC-SHA256 verification of Slack callbacks
│   │   ├── SlackRawBodyFilter.java          # caches raw body to bypass Spring form-decoding
│   │   ├── CachedBodyHttpServletRequest.java
│   │   └── SlackProperties.java
│   ├── dto/                                 # KeycloakChannelRequest, DecisionStatus
│   └── exception/                           # ApiError + GlobalExceptionHandler
│
├── client/                    # terminal REPL (LLM + MCP client)
│   ├── ClientApplication.java
│   ├── ChatRepl.java                  # streaming REPL loop
│   ├── TerminalElicitationHandler.java  # @McpElicitation handler — FORM + URL flows
│   ├── SchemaFieldPrompter.java       # typed terminal prompts (boolean/enum/array/…)
│   └── config/                        # ChatClientConfig, TerminalIoConfig
│
└── common/                    # DTOs, value records shared across modules
    ├── ApprovalContext / ApprovalDecision / ApprovalOutcome
    ├── ElicitationMethod (enum)
    ├── AgentManifest (records modeling agents-and-tools.json)
    ├── CalculationResult / HistoryClearedResult
    └── config/DotenvEnvironmentPostProcessor.java   # loads .env at startup
```

Conventions across the codebase (per the repo's coding-principles):

- DTOs as **records**; no Lombok on data classes.
- **Constructor injection only**; `final` on fields and parameters.
- **`Clock`** injected (never `Instant.now()` inside services).
- Errors → **`ApiError`** via `GlobalExceptionHandler`. Never raw stack traces
  to the client.
- Thin controllers, thin tool methods.

---

## Logs & debugging

| Source | How to read |
|---|---|
| **Gateway** | The terminal running `spring-boot:run@gateway`. INFO logs the tool catalogue + HITL outcomes (`>> ELICIT FORM`, `<< ELICIT URL`, etc.). DEBUG-level `io.modelcontextprotocol` + `org.springframework.ai.mcp` are enabled by default — toggle in `application-gateway.yaml`. |
| **Backend** | Terminal running `@calculator`. Each tool invocation logs `>> TOOL CALL` / `<< TOOL DONE`. |
| **Client REPL** | Stays focused on the chat; minor diagnostics on stderr. |
| **Gateway in stdio mode** | `/tmp/gateway-stdio.log` (file appender configured in `logback-gateway-stdio.xml`). |

Common shapes worth grepping for:

```bash
grep -E ">> ELICIT|<< ELICIT|Gateway forwarding|Gateway gated|TOOL CALL|TOOL DONE" <log-file>
```

---

## Smoke checks (no LLM required)

You can poke the gateway directly without going through the REPL.

```bash
# /mcp accepts JSON-RPC POSTs; bare GET will 4xx but proves the port is bound
curl -i http://localhost:8080/mcp

# Approval page for a non-existent id → ApiError 404
curl -i http://localhost:8080/approve/00000000-0000-0000-0000-000000000000

# Approval POST with a bad action → ApiError 400
curl -i -X POST -d 'action=invalid' http://localhost:8080/approve/00000000-0000-0000-0000-000000000000

# Inspect the MCP server interactively (renders elicitation natively too)
npx -y @modelcontextprotocol/inspector
# then point it at http://localhost:8080/mcp
```

---

## Setting up CIBA (Keycloak + Slack + ngrok)

This section walks through enabling the third elicitation mode — **OIDC CIBA**
— end-to-end. With this, the tool `calculator_export_audit_log` (already in
the manifest, flagged `CIBA`) becomes invocable: ask the REPL to "export the
audit log", get a Slack DM on your phone, tap Approve, and the call resumes
through the gateway to the backend.

Skip this section if you only want the FORM/URL demo above.

### What you'll have running

In addition to the three processes (calculator, gateway, client) you already
have, three new pieces:

| Piece | Where | Role |
|---|---|---|
| Native Keycloak | port 9090 | OIDC IdP — CIBA endpoints, JWKS, user directory |
| Auth-channel app | port 9091 | Receives Keycloak's HTTP-channel POST, dispatches Slack DM, captures decision |
| ngrok tunnel | static domain → :9091 | Public HTTPS for Slack interactivity (optional — only if you want one-tap-in-Slack buttons) |

Plus an outbound dependency:

| Service | Used for |
|---|---|
| Slack workspace + custom app | Outbound DM with approval link; optional interactivity webhook |

### Step 1 — Native Keycloak

Download Keycloak 26.x from https://www.keycloak.org/downloads and extract
it as a sibling directory:

```bash
# In /Users/alan/Desktop/POCs/RSA_HITL_FINAL/ (or wherever you keep this project)
curl -L https://github.com/keycloak/keycloak/releases/download/26.6.3/keycloak-26.6.3.zip -o keycloak.zip
unzip keycloak.zip
```

Add the CIBA HTTP-channel SPI configuration to `keycloak-26.6.3/conf/keycloak.conf`:

```
spi-ciba-auth-channel-provider=ciba-http-auth-channel
spi-ciba-auth-channel-ciba-http-auth-channel-http-authentication-channel-uri=http://localhost:9091/authentication-channel
http-access-log-enabled=true
http-access-log-pattern=combined
```

Start Keycloak on port 9090:

```bash
cd keycloak-26.6.3
bin/kc.sh start-dev --http-port 9090
```

Wait for `Listening on: http://0.0.0.0:9090` (~25s on first start). Open
http://localhost:9090/admin and set the bootstrap admin password.

### Step 2 — Realm, user, CIBA client

In the Keycloak admin console:

1. **Create realm**: top-left dropdown → *Create realm* → name `rsa-hitl`
2. **Create user**: *Users* → *Add user* → username `approver`, email
   `approver@rsa.dev`, Email verified ON → *Create*. Then *Credentials* tab
   → *Set password* → uncheck *Temporary* → save. (The password content
   isn't actually used in our CIBA flow — only `login_hint` matters.)
3. **Create CIBA client**: *Clients* → *Create client* → *OpenID Connect*
   → Client ID `rsa-hitl-gateway` → *Next* → toggle **Client authentication
   ON** → uncheck *Standard flow*, *Direct access grants*, *Implicit*, and
   *Service accounts roles* → check **OIDC CIBA Grant** → *Save*. Then
   *Credentials* tab → copy the **Client secret** (you'll paste it in
   step 4).

Sanity-check that CIBA is advertised:

```bash
curl -s http://localhost:9090/realms/rsa-hitl/.well-known/openid-configuration \
  | python3 -c "import json,sys;d=json.load(sys.stdin);print('CIBA endpoint:', d.get('backchannel_authentication_endpoint','(MISSING)'))"
```

Should print:
```
CIBA endpoint: http://localhost:9090/realms/rsa-hitl/protocol/openid-connect/ext/ciba/auth
```

### Step 3 — Slack app provisioning

Create an app at https://api.slack.com/apps → *From scratch* → name
`RSA-HITL Approvals`, pick your workspace.

- **OAuth & Permissions → Bot Token Scopes**: add `chat:write` and
  `im:write`
- *Install to workspace* → copy the **Bot User OAuth Token** (`xoxb-...`)
- **Basic Information → App Credentials**: copy the **Signing Secret**
- In Slack itself: click your profile picture → ⋯ → *Copy member ID*
  (looks like `U01ABC2DEF3`) — this is the approver's Slack user ID

### Step 4 — Wire `.env` and the gateway YAML

Edit the project root `.env` (gitignored) and add:

```
SLACK_ENABLED=true
SLACK_BOT_TOKEN=xoxb-...                       # from step 3
SLACK_SIGNING_SECRET=...                       # from step 3
SLACK_RECIPIENT_USER_ID=U01ABC2DEF3            # from step 3
SLACK_ALLOWED_APPROVERS=U01ABC2DEF3            # comma-separated allow-list
```

Edit `src/main/resources/application-gateway.yaml` and paste the Keycloak
client secret into `rsa.hitl.ciba.client-secret`. The issuer is already
pointed at `http://localhost:9090/realms/rsa-hitl`.

### Step 5 — ngrok (optional — only for one-tap Slack buttons)

If you want the Approve/Decline buttons *inside Slack* to work (vs just
opening the approval link in a browser), Slack's interactivity webhook
needs a public HTTPS URL pointing at the auth-channel:

```bash
brew install ngrok                              # if not installed
ngrok config add-authtoken <your-token>         # one-time, free signup at ngrok.com
ngrok http --domain=<your-static-domain> 9091   # static domain on free plan
```

In your Slack app: **Interactivity & Shortcuts** → ON → *Request URL* =
`https://<ngrok-domain>/authentication-channel/slack/interact` → *Save*.

If you skip this step, the Slack DM still arrives with the binding text +
a fallback link the approver can click to open the browser approval page.

### Step 6 — Run all five processes

In separate terminals (in order):

```bash
# Terminal A — Keycloak (already running from step 1)

# Terminal B — Calculator backend (must be up before the gateway starts)
./mvnw spring-boot:run@calculator

# Terminal C — Auth-channel (must be up before Keycloak POSTs to it)
./mvnw spring-boot:run@authchannel

# Terminal D — Gateway (loads JWKS from Keycloak at startup)
./mvnw spring-boot:run@gateway

# Terminal E — ngrok (only if you want one-tap Slack buttons)
ngrok http --domain=<your-static-domain> 9091

# Terminal F — REPL client
./mvnw spring-boot:run@client
```

In Terminal D (gateway) you should see at startup:

```
HitlOrchestrator wired with providers: [FORM, URL, CIBA]
CibaJwtValidator wired with JWKS URI: http://localhost:9090/realms/rsa-hitl/protocol/openid-connect/certs
Gateway registered tool: calculator_export_audit_log
```

### Step 7 — Drive the CIBA flow

In the REPL:

```
you> export the audit log
```

Expected log sequence:

- **Gateway (D)**: `>> ELICIT CIBA  calculator_export_audit_log ... binding="approve_calculator_export_audit_log"`
- **Gateway (D)**: `>> CIBA AUTH    POST http://localhost:9090/realms/rsa-hitl/.../auth ...` then `<< CIBA AUTH    auth_req_id=...`
- **Auth-channel (C)**: `=== APPROVAL REQUIRED ===` banner with binding + Slack recipient
- **Auth-channel (C)**: `>> SLACK DM     posted to U01ABC2DEF3 for pending <uuid>`
- **Your phone**: Slack DM — "🔔 Approval Required" with Approve / Decline buttons + fallback link

Tap **✅ Approve** in Slack (or open the link and click Approve in the browser):

- **Auth-channel (C)**: `<< SLACK CLICK  user=U01... decision=SUCCEED ...` then `>> KC CALLBACK  POST .../auth/callback`
- **Gateway (D)** (next 5-second poll): `<< ELICIT CIBA  calculator_export_audit_log -> GRANTED (sub=...)`
- **Gateway (D)**: `Gateway forwarding calculator_export_audit_log to backend`
- **Calculator (B)**: `>> TOOL CALL  calculator_export_audit_log()` then `<< TOOL DONE  ... exportId=exp-<uuid>`
- **REPL (F)**: LLM wrap-up — "Audit log exported, id is exp-..."

### Troubleshooting

- **`invalid_binding_message` from Keycloak** — Keycloak enforces a strict
  binding-message rule (max 50 chars, only `[a-zA-Z0-9_.-]`). The gateway's
  `CibaApprovalProvider.sanitizeBindingMessage` already handles this; you
  shouldn't hit it unless you change the binding format.
- **`server_error: Unexpected response from authentication device`** —
  Keycloak's HTTP channel SPI requires **`201 Created`** from the
  auth-channel, not `200 OK`. `AuthChannelController.receive` returns 201;
  this should never fire unless that code regresses.
- **Slack signature verification fails with "HMAC mismatch"** — usually one
  of: (a) the signing secret in `.env` differs from what Slack has, or
  (b) the request body was decoded/re-encoded before HMAC. The
  `SlackRawBodyFilter` + `CachedBodyHttpServletRequest` pipeline guards
  against (b); if you still hit (a), regenerate the secret in Slack's
  *Basic Information* page and update `.env`.
- **Slack DM arrives but tapping the in-message button does nothing** —
  Slack interactivity needs the public ngrok URL configured in the app's
  *Interactivity & Shortcuts* page. Verify it matches the running ngrok
  tunnel. If interactivity is unavailable, the fallback browser link in
  the DM still works.

### Related documents

- `HITL-ARCHITECTURE.md` — production-target HITL design (gateway pipeline,
  IdP responsibilities, comparison of in-band vs out-of-band approval)
- `SEQUENCE.md` — full token-by-token sequence diagram for our CIBA flow
- `CIBA-REVAMP-FLOW.md` — proposed simpler alternative using Authorization
  Code Flow + a Keycloak-protected approval page (no CIBA, no auth-channel)

---

## Known limitations

These are deliberate scope cuts, not bugs. Each has a path to remove it.

- **In-memory state.** `PendingApprovals` is a `ConcurrentHashMap`; restarts
  lose in-flight URL approvals. The orchestrator's design accommodates a
  Postgres-backed repository drop-in.
- **No durable state machine, sweeper, or audit log.** Outcomes are logged to
  stdout/stderr only. Late-approval rejection and idempotent re-triggering
  are not implemented.
- **No identity binding.** A stub `userSub` is in the records but unused;
  approvals are not bound to authenticated users.
- **No `BACKCHANNEL` (`-32042`) provider** — modeled in the
  `ElicitationMethod` enum but not yet implemented. Adding it is a new
  `ApprovalProvider` impl; orchestrator and policy unchanged.
- **Authentication to backends** is not implemented (the calculator needs
  none). Real connectors will require per-tenant OAuth tokens stored in the
  gateway.

### Auth posture — honest gap (POC scope cut)

The CIBA flow (Stage 7) proves the *wire protocol* end-to-end against a real
Keycloak. **It does not yet implement the JWT-validation posture a production
deployment would require.** Documented here so it's not mistaken for a
"finished" state:

| Place where a prod app would validate a JWT                       | What we do today                                                     |
|-------------------------------------------------------------------|----------------------------------------------------------------------|
| **Auth-channel** receiving Keycloak's channel POST                | Extract bearer string, store, echo back on `/callback`. **No signature/iss/aud/exp check.** Keycloak ends up validating it on the callback round-trip, but our app doesn't. |
| **Gateway** receiving the CIBA `access_token` from Keycloak       | **✅ Verified** — Nimbus JOSE+JWT validates signature against the realm's JWKS, plus `iss`, `exp`, and `azp == client_id`. Invalid tokens flip GRANTED to EXPIRED. |
| **Gateway → calculator backend**                                  | No auth at all. CIBA-issued access token is logged in evidence then thrown away (L1 design: gate-only). |
| **MCP client → gateway**                                          | No auth at all. Anyone reaching `:8080/mcp` can call tools.          |
| **Auth-channel approval page** (`/approve/{id}`)                  | No login wall. Anyone with the link can click Approve.               |

**Why we did it this way:** the POC is localhost-only, single-laptop, and the
goal at this stage is to exercise the *flow shape* — gateway pauses, IdP
delegates to channel, channel collects human decision, gateway resumes — not
the production auth posture. Adding JWT validation at every hop would have
expanded scope without illuminating the CIBA wire protocol.

**What production would need on top of what's here:**
1. **Auth-channel** — Spring Security `oauth2-resource-server` validating
   Keycloak-issued JWTs against the realm's JWKS (signature, `iss`, `aud`,
   `exp`).
2. **Gateway → backend** — forward the CIBA-issued access token as `Bearer`;
   backend validates the same way. Upgrades L1 ("gate-only") to L2
   ("token-bound authorisation").
3. **MCP client → gateway** — service-account JWT or per-tenant OAuth token
   on the inbound MCP transport.
4. **Approval page** — login wall before showing Approve buttons; verify the
   logged-in `sub` matches the pending decision's `login_hint` (or is in an
   allow-list).

Each of (1)–(4) is a known, scoped task — none would change the CIBA flow's
shape, only what's verified at each hop.
- **Client elicitation support across MCP hosts varies.** As of this writing:
  - Our terminal REPL → ✅ full FORM + URL support (stdio handler).
  - MCP Inspector → ✅ full FORM + URL support (native UI).
  - **Goose Desktop** → ✅ full FORM + URL support over `streamable_http`
    (see *Connecting Goose Desktop* below).
  - Claude Code (`claude` CLI) → ✅ declares elicitation, renders in
    interactive sessions; `-p` non-interactive mode auto-cancels (no TTY).
  - Claude Desktop main chat → ❌ doesn't declare elicitation capability in
    current builds.
  - Claude Code panel inside Claude Desktop → ❌ uses a different internal
    client that doesn't declare elicitation.

Our gateway is spec-compliant; it lights up automatically on any client that
declares the capability.

### Connecting Goose Desktop

Goose's [Streamable HTTP](https://block.github.io/goose) extension is the
simplest path — Goose connects to the running HTTP gateway directly, no
subprocess.

Add the following block to `~/.config/goose/config.yaml` under `extensions:`
(restart Goose afterwards):

```yaml
  rsa-hitl-gateway:
    enabled: true
    type: streamable_http
    name: rsa-hitl-gateway
    description: HITL gateway for the calculator MCP backend.
    uri: http://localhost:8080/mcp
    envs: {}
    env_keys: []
    headers: {}
    timeout: 1000
    bundled: null
    available_tools: []
```

> ⚠️ The field name is **`uri:` (not `url:`)** and **`headers: {}`** is
> required — Goose silently drops malformed entries.

Both backends (`./mvnw spring-boot:run@calculator` and `./mvnw spring-boot:run@gateway`)
must be running before Goose launches.

---

## Roadmap

| Stage | What it adds |
|---|---|
| ✅ 1 | Walking skeleton (client + backend, no HITL) |
| ✅ 2 | FORM elicitation, full field-type coverage, configurable timeouts |
| ✅ 3 | URL elicitation, browser approval page, in-memory state |
| ✅ 6 (early) | Gateway/backend split (proxy + HITL out of the backend) |
| ✅ 7 (L1) | CIBA via real Keycloak — gate-only (token issued, validated, not forwarded) |
| ✅ 8 | Slack `NotificationChannel` — Block Kit Approve/Decline via Slack push + interactivity webhook with HMAC verification |
| ✅ 9a | Gateway-side JWT validation against Keycloak's JWKS (signature, `iss`, `exp`, `azp`) |
| ⏭ 4 | MCP backchannel (`-32042`) + client retry |
| ⏭ 5 | Durable state (Postgres) + sweeper + late-approval rejection + audit table |
| ⏭ 7 (L2) | CIBA token-bound authorisation — gateway forwards verified identity downstream |
| ⏭ 9b | Identity-binding tightening: per-tool approver resolution, login_hint↔Slack-user mapping, allow-list per binding |

---

## Stack

- **Java 21** (records, virtual threads)
- **Spring Boot 4.0.6** (`spring-boot-starter-parent`)
- **Spring AI 2.0.0-M8** (`spring-ai-starter-mcp-server-webmvc`,
  `spring-ai-starter-mcp-client`, `spring-ai-starter-model-anthropic`)
- **MCP Java SDK 2.0.0-M3** (`io.modelcontextprotocol.sdk:mcp-core`)
- **MCP spec: 2025-11-25**
- Build: **Maven Wrapper** (no global Maven required).
