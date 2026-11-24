# Phase 10 prompt (verbatim)

The human's Phase 10 prompt (service-engineer only), as pasted into the orchestrator session on 2026-11-23 while Phase 9 was still running. Filed by the orchestrator on 2026-11-23 at the human's instruction, extracted from the session transcript. Nothing below the rule was edited.

---

Phase 10, service-engineer only. Use the service-engineer agent to implement ScholarChain RESTful microservices in Scala 3.

## Scope block (added to the course work order; record this honestly in the phase evidence)
- No live AWS call and no deployment in this phase. Do not run aws or terraform, and do not read .env, credentials, or ~/.aws.
- Services depend only on ports and on the Phase 9 workflow in modules/rag. Reuse existing ports and the Phase 9 query workflow. If something you need is missing, or if an HTTP server or client dependency is not already in the build's version ledger, return BLOCKED-ON with the owning agent (build-engineer owns build.sbt and the ledger). Do not edit another owner's files.
- Tests and the end-to-end lifecycle test run against fakes and bounded fixtures. State clearly in the report which dependencies were fakes. Never describe fake-backed results as results from real AWS or real models.
- Authentication must be configuration-driven (for example a bearer token or API key read from an environment variable name). No secret values in source, tests, or logs.
- Run only one sbt or java process at a time. Do not touch .claude/.last-test-run. Do not bypass any hook. Do not commit or push.

## Work order (from the course specification)

Required services:

1. Query API
- POST /v1/query
- Validate request.
- Create query ID and idempotency record.
- Start synchronous or asynchronous Graph-RAG workflow.
- Return answer or job reference.

2. Jobs API
- GET /v1/jobs/{jobId}
- GET /v1/jobs/{jobId}/result
- Report state, timestamps, stage, errors, and result link.

3. Evidence API
- GET /v1/evidence/{evidenceId}
- Return provenance, source record, source URI, graph path or text pointer, and compact supporting content.

4. Graph exploration API
- GET /v1/graph/nodes/{nodeId}
- GET /v1/graph/nodes/{nodeId}/neighbors
- Bound depth, edge types, result count, and timeout.

5. Explain and audit API
- GET /v1/explain/{queryId}
- Return QueryPlan, stages executed, prompt versions, model versions, evidence IDs, score components, counters, and verification status.
- Do not return hidden chain-of-thought.

6. Operations endpoints
- GET /healthz
- GET /readyz
- GET /metrics when the deployment model permits it

Required HTTP behavior:
- JSON request and response contracts.
- Path-based API versioning.
- Request IDs and trace IDs.
- Idempotency-Key support for POST operations.
- Pagination or cursoring for graph neighborhoods.
- Timeouts, bounded retries, and circuit breakers.
- Typed error model.
- Authentication and authorization appropriate to the course deployment.
- No secrets or raw credentials in responses or logs.
- Thin routes; application logic belongs in services and ports.

Required tests:
- Successful synchronous query.
- Asynchronous query path.
- Invalid JSON.
- Unsupported query constraint.
- Missing evidence.
- Idempotent repeated request.
- Timeout and downstream failure.
- Unauthorized request.
- Health and readiness distinction.
- Full query-to-evidence lifecycle with fakes.

Run sbt check.
Report route table, status-code mapping, timeout policy, dependency graph, authentication method, and exact test counts.

## Required evidence in your final report
Use the standard report fields. Also state which ports and Phase 9 components were reused, which tests used which fakes, and every dependency NOT exercised against real AWS. Only report a command as successful if you observed it succeed.
