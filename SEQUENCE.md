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
| **Calculator**    | nothing                                                                 | no auth at all in L1 — just runs tools |

## All tokens that appear, ranked by lifetime

| Token                | Minted by | Lifetime           | Purpose                                                                              |
|----------------------|-----------|--------------------|--------------------------------------------------------------------------------------|
| `client_secret`      | (config)  | static             | Authenticates the gateway as a service to Keycloak (Basic auth on every Keycloak call) |
| Slack bot token      | (config)  | static             | Authenticates auth-channel → Slack for outbound DMs (`chat.postMessage`)             |
| `auth_req_id`        | Keycloak  | ~10 min            | Opaque state handle Keycloak uses to track one approval ceremony                     |
| Channel-bearer       | Keycloak  | **one-shot**       | Authenticates the one Keycloak → auth-channel → Keycloak callback round-trip         |
| `access_token` (JWT) | Keycloak  | configurable (~5 min) | Cryptographically signed receipt of approver consent. L1 logs; L2 forwards downstream. |
| `id_token` (JWT)     | Keycloak  | configurable       | Identity claims about the approver (`sub`, `email`, etc.). L1 logs.                  |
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

    Note over GW: decision = GRANTED (sub from verified JWT)<br/>L1: log claims, do not forward token

    GW->>CALC: tools.call calculator_export_audit_log (no auth in L1)
    Note over CALC: HITL-unaware backend runs the tool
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

## L1 vs L2 in this diagram

The diagram describes the POC's **L1** (gate-only with JWT verification) flow. At L2:

- The `Gateway → Calculator` call would carry `Authorization: Bearer <access_token>`
- Calculator validates the JWT against Keycloak's JWKS locally (the same JWKS the gateway already caches)
- Calculator's audit log records the verified `sub` claim as the operation's actor

Nothing else in the diagram changes between L1 and L2 — the CIBA wire protocol is the same, the gateway's JWKS fetch + verification step stays, and only the **forwarding** of the verified token to the backend is added. The cryptographic verification of the token *exists today* at the gateway; L2 just propagates the resulting identity downstream.
