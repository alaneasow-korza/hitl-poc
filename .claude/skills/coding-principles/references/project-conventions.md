# Project Conventions (rsa-1)

Project-specific code-writing rules for the **rsa-1** Spring Boot service. Apply these alongside the SOLID principles in `SKILL.md`. Where these conventions and the SOLID guide overlap, the more specific rule wins.

## Stack constraints

- **Java 21** — prefer modern syntax: records, pattern matching, `var` where it aids readability.
- **Spring Boot 3.4.x** via `spring-boot-starter-parent` — no version overrides on managed dependencies.
- **Maven only** — no Gradle.
- **Lombok** used sparingly: never `@Data` on entities/JPA objects, never on records.

## Architecture

- **Layered package layout** under `ai.korza.poc`: `controller / service / dto / config / exception`. Extend these packages for new features; don't introduce parallel structures without discussion.
- **Controllers stay thin**: validation, mapping, delegation to a service. No business logic. No direct framework client calls (DB, HTTP, queues) in controllers.
- **DTOs are records**. Never expose JPA entities or internal domain objects across the HTTP boundary.
- **Constructor injection only** — no field injection (`@Autowired` on fields), no setter injection.
- **`final` by default** on fields and method parameters where it doesn't hurt readability.
- **Time is injected** via the `Clock` bean (`config.ClockConfig`). No `Instant.now()` / `LocalDateTime.now()` inside services.

## Testing

- Every new endpoint ships with a MockMvc test in the same change.
- Every new service method ships with a unit test. **Do not mock the unit under test.**
- Tests run under the `test` profile (`src/test/resources/application-test.yml`).
- Replace the `Clock` bean with `Clock.fixed(...)` in tests rather than mocking time.
- Assert on response shape, not just HTTP status.

## Error handling

- All errors return the shared `ApiError` shape via `exception.GlobalExceptionHandler`. Never return raw stack traces or framework error responses.
- Throw `ResourceNotFoundException` for missing-entity cases.
- Throw `IllegalArgumentException` for bad input that bypassed validation.
- Let `MethodArgumentNotValidException` flow through for `@Valid` failures — the global handler already maps it.
- Never swallow exceptions. If you catch, you either re-throw, rethrow as a domain exception, or log at ERROR with the exception attached.

## Logging & observability

- Logging is configured in `logback-spring.xml` — per-profile levels (DEBUG in `dev`, INFO in `prod`).
- The console pattern reserves `traceId` / `spanId` MDC slots; don't break the pattern when adding appenders.
- Log levels:
  - **INFO** — state transitions, lifecycle events
  - **DEBUG** — diagnostics
  - **ERROR** (with the exception) — only in `GlobalExceptionHandler` or terminal failure points

## Dependencies & configuration

- **No secrets in `application*.yml`.** Use environment variables (`${ENV_VAR:default}`) or external config.
- **No new runtime dependencies without justification** noted in the PR description (problem solved, alternatives considered, footprint impact).
- Actuator exposure in `prod` is intentionally narrow (`health,info,metrics,prometheus`) — don't widen without security review.
- Build info comes from the `build-info` Maven goal — don't hand-roll a version constant.

## Things to avoid

- Business logic in controllers.
- `new ConcreteService(...)` of infrastructure (DB clients, HTTP clients, mailers) inside services — inject the abstraction instead (see DIP in `SKILL.md`).
- Static helpers holding mutable state.
- Catching `Exception` or `Throwable` outside `GlobalExceptionHandler`.
- Returning entities, framework types, or `Map<String, Object>` from controllers — define a DTO.
- Widening Actuator exposure to "make tests easier."
- Adding fields to existing DTOs without considering API consumers.
