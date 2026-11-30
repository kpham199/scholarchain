# ScholarChain AWS infrastructure (single environment root; values in environments/<env>.tfvars).
#
#   foundation    KMS keys, budget, cost allocation tags
#   network       VPC, subnets, NAT, endpoints, security groups, flow logs
#   data_lake     data, artifacts and log buckets
#   dynamodb      operational tables (modules/storage Dynamo.scala)
#   neptune       graph store
#   vectors       S3 Vectors bucket and indexes
#   identity      every IAM role (security review surface)
#   runtime       ECR, ECS cluster, task definitions, services, service discovery, optional ALB
#   pipeline      EMR security configuration and the bounded pipeline state machine (emr_enabled)
#   observability alarm topic, alarms, metric filters, EventBridge rule, dashboard
#
# OpenSearch is deliberately NOT created: no module implements or evaluates an OpenSearch hot or
# hybrid tier (modules/storage and modules/rag use S3 Vectors only).
#
# There is deliberately NO worker service and NO SQS jobs queue (Phase 10 layout: a single
# query-api container whose async jobs and idempotency records are in memory per process). A
# worker split needs durable job/idempotency stores and a queue; it is a new layout decision,
# not a toggle, so no off-by-default queue, worker role or worker security group is kept.

locals {
  metrics_namespace = "ScholarChain"

  vector_index_names = {
    researcher_profile        = var.vector_index_names.researcher_profile
    collaboration_community   = var.vector_index_names.collaboration_community
    paper_abstract            = var.vector_index_names.paper_abstract
    collaboration_path        = var.vector_index_names.collaboration_path
    topic_institution_summary = var.vector_index_names.topic_institution_summary
  }

  pipeline_state_machine_name = "${local.name_prefix}-pipeline"

  runtime_ports = distinct(compact([for k, s in var.ecs_services : s.role == "runtime" && s.port != null ? tostring(s.port) : ""]))

  # Non-secret deployment settings for every container. Names are the environment variables of
  # modules/core Config.scala. No secret is in here: secrets are injected by ECS (container_secrets
  # below).
  container_environment = merge(
    {
      SCHOLARCHAIN_AWS_REGION                             = local.region
      SCHOLARCHAIN_AWS_ACCOUNT_ID                         = local.account_id
      SCHOLARCHAIN_DATA_BUCKET                            = module.data_lake.bucket_names["data"]
      SCHOLARCHAIN_VECTOR_BUCKET                          = module.vectors.bucket_name
      SCHOLARCHAIN_NEPTUNE_ENDPOINT                       = module.neptune.writer_endpoint
      SCHOLARCHAIN_NEPTUNE_READER_ENDPOINT                = module.neptune.reader_endpoint
      SCHOLARCHAIN_NEPTUNE_PORT                           = tostring(module.neptune.port)
      SCHOLARCHAIN_NEPTUNE_LOADER_ROLE_ARN                = module.identity.neptune_loader_role_arn
      SCHOLARCHAIN_DYNAMO_TABLE_PREFIX                    = "${local.name_prefix}-"
      SCHOLARCHAIN_DYNAMO_TABLE_RUN_LEDGER                = module.dynamodb.table_names["run_ledger"]
      SCHOLARCHAIN_DYNAMO_TABLE_ENTITY_LINK_CACHE         = module.dynamodb.table_names["entity_link_cache"]
      SCHOLARCHAIN_DYNAMO_TABLE_QUERY_SESSION             = module.dynamodb.table_names["query_session"]
      SCHOLARCHAIN_DYNAMO_TABLE_EVIDENCE_BUNDLE           = module.dynamodb.table_names["evidence_bundle"]
      SCHOLARCHAIN_DYNAMO_TABLE_ARTIFACT_REGISTRY         = module.dynamodb.table_names["artifact_registry"]
      SCHOLARCHAIN_DYNAMO_TABLE_AUDIT                     = module.dynamodb.table_names["audit"]
      SCHOLARCHAIN_S3_PREFIX_RAW                          = var.data_prefixes.raw
      SCHOLARCHAIN_S3_PREFIX_CURATED                      = var.data_prefixes.curated
      SCHOLARCHAIN_S3_PREFIX_GRAPH                        = var.data_prefixes.graph
      SCHOLARCHAIN_S3_PREFIX_SEMANTIC_CONTEXT             = var.data_prefixes.semantic_context
      SCHOLARCHAIN_S3_PREFIX_REPORTS                      = var.data_prefixes.reports
      SCHOLARCHAIN_S3_PREFIX_LOGS                         = var.data_prefixes.logs
      SCHOLARCHAIN_S3_PREFIX_BULK_LOAD_STAGING            = var.data_prefixes.bulk_load
      SCHOLARCHAIN_VECTOR_INDEX_RESEARCHER_PROFILE        = module.vectors.index_names["researcher_profile"]
      SCHOLARCHAIN_VECTOR_INDEX_COLLABORATION_COMMUNITY   = module.vectors.index_names["collaboration_community"]
      SCHOLARCHAIN_VECTOR_INDEX_PAPER_ABSTRACT            = module.vectors.index_names["paper_abstract"]
      SCHOLARCHAIN_VECTOR_INDEX_COLLABORATION_PATH        = module.vectors.index_names["collaboration_path"]
      SCHOLARCHAIN_VECTOR_INDEX_TOPIC_INSTITUTION_SUMMARY = module.vectors.index_names["topic_institution_summary"]
      SCHOLARCHAIN_EMBEDDING_DIMENSIONS                   = tostring(var.embedding_dimensions)
      # Storage settings required by modules/core Config.scala and not shipped in
      # scholarchain-defaults.json. Found missing in a live loader run on 2026-11-30. The values
      # are dev defaults awaiting human confirmation.
      SCHOLARCHAIN_NEPTUNE_QUERY_TIMEOUT_MS         = "30000"
      SCHOLARCHAIN_NEPTUNE_RESULT_ROW_LIMIT         = "10000"
      SCHOLARCHAIN_DYNAMO_TTL_QUERY_SESSION_SECONDS = "3600"
      SCHOLARCHAIN_VECTOR_WRITE_BATCH_SIZE          = "100"
      SCHOLARCHAIN_STORAGE_RETRY_MAX_ATTEMPTS       = "3"
      SCHOLARCHAIN_STORAGE_RETRY_BASE_BACKOFF_MS    = "200"
    },
    # Provider selection and model IDs are plain settings: setting them never adds an IAM grant by
    # itself (Bedrock grants follow embedding_provider / generation_provider = "bedrock" only, in
    # modules/identity). Unset (null) = the application default applies.
    # SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS is deliberately not set: the application default
    # (2592000 s, 30 days) applies.
    var.embedding_provider == null ? {} : { SCHOLARCHAIN_EMBEDDING_PROVIDER = var.embedding_provider },
    var.generation_provider == null ? {} : { SCHOLARCHAIN_GENERATION_PROVIDER = var.generation_provider },
    var.embedding_model_id == null ? {} : { SCHOLARCHAIN_EMBEDDING_MODEL_ID = var.embedding_model_id },
    var.generation_model_id == null ? {} : { SCHOLARCHAIN_GENERATION_MODEL_ID = var.generation_model_id },
  )

  # Secret values never pass through Terraform: each entry maps a container environment variable
  # to a Secrets Manager ARN, and ECS resolves it at task start with the execution role. Keyed by
  # task role (modules/runtime task_specs). The variable names are the application defaults:
  # VOYAGE_API_KEY (models.embeddingApiKeyEnvVar), ANTHROPIC_API_KEY
  # (models.generationApiKeyEnvVar), SCHOLARCHAIN_API_TOKEN (SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR).
  # Settings for one task role only (modules/services ServiceSettings reads them in query-api;
  # the loader does not). The graph run ID is passed only while query-api is deployed; the
  # graph-API switch only when true (refused in dev by its variable validation).
  role_environment = {
    runtime = merge(
      var.services_graph_run_id == null ? {} : { SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID = var.services_graph_run_id },
      var.services_graph_api_enabled ? { SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED = "true" } : {},
    )
  }

  # Only while image_tag is set (task definitions exist); otherwise empty, so the ARN variables
  # may stay null and the execution role gets no secretsmanager statement. The variables'
  # validations refuse a null ARN when image_tag is set; modules/runtime repeats the check.
  container_secrets = var.image_tag == null ? {} : {
    runtime = {
      VOYAGE_API_KEY         = var.voyage_api_key_secret_arn
      ANTHROPIC_API_KEY      = var.anthropic_api_key_secret_arn
      SCHOLARCHAIN_API_TOKEN = var.api_token_secret_arn
    }
    loader = {
      VOYAGE_API_KEY = var.voyage_api_key_secret_arn
    }
  }
  container_secret_arns = sort(distinct(compact(flatten([for role, m in local.container_secrets : values(m)]))))
}

module "foundation" {
  source = "./modules/foundation"

  name_prefix                   = local.name_prefix
  account_id                    = local.account_id
  partition                     = local.partition
  region                        = local.region
  deletion_window_days          = var.kms_deletion_window_days
  budget_limit_usd              = var.budget_limit_usd
  budget_notification_emails    = var.budget_notification_emails
  activate_cost_allocation_tags = var.activate_cost_allocation_tags
}

module "data_lake" {
  source = "./modules/data_lake"

  name_prefix                       = local.name_prefix
  bucket_suffix                     = local.bucket_suffix
  account_id                        = local.account_id
  data_key_arn                      = module.foundation.data_key_arn
  cleanup_mode                      = var.cleanup_mode
  data_prefixes                     = var.data_prefixes
  noncurrent_version_retention_days = var.noncurrent_version_retention_days
  s3_log_retention_days             = var.s3_log_retention_days
  bulk_load_staging_expiration_days = var.bulk_load_staging_expiration_days
}

module "network" {
  source = "./modules/network"

  name_prefix            = local.name_prefix
  region                 = local.region
  vpc_cidr               = var.vpc_cidr
  az_count               = var.az_count
  nat_gateway_mode       = var.nat_gateway_mode
  interface_endpoints    = var.interface_endpoints
  flow_logs_enabled      = var.flow_logs_enabled
  log_bucket_arn         = module.data_lake.log_bucket_arn
  neptune_port           = var.neptune_port
  ingress_enabled        = var.ingress_enabled
  ingress_allowed_cidr   = var.ingress_allowed_cidr
  runtime_ingress_ports  = [for k, s in var.ecs_services : s.port if s.role == "runtime" && s.ingress && s.port != null]
  runtime_internal_ports = [for p in local.runtime_ports : tonumber(p)]
}

module "dynamodb" {
  source = "./modules/dynamodb"

  tables       = local.dynamo_tables
  data_key_arn = module.foundation.data_key_arn
  cleanup_mode = var.cleanup_mode
}

module "vectors" {
  source = "./modules/vectors"

  bucket_name                  = "${local.name_prefix}-vectors-${local.bucket_suffix}"
  index_names                  = local.vector_index_names
  dimension                    = var.embedding_dimensions
  distance_metric              = var.vector_distance_metric
  non_filterable_metadata_keys = local.vector_non_filterable_keys
  data_key_arn                 = module.foundation.data_key_arn
  admin_principal_arns         = var.vector_admin_principal_arns
  cleanup_mode                 = var.cleanup_mode
}

module "neptune" {
  source = "./modules/neptune"

  name_prefix            = local.name_prefix
  subnet_ids             = module.network.data_subnet_ids
  security_group_id      = module.network.security_group_ids["neptune"]
  engine_version         = var.neptune_engine_version
  parameter_group_family = var.neptune_parameter_group_family
  port                   = var.neptune_port
  min_ncu                = var.neptune_min_ncu
  max_ncu                = var.neptune_max_ncu
  instance_count         = var.neptune_instance_count
  backup_retention_days  = var.neptune_backup_retention_days
  data_key_arn           = module.foundation.data_key_arn
  loader_role_arn        = module.identity.neptune_loader_role_arn
  cleanup_mode           = var.cleanup_mode
  ops_key_arn            = module.foundation.ops_key_arn
  log_retention_days     = var.cloudwatch_log_retention_days
}

module "identity" {
  source = "./modules/identity"

  name_prefix = local.name_prefix
  account_id  = local.account_id
  partition   = local.partition
  region      = local.region

  data_bucket_arn      = module.data_lake.bucket_arns["data"]
  artifacts_bucket_arn = module.data_lake.bucket_arns["artifacts"]
  logs_bucket_arn      = module.data_lake.bucket_arns["logs"]
  data_prefixes        = var.data_prefixes
  data_key_arn         = module.foundation.data_key_arn

  table_arns                  = module.dynamodb.table_arns
  vector_bucket_arn           = module.vectors.bucket_arn
  vector_index_arns           = module.vectors.index_arns
  neptune_cluster_resource_id = module.neptune.cluster_resource_id
  neptune_cluster_identifier  = local.name_prefix

  image_names                 = local.image_names
  log_group_names             = local.log_group_names
  task_families               = local.task_families
  ecs_cluster_name            = local.ecs_cluster_name
  pipeline_state_machine_name = local.pipeline_state_machine_name
  metrics_namespace           = local.metrics_namespace

  embedding_provider    = var.embedding_provider
  generation_provider   = var.generation_provider
  embedding_model_id    = var.embedding_model_id
  generation_model_id   = var.generation_model_id
  inference_profiles    = var.bedrock_inference_profiles
  container_secret_arns = local.container_secret_arns

  emr_enabled                         = var.emr_enabled
  neptune_loader_trust_source_account = var.neptune_loader_trust_source_account

  deployment_principal_arns        = var.deployment_principal_arns
  plan_principal_arns              = var.plan_principal_arns
  pipeline_operator_principal_arns = var.pipeline_operator_principal_arns
  state_bucket_name                = var.terraform_state_bucket_name
  state_key                        = var.terraform_state_key
  state_kms_key_arn                = var.terraform_state_kms_key_arn
}

module "runtime" {
  source = "./modules/runtime"

  name_prefix        = local.name_prefix
  region             = local.region
  cluster_name       = local.ecs_cluster_name
  image_names        = local.image_names
  image_tag          = var.image_tag
  log_group_names    = local.log_group_names
  task_families      = local.task_families
  log_retention_days = var.cloudwatch_log_retention_days
  ops_key_arn        = module.foundation.ops_key_arn
  cleanup_mode       = var.cleanup_mode

  services      = var.ecs_services
  loader_cpu    = var.loader_cpu
  loader_memory = var.loader_memory

  query_api_min_capacity        = var.query_api_min_capacity
  query_api_max_capacity        = var.query_api_max_capacity
  query_api_requests_per_target = var.query_api_requests_per_target

  execution_role_arn = module.identity.ecs_execution_role_arn
  task_role_arns     = module.identity.task_role_arns
  environment        = local.container_environment
  container_secrets  = local.container_secrets
  role_environment   = local.role_environment

  vpc_id             = module.network.vpc_id
  app_subnet_ids     = module.network.app_subnet_ids
  public_subnet_ids  = module.network.public_subnet_ids
  security_group_ids = module.network.security_group_ids

  ingress_enabled         = var.ingress_enabled
  ingress_certificate_arn = var.ingress_certificate_arn
  log_bucket_name         = module.data_lake.log_bucket_name
}

module "pipeline" {
  source = "./modules/pipeline"

  enabled            = var.emr_enabled
  name_prefix        = local.name_prefix
  partition          = local.partition
  region             = local.region
  account_id         = local.account_id
  tags               = local.required_tags
  state_machine_name = local.pipeline_state_machine_name
  log_group_name     = local.log_group_names["pipeline"]
  log_retention_days = var.cloudwatch_log_retention_days
  ops_key_arn        = module.foundation.ops_key_arn
  data_key_arn       = module.foundation.data_key_arn
  log_bucket_name    = module.data_lake.log_bucket_name

  release_label            = var.emr_release_label
  primary_instance_type    = var.emr_primary_instance_type
  core_instance_type       = var.emr_core_instance_type
  core_capacity            = var.emr_core_capacity
  task_instance_types      = var.emr_task_instance_types
  task_max_spot_capacity   = var.emr_task_max_spot_capacity
  max_capacity             = var.emr_max_capacity
  idle_timeout_seconds     = var.emr_idle_timeout_seconds
  pipeline_timeout_seconds = var.pipeline_timeout_seconds
  loader_timeout_seconds   = var.pipeline_loader_timeout_seconds
  artifacts_bucket_name    = module.data_lake.bucket_names["artifacts"]

  subnet_ids               = module.network.app_subnet_ids
  security_group_ids       = module.network.security_group_ids
  emr_service_role_arn     = module.identity.emr_service_role_arn
  emr_instance_profile_arn = module.identity.emr_instance_profile_arn
  sfn_role_arn             = module.identity.sfn_role_arn

  ecs_cluster_arn    = module.runtime.cluster_arn
  loader_task_family = local.task_families["loader"]
}

module "observability" {
  source = "./modules/observability"

  name_prefix       = local.name_prefix
  environment       = var.environment
  region            = local.region
  account_id        = local.account_id
  ops_key_arn       = module.foundation.ops_key_arn
  alarm_emails      = var.alarm_emails
  metrics_namespace = local.metrics_namespace

  ecs_cluster_name           = module.runtime.cluster_name
  ecs_service_names          = module.runtime.service_names
  ecs_log_group_names        = module.runtime.log_group_names
  neptune_cluster_identifier = module.neptune.cluster_identifier
  neptune_max_ncu            = var.neptune_max_ncu
  dynamodb_table_names       = module.dynamodb.table_names
  state_machine_arn          = module.pipeline.state_machine_arn
  alb_arn_suffix             = module.runtime.ingress_arn_suffix
  pipeline_enabled           = var.emr_enabled
  ingress_enabled            = var.ingress_enabled
}

# --- plan-time warnings (check blocks warn; they never fail the plan) --------------------------
# Failing was considered and rejected: dev must stay plannable before the human has decided who
# receives alerts. The addresses are personal values kept in the human-local tfvars file
# (SCHOLARCHAIN_LOCAL_TFVARS, template environments/dev.local.tfvars.example), never committed.

check "budget_has_subscribers" {
  assert {
    condition     = var.budget_limit_usd == 0 || length(var.budget_notification_emails) > 0
    error_message = "budget_limit_usd is ${var.budget_limit_usd} USD but budget_notification_emails is empty: the budget exists and notifies NOBODY. Set budget_notification_emails in the human-local tfvars file named by SCHOLARCHAIN_LOCAL_TFVARS (template environments/dev.local.tfvars.example) and plan again."
  }
}

# Not a failure on purpose: putting the service behind the load balancer is a human decision
# (ingress_enabled is a security change), and the plan must stay producible. The warning states
# the consequence. Remove this check once /readyz has been seen to return 200 on dev (the
# production adapters exist in code; /readyz answers 200 only when auth, queryEngine and
# graphStore all pass, and has not yet run on dev).
check "query_api_not_ready_behind_alb" {
  assert {
    condition     = !(var.ingress_enabled && var.image_tag != null && anytrue([for k, s in var.ecs_services : s.ingress && s.max_count > 0]))
    error_message = "ingress_enabled with a running query-api: the load balancer health check is GET /readyz (exact 200). The production adapters exist in code, but /readyz has not yet run on dev; it answers 200 only when auth, queryEngine and graphStore all pass. If it answers 503, the target stays unhealthy, ECS stops and replaces the task after the 120 s grace period, the deployment circuit breaker marks the deployment FAILED (rolling back to the last COMPLETED deployment, if any), and scripts/deploy/deploy.sh verify fails. Remove this check once /readyz has been seen to return 200 on dev."
  }
}

# Not a failure on purpose (dev, with ingress off, must stay plannable): the request-count
# tracking policy needs the load balancer AND a running service with ingress = true. Without
# both, no policy exists and the service stays at query_api_min_capacity whatever
# query_api_max_capacity says. Covers ingress_enabled = false, and ingress_enabled = true with a
# running service whose ingress is false (review F3-6).
check "query_api_autoscaling_without_ingress" {
  assert {
    condition     = var.query_api_max_capacity == var.query_api_min_capacity || (var.ingress_enabled && alltrue([for k, s in var.ecs_services : s.ingress if s.max_count > 0]))
    error_message = "query_api_max_capacity (${var.query_api_max_capacity}) > query_api_min_capacity (${var.query_api_min_capacity}), but ingress_enabled is false or the running service has ingress = false: the ALBRequestCountPerTarget policy needs the service behind the load balancer, so no scaling policy is created and query-api stays at ${var.query_api_min_capacity} task(s)."
  }
}

# Not a failure on purpose: max 3 is the human-approved validation ceiling, for the Experiment D
# window only (environments/dev.experiment-d.tfvars.example); environments/dev.tfvars holds max 1.
# The warning makes every plan that raises max show what a second task does to the in-memory
# state (review F3-3).
check "query_api_multi_replica_splits_state" {
  assert {
    condition     = var.query_api_max_capacity == 1
    error_message = "query_api_max_capacity is ${var.query_api_max_capacity}: with more than one query-api task, the in-memory stores in modules/services/src/main/scala/Stores.scala are per task and NOT shared: idempotency keys (InMemoryIdempotencyStore, :52), jobs (InMemoryJobStore, :138) and query records (InMemoryQueryRecordStore, :185). A poll or retry routed to another task does not find its job, query record or idempotency key, and a scale-in loses the stopped task's records. The per-process LLM and embedding spend caps apply per task, so worst-case spend multiplies by the task count. Use only for the Experiment D window, then revert to max 1."
  }
}

check "alarm_topic_has_subscribers" {
  assert {
    condition     = length(var.alarm_emails) > 0
    error_message = "alarm_emails is empty: every CloudWatch alarm and the pipeline-failure rule publish to an SNS topic with NO subscriber. Set alarm_emails in the human-local tfvars file named by SCHOLARCHAIN_LOCAL_TFVARS (template environments/dev.local.tfvars.example) and plan again."
  }
}
