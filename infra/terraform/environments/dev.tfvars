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

# --- models (IDs only) -----------------------------------------------------------------------
# HUMAN: Bedrock model IDs after model access is granted in the account; null = no Bedrock access.
# Model IDs are not account-specific. llm_secret_arn embeds the account ID: dev.local.tfvars.
# embedding_model_id  = "<bedrock embedding model id>"
# generation_model_id = "<bedrock generation model id>"

# --- runtime ---------------------------------------------------------------------------------
# image_tag is set per deployment by scripts/deploy (the Git SHA of the pushed images). While it
# is null, no task definitions or services exist. Once it is set, the default ecs_services runs
# exactly ONE query-api task (Fargate 0.5 vCPU / 1 GiB, port 8080; about 18 USD/month while
# running, INFERRED list price). There is no worker service. A count above 1 is rejected (async
# jobs and idempotency records are in memory per process).
#
# ingress_enabled stays false: the load balancer health-checks GET /readyz (exact 200), which
# answers 503 until production adapters exist, so a query-api behind the load balancer is
# replaced as unhealthy and its deployment fails (see modules/runtime/main.tf).
ingress_enabled = false

# --- EMR pipeline: OFF (expensive scale change; needs explicit human approval) --------------
emr_enabled = false
# emr_release_label = "<emr-x.y.z>"
emr_core_capacity          = 2
emr_task_max_spot_capacity = 0
emr_max_capacity           = 4

# --- operator roles (SECURITY CHANGE: human approval) ---------------------------------------
# terraform_state_bucket_name / _key / _kms_key_arn and the *_principal_arns lists embed the
# account or name a private bucket: dev.local.tfvars.
