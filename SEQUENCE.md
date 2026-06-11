# RSA-HITL CIBA — End-to-end Sequence

Full HTTP and token flow for one approved `calculator_export_audit_log` call.
GitHub renders the mermaid diagram natively.

## Actors and what credentials they hold

| Actor             | Holds                                                                   | Does not hold                          |
|-------------------|-------------------------------------------------------------------------|----------------------------------------|
| **User (REPL)**   | nothing                                                                 | knows nothing about Keycloak / Slack   |
| **Gateway**       | `client_id` + `client_secret` for the `rsa-hitl-gateway` Keycloak client; cached JWKS (Keycloak's public keys) for local JWT verification | no human credentials                   |
| **Keycloak**      | the user database + signing keys for all tokens it issues               | nothing about MCP or the tool call     |
| **Auth-channel**  | Slack bot token (outbound only)                                         | no Keycloak credentials of its own — only echoes the channel-bearer Keycloak gives it |
| **Slack**         | the bot token's permission to DM                                        | no Keycloak credentials                |
| **Approver**      | a logged-in Slack session + browser                                     | no token material                      |
| **Calculator (backend)** | trusts the gateway-set actor headers (private network boundary)  | no Keycloak credentials, no JWT validation, no Slack code |

## All tokens that appear, ranked by lifetime

| Token                | Minted by | Lifetime           | Purpose                                                                              |
|----------------------|-----------|--------------------|--------------------------------------------------------------------------------------|
| `client_secret`      | (config)  | static             | Authenticates the gateway as a service to Keycloak (Basic auth on every Keycloak call) |
| Slack bot token      | (config)  | static             | Authenticates auth-channel → Slack for outbound DMs (`chat.postMessage`)             |
| `auth_req_id`        | Keycloak  | ~10 min            | Opaque state handle Keycloak uses to track one approval ceremony                     |
| Channel-bearer       | Keycloak  | **one-shot**       | Authenticates the one Keycloak → auth-channel → Keycloak callback round-trip         |
| `access_token` (JWT) | Keycloak  | configurable (~5 min) | Cryptographically signed receipt of approver consent. Gateway verifies it (signature, `iss`, `exp`, `azp`), extracts the actor identity, then propagates that identity to the backend via trusted headers. |
| `id_token` (JWT)     | Keycloak  | configurable       | Identity claims about the approver (`sub`, `email`, ...). Logged for audit; consumed by the gateway only. |
| JWKS (realm keys)    | Keycloak  | rotates ~daily     | Gateway fetches once via `/protocol/openid-connect/certs`, caches in-process, auto-refreshes on key-not-found. Used to verify JWTs **locally** — no Keycloak round-trip per call. |

## Sequence diagram

```mermaid
sequenceDiagram
    autonumber
    actor User
    participant LLM
    participant GW as Gateway
    participant KC as Keycloak
    participant AC as AuthChannel
    participant SL as Slack
    actor Approver
    participant CALC as Calculator

    User->>LLM: export the audit log
    LLM->>GW: tools.call calculator_export_audit_log
    Note over GW: policy = CIBA — pause the tool call

    GW->>KC: POST /ext/ciba/auth (basic auth, login_hint, binding)
    Note over KC: mint auth_req_id #43; channel-bearer
    KC-->>GW: 200 auth_req_id, expires_in, interval

    KC->>AC: POST /authentication-channel (Bearer channel-bearer)
    Note over AC: store pending uuid #61; channel-bearer #43; ctx
    AC->>SL: chat.postMessage (Bearer xoxb-...)
    SL-->>Approver: push notification with link
    AC-->>KC: 201 Created

    loop poll every 5s
        GW->>KC: POST /token grant_type=ciba (basic auth)
        KC-->>GW: 400 authorization_pending
    end

    Approver->>AC: GET /approve/uuid
    AC-->>Approver: HTML approval page

    Approver->>AC: POST /approve/uuid action=approve
    AC->>KC: POST /ext/ciba/auth/callback (Bearer channel-bearer, status SUCCEED)
    Note over KC: mark auth_req_id approved — channel-bearer now dead
    KC-->>AC: 200 OK
    AC-->>Approver: HTML approved page

    GW->>KC: POST /token (next poll)
    Note over KC: mint access_token (JWT) #43; id_token (JWT)
    KC-->>GW: 200 access_token, id_token, token_type Bearer

    opt JWKS not yet cached (first call only)
        GW->>KC: GET /protocol/openid-connect/certs
        KC-->>GW: realm public keys (JWKS)
        Note over GW: cache JWKS in-process
    end

    rect rgb(235, 245, 255)
        Note over GW: ── JWT verification (local, no Keycloak call) ──
        Note over GW: 1. JWS signature against cached JWKS
        Note over GW: 2. iss claim equals expected issuer
        Note over GW: 3. exp not in the past
        Note over GW: 4. azp claim equals our client_id
        Note over GW: → all pass → trust the sub claim
    end

    Note over GW: decision = GRANTED — extract verified sub from JWT

    GW->>CALC: tools.call calculator_export_audit_log<br/>X-RSA-Actor=approver@rsa.dev (verified sub)
    Note over CALC: trusts header (private network)<br/>runs the tool, logs the actor
    CALC-->>GW: status, exportId, exportedAt

    GW-->>LLM: tool result
    LLM-->>User: exported, id is exp-...
```

## Key invariants

1. **The gateway never sees the channel-bearer.** That token lives only between Keycloak and the auth-channel, for one specific approval.
2. **The auth-channel never holds Keycloak credentials of its own.** It echoes the channel-bearer Keycloak provided. No long-lived secret tying the auth-channel to Keycloak.
3. **The backend (Calculator) never sees Keycloak or Slack.** It only knows MCP. Gateway is the seam.
4. **The gateway never asks the user for credentials.** It identifies which user *should* be approving via the `login_hint` (in our POC, configured statically as `approver@rsa.dev`). The actual identity assertion is something Keycloak produces.
5. **Pause/resume is contained in the gateway's polling loop.** The MCP `tools/call` request stays open on the gateway from step 3 through step 24. From the LLM's perspective there is one slow tool call, not a multi-step dance.

## Identity propagation to backends

The gateway is the **single authentication and authorization boundary**. Once Keycloak issues the access token at the end of the CIBA flow:

1. The gateway verifies the token (signature against cached JWKS, `iss`, `exp`, `azp`).
2. The gateway extracts the verified identity claims (`sub`, email, roles).
3. The gateway forwards the original MCP tool call to the backend, attaching the identity as a set of trusted HTTP headers (e.g. `X-RSA-Actor`, `X-RSA-Sub`, `X-RSA-Roles`).
4. The backend reads those headers and uses them for audit / authorization decisions on its own data.

**The backend never validates the JWT.** It does not embed Keycloak libraries, fetch JWKS, or know what an OIDC client is. It only trusts headers set by the gateway — and that trust is grounded in the network boundary between them.

### Why concentrate auth at the gateway

For an MCP HITL deployment that integrates many backend tool servers, having every backend re-validate JWTs against Keycloak's JWKS would mean:

- Every backend team owns Keycloak configuration, JWKS clients, dependency upgrades
- The gateway loses its single-enforcement-point property — every backend becomes part of the security perimeter
- Operational and audit complexity multiplies with backend count

Centralising the validation at the gateway preserves the **single integrity boundary**: the gateway is identity- and HITL-aware; every backend stays focused on its business logic. This is the standard API-gateway pattern, and it's what lets the architecture scale to hundreds of MCP tool integrations without each team having to learn IAM.

### How the gateway can prove its identity to the backend

The forwarding mechanism is an operational choice (not a protocol concern). Any of these patterns preserve the property "gateway is the single enforcement point; backend stays dumb":

| Pattern | What the gateway sends | How the backend trusts it |
|---|---|---|
| Trusted header on private network | `X-RSA-Actor`, `X-RSA-Sub`, `X-RSA-Roles` | Backend only listens on a private network reachable from the gateway |
| mTLS + headers | Same headers, plus a client certificate | Mutual TLS proves the caller is the gateway |
| Service mesh sidecar | Gateway forwards the original JWT; an Istio/Linkerd sidecar at the backend validates | Mesh enforces the boundary; backend code never sees it |
| Re-issued internal JWT | A short-lived JWT signed by the gateway's key with the verified identity copied | Backend trusts only the gateway's signing key (single config) |

For most deployments, the trusted-header-on-private-network option is the right default. The other patterns address harder constraints (untrusted networks, regulatory compliance, mesh-native infra) without changing the conceptual shape.

### What this means for the diagram

The sequence diagram above shows the gateway calling the backend with the `X-RSA-Actor` header set to the verified `sub` from the access token. The CIBA flow, JWT verification, and pause/resume are all intact and self-contained at the gateway; the call to the backend is a normal MCP `tools/call` enriched with the trusted-identity header. No new round-trips, no per-call Keycloak hits, no per-backend identity code.
