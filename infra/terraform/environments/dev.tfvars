# dev environment values that are safe to commit. No secrets and no account-specific values.
#
# Account-specific and personal values (the account ID, alert emails, principal ARNs, the state
# bucket name, ARNs that embed the account ID) live in the HUMAN-LOCAL file dev.local.tfvars,
# kept OUTSIDE the repository and named by SCHOLARCHAIN_LOCAL_TFVARS (template:
# dev.local.tfvars.example in this directory). Every plan made by scripts/deploy/plan.sh,
# deploy.sh plan, rollback.sh plan and cleanup.sh passes BOTH files (this one first, the local
# one second, so the local one wins on overlapping keys). No -var flags are used for these
# values: a plan made without them would remove alert subscriptions and budget notifications.
#
# Lines marked HUMAN must be set (or confirmed) by the human before `terraform plan`. Plan fails
# while a required value (no default) is unset; that is intended.

environment = "dev"
aws_region  = "us-east-2"

# allowed_account_ids (REQUIRED): only in dev.local.tfvars. The scripts refuse it here.

cleanup_mode = false

# Budget alert for the whole account (USD per month). 25 USD is the human-confirmed cap. An AWS
# budget only sends alerts; it does not stop spending. The dev baseline is about 155-170
# USD/month (INFERRED list prices), so tear the stack down the same day it is stood up. The
# alert addresses (budget_notification_emails) go in dev.local.tfvars.
budget_limit_usd = 25

# --- network: lowest-cost egress for dev ------------------------------------------------------
az_count            = 2
nat_gateway_mode    = "single"
interface_endpoints = []

# --- Neptune ---------------------------------------------------------------------------------
# HUMAN (REQUIRED): a Serverless-v2-capable engine version (>= 1.2.0.1) and its matching
# parameter group family, from the Neptune engine release notes. Not verified in this session,
# so there are no defaults. Not account-specific: prefer setting them HERE (committed, so a
# reproduction uses the same engine); dev.local.tfvars is accepted too.
# neptune_engine_version         = "<x.y.z.w>"
# neptune_parameter_group_family = "<neptuneX.Y>"
neptune_min_ncu        = 1
neptune_max_ncu        = 4
neptune_instance_count = 1

# --- S3 Vectors ------------------------------------------------------------------------------
# HUMAN (REQUIRED): these follow from the chosen embedding model and must match
# models.embeddingDimensions in the application config. Not derivable from code. Prefer HERE
# (committed); dev.local.tfvars is accepted too.
# embedding_dimensions   = <integer 1..4096>
# vector_distance_metric = "<cosine|euclidean>"

# --- models (provider selection and IDs only) ------------------------------------------------
# Unset (null) = the application defaults apply: embeddings voyage, generation anthropic, and NO
# Bedrock permission is granted. Bedrock grants exist only when a provider below is "bedrock"
# (then its model ID is required). Model IDs are not account-specific.
# embedding_provider  = "<voyage|bedrock>"
# generation_provider = "<anthropic|bedrock>"
# embedding_model_id  = "<model id of the selected embedding provider>"
# generation_model_id = "<model id of the selected generation provider>"
#
# The API keys and the query-api token are injected from Secrets Manager. Their ARNs embed the
# account ID, so voyage_api_key_secret_arn, anthropic_api_key_secret_arn and
# api_token_secret_arn (required whenever image_tag is set; the scripts refuse them here) go in
# dev.local.tfvars only.

# --- runtime ---------------------------------------------------------------------------------
# image_tag is set per deployment by scripts/deploy (the Git SHA of the pushed images). While it
# is null, no task definitions or services exist. Once it is set, the default ecs_services runs
# exactly ONE query-api task (Fargate 0.5 vCPU / 1 GiB, port 8080; about 18 USD/month while
# running, INFERRED list price). There is no worker service. An ecs_services count above 1 is
# rejected (async jobs and idempotency records are in memory per process); the task-count bounds
# are query_api_min_capacity / query_api_max_capacity below.
#
# ingress_enabled stays false: the load balancer health-checks GET /readyz (exact 200), which
# answers 200 only when its three checks (auth, queryEngine, graphStore) pass and 503 otherwise.
# The production adapters exist in code, but /readyz has not yet run on dev. A query-api whose
# /readyz answers 503 behind the load balancer is replaced as unhealthy and its deployment fails
# (see modules/runtime/main.tf).
ingress_enabled = false
# REQUIRED (no default): the one client IPv4 CIDR allowed to reach the load balancer. Stated
# explicitly as null while ingress is off. Turning ingress on means setting ONE CIDR here (or in
# dev.local.tfvars if it identifies a person's network): a network-exposure change for the human.
ingress_allowed_cidr = null

# query-api autoscaling (EXPENSIVE SCALE CHANGE: human approval for every edit). Target tracking
# on ALBRequestCountPerTarget, only while ingress is on. max = 3 is HUMAN-APPROVED for the
# Experiment D window only (decision D1, 2026-11-28; overlay
# environments/dev.experiment-d.tfvars.example). dev holds max 1: query-api keeps jobs, query
# records and idempotency records in memory per process (modules/services Stores.scala), and its
# LLM and embedding spend caps are per process, so more tasks split that state and multiply the
# caps. tests/root.tftest.hcl run dev_tfvars_holds_query_api_at_1_and_ingress_off reads the two
# lines below and fails if they change.
query_api_min_capacity = 1
query_api_max_capacity = 1

# query-api graph settings (modules/services ServiceSettings).
# The graph API (/v1/graph/*) stays OFF in dev (Phase 11b condition 1). Stated explicitly; the
# variable validation refuses true in dev and whenever ingress_enabled is true.
services_graph_api_enabled = false
# REQUIRED whenever image_tag is set (/readyz needs it): the graph run query-api serves,
# run:<64 hex> or run-<64 hex>. Not account-specific: set it here (committed, reproducible) or in
# dev.local.tfvars. plan.sh refuses a deploying plan without it.
# services_graph_run_id = "<run-<64 hex> of the published graph run>"

# --- EMR pipeline: OFF (expensive scale change; needs explicit human approval) --------------
emr_enabled = false
# emr_release_label = "emr-spark-8.1.0"   # the only accepted label (see environments/emr-proposal.tfvars.example)
emr_core_capacity          = 2
emr_task_max_spot_capacity = 0
emr_max_capacity           = 4

# --- operator roles (SECURITY CHANGE: human approval) ---------------------------------------
# terraform_state_bucket_name / _key / _kms_key_arn and the *_principal_arns lists embed the
# account or name a private bucket: dev.local.tfvars.
