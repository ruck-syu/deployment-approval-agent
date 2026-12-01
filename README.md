# Deployment Approval Agent

An AI agent that reviews software deployment requests, gathers context with tool calls (the diff, test results,
recent incidents, service tier), scores the risk, and then either auto-approves the deploy or pauses it for a
human. The language model only **advises**. A deterministic policy engine **decides**, and the model can raise
the bar for approval but never lower it. Every step is a persisted state transition in Postgres, so a pending
approval survives the free-tier container being stopped, and every tool call, model output, policy decision and
human action is written to an append-only audit log. Built with Java 21, Spring Boot 3.5, PostgreSQL, Flyway,
LangChain4j (Gemini or Ollama) and Testcontainers. The whole thing runs at zero cost on Render, Neon and the
Gemini free tier.

[![CI](https://github.com/ruck-syu/deployment-approval-agent/actions/workflows/ci.yml/badge.svg)](https://github.com/ruck-syu/deployment-approval-agent/actions/workflows/ci.yml)
[![Open in GitHub Codespaces](https://img.shields.io/badge/Open%20in-Codespaces-24292f?logo=github)](https://codespaces.new/ruck-syu/deployment-approval-agent?quickstart=1)

![Demo: a risky payments deploy is paused, the approver asks the agent a question, then approves](docs/demo.gif)

## Try it

The demo needs no API key. Without one, the rule-based assessor makes the assessments. On first start, six demo
scenarios are loaded, so there is something to click right away.

| | How | Needs |
|---|---|---|
| **In your browser** | [Open in Codespaces](https://codespaces.new/ruck-syu/deployment-approval-agent?quickstart=1). The app starts by itself and opens on port 8080 (about 2 minutes). | A GitHub account |
| **On your machine** | `git clone https://github.com/ruck-syu/deployment-approval-agent && cd deployment-approval-agent && docker compose up`, then open http://localhost:8080 | Docker |
| **Your own hosted copy** | [Deploy to Render](#deploy-free-tier) with Neon Postgres and a Gemini key, all on free tiers | Render, Neon and Google accounts |

Then:
1. Open **payments-api**. It's paused because it touches payments code and a migration on a tier-1 service.
2. Type a question under *Waiting for a human decision* and click **Ask the agent a question**. The agent
   re-assesses and answers, and the `human-already-involved` rule keeps it with a human.
3. Click **Approve**, and follow the audit trail through to the (simulated) deploy.

Set `RISK_ASSESSOR=gemini` and `GEMINI_API_KEY` in `.env` to have Gemini do the assessments and answer the questions.

## Where to look

| Concern | Code |
|---|---|
| State machine; illegal transitions rejected | [`DeploymentStateMachine`](src/main/java/com/deployagent/deployment/DeploymentStateMachine.java), [`TransitionService`](src/main/java/com/deployagent/deployment/TransitionService.java) |
| DB-backed job queue (`FOR UPDATE SKIP LOCKED`), resuming on restart | [`JobRepository`](src/main/java/com/deployagent/job/JobRepository.java), [`JobWorker`](src/main/java/com/deployagent/job/JobWorker.java), [`StartupRecovery`](src/main/java/com/deployagent/workflow/StartupRecovery.java) |
| LLM behind an interface, fallback chain, "never less strict" guard | [`RiskAssessor`](src/main/java/com/deployagent/assessment/RiskAssessor.java), [`GuardedRiskAssessor`](src/main/java/com/deployagent/assessment/GuardedRiskAssessor.java), [`LlmRiskAssessor`](src/main/java/com/deployagent/assessment/llm/LlmRiskAssessor.java) |
| Structured output validation | [`RiskOutputParser`](src/main/java/com/deployagent/assessment/llm/RiskOutputParser.java), versioned prompt in [`prompts/`](src/main/resources/prompts/) |
| Deterministic policy engine | [`PolicyRules`](src/main/java/com/deployagent/policy/PolicyRules.java), [`PolicyEngine`](src/main/java/com/deployagent/policy/PolicyEngine.java) |
| Approval timeouts and escalation | [`ApprovalService`](src/main/java/com/deployagent/approval/ApprovalService.java) |
| Append-only audit log (enforced by a DB trigger) | [`V1__init.sql`](src/main/resources/db/migration/V1__init.sql), [`AuditLog`](src/main/java/com/deployagent/audit/AuditLog.java) |
| Metrics and trace IDs | [`DeploymentMetrics`](src/main/java/com/deployagent/observability/DeploymentMetrics.java), [`TraceIdFilter`](src/main/java/com/deployagent/web/TraceIdFilter.java) |
| Rate limiting, size limits, CORS | [`web/`](src/main/java/com/deployagent/web/) |
| Real `getDiff` from the GitHub REST API (allowlisted repos, pagination, size limits) | [`GitHubDiffTool`](src/main/java/com/deployagent/context/github/GitHubDiffTool.java) |
| Eval suite | [`evals/scenarios.json`](evals/scenarios.json), [`DeploymentEvalIT`](src/test/java/com/deployagent/eval/DeploymentEvalIT.java), [`evals/results.md`](evals/results.md) |

There are 354 tests: unit tests for every policy rule and combination, every state transition and the parser, plus
Testcontainers integration tests against a real Postgres. They cover the workflow, the job queue, restart
recovery, approval escalation, the fallback paths, rate limiting, and a health endpoint proven not to touch the
database.

## Architecture

```mermaid
flowchart LR
    UI["Static UI<br/>(served by the app or GitHub Pages)"] -->|REST| API
    subgraph App["Spring Boot app (one 512 MB container)"]
        API["REST API<br/>rate limit · size limit · CORS · trace id"] --> SVC[DeploymentService]
        SVC -->|"insert request + job<br/>(one transaction)"| DB
        W["JobWorker<br/>SKIP LOCKED"] --> WF[WorkflowEngine]
        WF --> CG[ContextGatherer]
        CG --> T1[getDiff]
        CG --> T2[getTestResults]
        CG --> T3[getRecentIncidents]
        CG --> T4[getServiceTier]
        WF --> GA[GuardedRiskAssessor]
        GA -->|configured| LLM["Gemini / Ollama<br/>(tool calling, JSON output)"]
        GA -->|"fallback + baseline"| RB[RuleBasedRiskAssessor]
        LLM -.->|"tool calls"| CG
        WF --> PE["PolicyEngine<br/>(deterministic rules)"]
        PE --> AP[ApprovalService]
        AP -->|timeout| ESC[escalate to backup approver]
        WF --> EX["DeploymentExecutor<br/>(mocked in demo mode)"]
        AUD[(audit_event<br/>append-only)]
    end
    W <-->|poll / claim| DB[(PostgreSQL<br/>Neon)]
    WF --> AUD
    GA --> AUD
    AP --> AUD
    AUD --- DB
```

A request is persisted together with its first job in one transaction. The single worker thread claims due jobs
with `SELECT ... FOR UPDATE SKIP LOCKED` and advances the deployment one state at a time, so a crash at any
point leaves a row that can be resumed. The four tools are interfaces with mock implementations backed by seeded
data. `getDiff` can also read real pull requests and commits from GitHub (see
[Real diffs from GitHub](#real-diffs-from-github)).

## State machine

```mermaid
stateDiagram-v2
    [*] --> RECEIVED
    RECEIVED --> GATHERING_CONTEXT
    GATHERING_CONTEXT --> ASSESSING
    ASSESSING --> APPROVED: policy auto-approves
    ASSESSING --> REJECTED: policy rejects (failing tests)
    ASSESSING --> AWAITING_APPROVAL: a rule needs a human
    AWAITING_APPROVAL --> ASSESSING: approver asks a question
    AWAITING_APPROVAL --> APPROVED: human approves
    AWAITING_APPROVAL --> REJECTED: human rejects
    AWAITING_APPROVAL --> AWAITING_APPROVAL: timeout escalates to backup approver
    APPROVED --> DEPLOYING
    DEPLOYING --> DONE
    DEPLOYING --> FAILED
    RECEIVED --> FAILED: step fails permanently
    GATHERING_CONTEXT --> FAILED
    ASSESSING --> FAILED
    APPROVED --> FAILED
    REJECTED --> [*]
    DONE --> [*]
    FAILED --> [*]
```

Any other transition throws `IllegalStateTransitionException`, and the tests check every pair of states.
`AWAITING_APPROVAL` has no automated way out: a timeout escalates to the next approver and records the
escalation, but it never approves.

## Design decisions

**The LLM advises; deterministic rules decide.** The assessor returns `riskScore`, `level`, `reasons` and
`confidence`, and the policy engine turns them into an outcome. Each rule is a small pure function, and the
decision stores which rules fired:

| Rule | Fires when | Effect |
|---|---|---|
| `failing-tests` | any test failed | reject |
| `production-tier1` | production deploy of a tier-1 service | needs a human |
| `risk-threshold` | `riskScore > 0.5`, or the level is HIGH | needs a human |
| `low-confidence` | `confidence < 0.6` | needs a human |
| `freeze-window` | scheduled Friday from 16:00 IST | needs a human |
| `human-already-involved` | a re-assessment after an approver asked a question | needs a human |
| *(none fired)* | | auto-approve |

The most restrictive effect wins. Thresholds, the timezone, freeze windows and disabled rules are all configurable.
The model can't talk its way past a rule, because rules read the facts (test results, tier, schedule) directly
from the gathered context, not from the model's output.

**An LLM can only make an assessment stricter.** Every assessment also runs the rule-based assessor as a
baseline. The stored assessment uses the *higher* of the two risk scores and the *lower* of the two confidences,
so a model that misses a risk factor or is overconfident can't turn a "needs a human" into an auto-approval.
What the model adds is context the rules can't capture: reasons a reviewer can read, answers to the approver's
questions, and catching risks the weights don't.

**Fallback chain: the demo never shows an LLM error.** `GuardedRiskAssessor` runs the configured provider under a
hard timeout. In these cases it uses the rule-based assessor instead and records why:

- the provider is not configured (no API key)
- the daily call cap is reached (counted from stored assessments, so a restart doesn't reset it)
- a timeout
- HTTP 429
- unparseable output after one retry
- any other provider error

Each fallback is recorded as an `ASSESSOR_FALLBACK` audit event and a metric. Every assessment stores the model
name, prompt version, token usage and number of LLM calls.

**The workflow is a persisted state machine, and the queue is a table.** Using Postgres as the queue
(`SKIP LOCKED`) means there is no Redis to host. A job, its deployment row and its audit events change in one
transaction. On boot, `StartupRecovery` re-queues every deployment in an automated non-terminal state and
reclaims jobs a dead process left `RUNNING`. Approval timeouts are rows in the same table, so they survive
restarts too. If they fall due while the service is asleep, they fire as soon as it wakes.

**Everything is auditable.** `audit_event` is append-only: a trigger rejects `UPDATE` and `DELETE`. It records:
- every tool call with its result
- every raw model reply, including rejected ones
- each fallback
- each policy evaluation, with the config it used
- each human decision and escalation
- every state change

Each row carries the deployment's trace ID, which is also in every log line (`[trace=… job=…]`) and in the
`X-Trace-Id` response header.

**Cost-aware by construction.** Several choices keep the demo inside the free tiers:
- `/actuator/health` doesn't touch the database (a test proves it), so an uptime pinger can keep Render warm
  without keeping Neon awake.
- The connection pool closes idle connections after a minute.
- When idle, the job worker sleeps until the next due job or for 10 minutes. That is longer than Neon's 5-minute
  auto-suspend, so an idle demo lets the database sleep.
- The JVM is sized for 512 MB (see the [Dockerfile](Dockerfile)), and a class-data-sharing archive built into the
  image cuts the cold start at 0.1 CPU from about 47 s to 35 s, measured locally with `docker run --cpus=0.1`.

**Human questions re-run the agent.** *Request more info* sends the approver's question back to the assessor,
which re-assesses with the question added and answers it. The deployment then returns to the same approver,
never to auto-approval (`human-already-involved`).

## Eval results

[`evals/scenarios.json`](evals/scenarios.json) holds 40 synthetic deployments, each with an expected outcome:

| Expected outcome | Scenarios |
|---|---|
| auto-approve | 18 |
| needs a human | 15 |
| reject | 7 |

They cover safe changes, sensitive paths (payments, auth, migrations), keyword false positives (`checkout` tests,
a "migration guide" doc), deploy-window edges (Friday 15:30, 16:00 and 23:30), incidents, missing evidence (no
diff, no CI result, unknown service) and failing tests. `DeploymentEvalIT` runs each one through the full
pipeline (job queue, tools, assessor, policy, Postgres) and writes [`evals/results.md`](evals/results.md).

Rule-based assessor (runs in CI on every push, with no API key):

| Metric | Value |
|---|---|
| Agreement with expected outcome | 40/40 (100%) |
| **False approvals** (auto-approved, but expected a human or a rejection) | **0/22 (0%)** |
| Over-escalations / missed rejections | 0/18 / 0/7 |
| Fallback usage | 0/40 |

<!-- Gemini: run `GEMINI_API_KEY=... ./mvnw -Peval test` and copy the numbers from evals/results.md here. -->

What these numbers do and don't mean:
- **The eval earned its keep.** The first run of the rule-based assessor scored 36/40 with **4 false
  approvals**: a small OAuth change and a small migration going to production, a deploy whose diff couldn't be
  fetched, and one with no CI result. The weights were then tuned: sensitive code going to production adds
  risk, and missing evidence on its own drops confidence below the threshold.
- **100% is a regression guard, not an accuracy claim.** The rule-based weights were tuned against these same
  40 scenarios. CI requires 100% agreement, so any change that moves a scenario's outcome fails the build.
- **LLM runs measure something different.** Because of the baseline guard, an LLM can't produce a false approval
  the rules wouldn't. What a Gemini run measures is over-escalation (safe changes sent to a human), fallback
  rate and token cost.

```bash
./mvnw -Peval test                                    # rule-based, ~5 s
GEMINI_API_KEY=... ./mvnw -Peval test                 # Gemini, paced at 20 s per scenario (~14 min)
EVAL_ASSESSOR=ollama ./mvnw -Peval test               # local Ollama
```

## API

| Method | Path | |
|---|---|---|
| `POST` | `/api/deployments` | Create a request: `service`, `environment` (`DEV`/`STAGING`/`PRODUCTION`), `commitRef`, optional `requestedBy`, `scheduledFor`. Returns `201` and runs asynchronously. |
| `GET` | `/api/deployments` | List, newest first, optional `?status=` |
| `GET` | `/api/deployments/{id}` | Status, gathered context, assessments, policy decisions, approval tasks, audit trail |
| `POST` | `/api/deployments/{id}/decision` | `action`: `APPROVE` / `REJECT` / `REQUEST_INFO`, `comment`, `approver` |
| `POST` | `/api/demo/seed` | Create the six demo scenarios (demo mode only) |
| `GET` | `/actuator/health` | Liveness for the uptime pinger; never touches the database |
| `GET` | `/actuator/prometheus` | Metrics |

```bash
curl -X POST localhost:8080/api/deployments -H 'Content-Type: application/json' \
  -d '{"service": "payments-api", "environment": "PRODUCTION", "commitRef": "demo-risky-payments"}'

curl -X POST localhost:8080/api/deployments/<id>/decision -H 'Content-Type: application/json' \
  -d '{"action": "REQUEST_INFO", "comment": "Was the migration rehearsed?", "approver": "release-manager"}'
```

Errors are RFC 9457 problem details. Writes are rate-limited per IP (a burst of 10, then 10 per minute, `429` with
`Retry-After`). Bodies over 16 KB get `413`, and every field is validated.

## Observability

| Metric | What it shows |
|---|---|
| `deployagent_decision_latency_seconds` | request → automated policy decision (histogram, by `outcome`) |
| `deployagent_policy_decisions_total` | decisions by `outcome`, for the auto-approve and human-approval rates |
| `deployagent_policy_decisions_ratio` | the same split since start, readable at `/actuator/metrics` without Prometheus |
| `deployagent_llm_latency_seconds` | LLM assessment wall time, by `provider` and `outcome` |
| `deployagent_llm_calls_total`, `deployagent_llm_tokens_total` | calls and tokens, by `provider` and `type` |
| `deployagent_assessor_fallbacks_total` | fallbacks to the rule-based assessor, by `reason` |
| `deployagent_human_decisions_total`, `deployagent_approval_wait_seconds` | human actions and how long they took |
| `deployagent_approval_escalations_total`, `deployagent_http_rate_limited_total` | escalations, 429s |

```promql
# Auto-approve rate over the last day
sum(increase(deployagent_policy_decisions_total{outcome="AUTO_APPROVE"}[1d]))
  / sum(increase(deployagent_policy_decisions_total[1d]))

# p95 time to decision
histogram_quantile(0.95, sum by (le) (rate(deployagent_decision_latency_seconds_bucket[5m])))

# Fallbacks per hour, by reason
sum by (reason) (increase(deployagent_assessor_fallbacks_total[1h]))
```

`docker compose --profile observability up` starts Prometheus and Grafana with these panels already on a
provisioned dashboard ([`observability/`](observability/)).

## Run locally

Running the demo needs only Docker. Building from source needs Java 21 too.

```bash
cp .env.example .env              # optional: every value has a local default

# Everything in Docker: Postgres + the published app image on http://localhost:8080
docker compose up
docker compose up --build         # ...or build the app image from this checkout

# Or Postgres in Docker and the app from source
docker compose up -d postgres
set -a; source .env; set +a
./mvnw spring-boot:run

# Tests (Testcontainers starts its own Postgres) and the eval
./mvnw verify
./mvnw -Peval test
```

`docker compose up` pulls `ghcr.io/ruck-syu/deployment-approval-agent:latest`, which
[`.github/workflows/docker.yml`](.github/workflows/docker.yml) publishes for amd64 and arm64 on every push to
`main`. Run `docker compose pull` to update it. The [dev container](.devcontainer/devcontainer.json) behind the
Codespaces button runs the same compose file.

Open http://localhost:8080. On first start against an empty database (`DEMO_AUTO_SEED=true`, the compose and
Render default), the app loads six scenarios. **Load demo scenarios** adds another set at any time:
- a docs typo fix: auto-approved and deployed
- a risky payments change
- a red CI run: auto-rejected
- a tier-1 production deploy
- a low-confidence broad refactor
- a Friday-evening deploy

Every scenario except the docs fix and the red CI run waits for you.

**With Gemini:** set `RISK_ASSESSOR=gemini` and `GEMINI_API_KEY` in `.env`.

**With Ollama:**
```bash
docker compose --profile ollama up --build -d
docker compose exec ollama ollama pull llama3.1
# then set RISK_ASSESSOR=ollama in .env
docker compose up -d app
```

All settings are environment variables, documented in [`.env.example`](.env.example).

### Real diffs from GitHub

By default every tool reads mock data. With `GITHUB_DIFF_ENABLED=true`, `getDiff` reads the real change from the
GitHub REST API when the commit ref names an allowlisted repository:

| `commitRef` | Reads |
|---|---|
| `owner/repo#123` | the files of pull request 123 |
| `owner/repo@<sha, branch or tag>` | the files of that commit, e.g. `spring-projects/spring-petclinic@main` |
| anything else, or a repository not in the allowlist | the mock data, as before |

```bash
GITHUB_DIFF_ENABLED=true
GITHUB_REPOSITORIES=octocat/Hello-World,spring-projects/spring-petclinic
GITHUB_TOKEN=            # optional for public repositories
```

- **Only allowlisted repositories are read.** The token is used on every request, so without an allowlist a
  public demo could be used to read anything the token can see.
- **Use a fine-grained, read-only token**, limited to the listed repositories, with *Contents: read* and *Pull
  requests: read*. Without a token, public repositories still work at 60 requests per hour.
- **Big changes are never read partially.** Pages are followed up to 1000 files. Beyond that, or if GitHub lists
  fewer files than the pull request reports, the diff counts as unavailable, which sends the deployment to a
  human. A 404, an expired token, a rate limit or a network error does the same, and the reason is in the audit
  trail.
- **Renames count on both sides**, so moving a file out of `payments/` still flags payments code.
- The diff source is stored as `github:owner/repo@<sha>`, so the assessment records exactly which commit was
  read. Test results, incidents and the service tier stay mocked.

> **Note:** File names and line counts are sent to the model. With Gemini's free tier, only enable this for
> repositories you are happy to share.

## Deploy (free tier)

This uses Neon for Postgres, Render for the app and Google AI Studio for Gemini. None of them needs a credit
card. Free-tier limits change, so check each provider's current terms.

### 1. Gemini API key
1. Go to [Google AI Studio → API keys](https://aistudio.google.com/apikey) and sign in with a Google account.
2. Click **Create API key**. Let it create a Google Cloud project for you, or pick an existing one.
3. Copy the key. It becomes `GEMINI_API_KEY`.

> **Note:** On the free tier, Google may use your inputs to improve its models. This project only ever sends
> synthetic data.

### 2. Neon Postgres
1. Sign up at [neon.tech](https://neon.tech) and create a project. Pick the region closest to where Render will
   run the app; `render.yaml` uses Singapore, so **AWS Asia Pacific (Singapore)** keeps database round trips
   short.
2. On the project dashboard click **Connect**. Leave **Connection pooling** *off* to get the direct host, then
   note the host, database, role and password.
3. Build a **JDBC** URL. The app needs `jdbc:postgresql://`, not the `postgresql://` URI Neon shows by default:
   ```
   DATABASE_URL=jdbc:postgresql://ep-xxxx-123456.ap-southeast-1.aws.neon.tech/neondb?sslmode=require
   DATABASE_USERNAME=neondb_owner
   DATABASE_PASSWORD=<password>
   ```
   Flyway creates the schema on first start.

> **Why the direct host and not Neon's pooler:** the app already pools connections with HikariCP (at most 4,
> none kept idle), so a single instance gains nothing from PgBouncer. If you run several instances, switch to the
> `-pooler` host. `sslmode=require` encrypts the connection, and Neon refuses unencrypted connections anyway.

### 3. Render
1. Push this repository to GitHub.
2. In the [Render dashboard](https://dashboard.render.com) choose **New → Blueprint** and select the repository.
   Render reads [`render.yaml`](render.yaml): a free Docker web service with `RISK_ASSESSOR=gemini` and demo mode
   on.
3. Fill in the prompted secrets: `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` and `GEMINI_API_KEY`.
   Leave `CORS_ALLOWED_ORIGINS` empty unless you host the UI elsewhere.
4. Click **Apply**. The first build takes several minutes, and the service is live once `/actuator/health`
   returns `UP`.

**Optional:**
- **Uptime pinger.** Free services spin down after about 15 minutes without traffic, and the next request then
  waits for a cold start; the UI shows a "server is waking up" banner meanwhile. To avoid it, point a free monitor
  such as [UptimeRobot](https://uptimerobot.com) at `https://<service>.onrender.com/actuator/health` every 10
  minutes. The health check doesn't touch the database, so Neon still suspends when idle.
- **Landing page on GitHub Pages.** [`.github/workflows/pages.yml`](.github/workflows/pages.yml) publishes
  [`site/`](site/) (a one-page project overview that wakes the Render service in the background) at the root and
  a copy of the UI at `/app/`, both calling the API on Render. One-time setup:
  1. **Settings → Pages → Source:** *GitHub Actions*.
  2. **Settings → Secrets and variables → Actions → Variables:** add `API_BASE` = `https://<service>.onrender.com`.
  3. On Render, set `CORS_ALLOWED_ORIGINS=https://<you>.github.io`.
  4. Run the *Pages* workflow, or push a change under `site/` or `static/`.

  To preview it locally, set `window.API_BASE` in `site/config.js` to a running instance and serve `site/`
  with any static server.

## Project layout

```
src/main/java/com/deployagent/
  api/          REST controllers and DTOs          approval/    approval tasks, timeouts, escalation
  assessment/   RiskAssessor, rule-based, guard    assessment/llm/  Gemini, Ollama, tools, output parser
  context/      tool interfaces, mock/, github/     policy/      rules and engine
  deployment/   state machine, transitions         job/         DB-backed queue and worker
  workflow/     orchestration, startup recovery    audit/       append-only audit log
  observability/ metrics, trace context            web/         rate limit, size limit, CORS, trace id
src/main/resources/  application.yml, db/migration, prompts/, demo/scenarios.json, static/ (UI)
site/                landing page for GitHub Pages
evals/               scenarios.json, results.md
observability/       Prometheus config, Grafana dashboard
```

## Known limitations

- **Approvers are not authenticated.** Anyone with the URL can approve as anyone; the `approver` field is just a
  label. A real deployment would put this behind SSO and check the approver against the escalation chain.
- **Rate limiting is in memory, for one instance.** Buckets reset on restart and aren't shared between instances.
  More than one instance would need a shared store (Postgres or Redis).
- **Most context is mocked.** Test results, incidents and the service catalog read seeded data. `getDiff` can read
  GitHub, but only file names and line counts, not the patch itself. A pull request is read once, when the request
  is processed, so commits pushed to it afterwards are not assessed.
- **There is no real deploy executor.** Demo mode uses a mock executor. With demo mode off, approved deployments
  fail with "No deployment executor is configured" until you implement `DeploymentExecutor` for your platform.
- **Timers wait for the service to wake.** On the free tier, an approval timeout that falls due while the service
  is asleep fires on the next start, not on time.
- **The rule-based eval is in-sample.** Its weights were tuned on the same 40 scenarios (see the eval results
  above), and the scenarios are synthetic and written by the author.
- **Metrics and the API docs are public.** `/actuator/prometheus` and `/swagger-ui.html` are open, which is fine
  for a demo with synthetic data but should be restricted in a real deployment.
- **Free-tier latency.** On 0.1 CPU, a cold start takes about half a minute and a Gemini assessment takes several
  seconds. Assessments run asynchronously, and the UI polls for the result.
