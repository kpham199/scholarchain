# Root input variables. Committed environment values live in environments/<env>.tfvars (no secrets);
# account-specific and personal values live in the human-local tfvars file named by
# SCHOLARCHAIN_LOCAL_TFVARS (template environments/dev.local.tfvars.example), outside the repository.
# Variables with no default are required: plan fails until the human sets them, which is the
# intended behavior for values that could not be derived from the code.

# ---------------------------------------------------------------------------------------------
# Identity of the deployment
# ---------------------------------------------------------------------------------------------

variable "project" {
  description = "Project name used in resource names and the Project tag."
  type        = string
  default     = "scholarchain"

  validation {
    condition     = can(regex("^[a-z][a-z0-9-]{2,20}$", var.project))
    error_message = "project must be 3-21 lowercase letters, digits or hyphens."
  }
}

variable "environment" {
  description = "Environment name. Only approved environments (docs/agents.md section 7) are accepted."
  type        = string

  validation {
    condition     = contains(["dev"], var.environment)
    error_message = "Only the approved AWS environment 'dev' is allowed. Adding one is a matrix amendment."
  }
}

variable "aws_region" {
  description = "AWS region for every resource. Set in the environment tfvars."
  type        = string

  validation {
    condition     = can(regex("^[a-z]{2}(-[a-z]+)+-[0-9]$", var.aws_region))
    error_message = "aws_region must look like an AWS region name, for example us-east-2."
  }
}

variable "allowed_account_ids" {
  description = "The AWS account IDs this configuration may run against (provider allowed_account_ids). Required and non-empty: plan fails until the human sets it in the human-local tfvars file (SCHOLARCHAIN_LOCAL_TFVARS; never committed), so a plan can never run against an unintended account."
  type        = list(string)

  validation {
    condition     = length(var.allowed_account_ids) > 0 && alltrue([for a in var.allowed_account_ids : can(regex("^[0-9]{12}$", a))])
    error_message = "allowed_account_ids must list at least one account, and each ID must be 12 digits."
  }
}

variable "owner" {
  description = "Value of the Owner tag (a team or role name, never a personal email)."
  type        = string
  default     = "scholarchain-maintainers"
}

variable "cost_center" {
  description = "Value of the CostCenter tag."
  type        = string
  default     = "scholarchain-course"
}

variable "cleanup_mode" {
  description = <<-EOT
    Explicit cleanup mode for the course environment. false (default) keeps every deletion
    safeguard: DynamoDB and Neptune deletion protection, a Neptune final snapshot, no forced
    deletion of non-empty S3 buckets, vector buckets or ECR repositories, and the S3 Vectors
    deny-delete bucket policy. Only the human sets this to true, applies that plan, and then
    runs scripts/cleanup/cleanup.sh to produce the teardown plan.
  EOT
  type        = bool
  default     = false
}

# ---------------------------------------------------------------------------------------------
# Foundation: KMS, budget, cost allocation
# ---------------------------------------------------------------------------------------------

variable "kms_deletion_window_days" {
  description = "Waiting period before a scheduled KMS key deletion completes."
  type        = number
  default     = 30

  validation {
    condition     = var.kms_deletion_window_days >= 7 && var.kms_deletion_window_days <= 30
    error_message = "kms_deletion_window_days must be between 7 and 30."
  }
}

variable "budget_limit_usd" {
  description = "Monthly AWS cost budget in USD for the account. 0 disables the budget."
  type        = number
  default     = 0

  validation {
    condition     = var.budget_limit_usd >= 0
    error_message = "budget_limit_usd must be >= 0."
  }
}

variable "budget_notification_emails" {
  description = "Email addresses for budget alerts. Set by the human in the human-local tfvars file (SCHOLARCHAIN_LOCAL_TFVARS); never committed. With budget_limit_usd > 0 and this list empty, the budget exists but notifies nobody; the root check block budget_has_subscribers warns at plan time."
  type        = list(string)
  default     = []
}

variable "activate_cost_allocation_tags" {
  description = "Activate the Project, Environment and CostCenter cost allocation tags. Only works from the payer (management) account; leave false in member or course accounts."
  type        = bool
  default     = false
}

# ---------------------------------------------------------------------------------------------
# Network
# ---------------------------------------------------------------------------------------------

variable "vpc_cidr" {
  description = "VPC CIDR. Must be a /16 so that the subnet plan in modules/network fits."
  type        = string
  default     = "10.40.0.0/16"

  validation {
    condition     = can(cidrhost(var.vpc_cidr, 0)) && endswith(var.vpc_cidr, "/16")
    error_message = "vpc_cidr must be a valid /16 CIDR."
  }
}

variable "az_count" {
  description = "Number of availability zones (2 or 3)."
  type        = number
  default     = 2

  validation {
    condition     = var.az_count >= 2 && var.az_count <= 3
    error_message = "az_count must be 2 or 3."
  }
}

variable "nat_gateway_mode" {
  description = "Egress for private app subnets: 'single' (one NAT gateway, lowest cost), 'per_az' (one per AZ, AZ-independent egress), or 'none' (no internet egress; needs interface endpoints for every AWS API used)."
  type        = string
  default     = "single"

  validation {
    condition     = contains(["single", "per_az", "none"], var.nat_gateway_mode)
    error_message = "nat_gateway_mode must be single, per_az or none."
  }
}

variable "interface_endpoints" {
  description = "AWS services to reach through interface VPC endpoints (service short names such as ecr.api, ecr.dkr, logs, sts, secretsmanager, bedrock-runtime, states). Each costs per AZ-hour, so the default is none and egress goes through NAT. S3 and DynamoDB always use free gateway endpoints."
  type        = list(string)
  default     = []
}

variable "flow_logs_enabled" {
  description = "Deliver VPC flow logs to the log bucket."
  type        = bool
  default     = true
}

# ---------------------------------------------------------------------------------------------
# Data lake
# ---------------------------------------------------------------------------------------------

variable "data_prefixes" {
  description = "Key prefixes inside the data bucket. They map to the storage.prefix.* config keys of modules/core Config.scala. Each ends in '/', none starts with '/', and none overlaps another."
  type = object({
    raw              = string
    curated          = string
    graph            = string
    semantic_context = string
    reports          = string
    logs             = string
    bulk_load        = string
  })
  default = {
    raw              = "raw/"
    curated          = "curated/"
    graph            = "graph/"
    semantic_context = "semantic-context/"
    reports          = "reports/"
    logs             = "logs/"
    bulk_load        = "bulk-load-staging/"
  }

  validation {
    condition = alltrue([
      for p in values(var.data_prefixes) : endswith(p, "/") && !startswith(p, "/") && length(p) > 1
    ])
    error_message = "Every data prefix must end in '/', must not start with '/', and must not be empty."
  }
}

variable "noncurrent_version_retention_days" {
  description = "Days to keep noncurrent object versions in the data and artifact buckets (recovery window for overwritten or deleted objects)."
  type        = number
  default     = 30
}

variable "s3_log_retention_days" {
  description = "Days to keep objects in the log bucket and under the data bucket logs prefix."
  type        = number
  default     = 90
}

variable "bulk_load_staging_expiration_days" {
  description = "Days to keep Neptune bulk-load staging files."
  type        = number
  default     = 14
}

# ---------------------------------------------------------------------------------------------
# Neptune
# ---------------------------------------------------------------------------------------------

variable "neptune_engine_version" {
  description = "Neptune engine version (four numeric parts, for example a 1.4.x.x release). Required, no default. Must be >= 1.2.0.1: db.serverless needs 1.2.0.1+ and the granular IAM data actions used by the read-only runtime role (neptune-db:ReadDataViaQuery and friends) need 1.2.0.0+. Must match neptune_parameter_group_family."
  type        = string

  # Docs: https://docs.aws.amazon.com/neptune/latest/userguide/neptune-serverless.html (1.2.0.1+)
  # and https://docs.aws.amazon.com/neptune/latest/userguide/iam-data-access-examples.html (1.2.0.0+).
  validation {
    condition = (
      can(regex("^[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+$", var.neptune_engine_version)) &&
      try(sum([for i, p in split(".", var.neptune_engine_version) : tonumber(p) * pow(1000, 3 - i)]) >= 1002000001, false)
    )
    error_message = "neptune_engine_version must be a four-part version >= 1.2.0.1 (Neptune Serverless and granular IAM data actions)."
  }
}

variable "neptune_parameter_group_family" {
  description = "Neptune parameter group family matching neptune_engine_version (see the Neptune engine release notes). Required, no default."
  type        = string
}

variable "neptune_min_ncu" {
  description = "Neptune Serverless v2 minimum capacity (NCU). Billed while the cluster runs."
  type        = number
  default     = 1
}

variable "neptune_max_ncu" {
  description = "Neptune Serverless v2 maximum capacity (NCU). Bounds the cost at peak."
  type        = number
  default     = 4

  validation {
    condition     = var.neptune_max_ncu <= 16
    error_message = "neptune_max_ncu above 16 is an expensive scale change; raise this bound only with human approval."
  }
}

variable "neptune_instance_count" {
  description = "Number of db.serverless instances (1 = writer only; the reader endpoint then resolves to the writer)."
  type        = number
  default     = 1

  validation {
    condition     = var.neptune_instance_count >= 1 && var.neptune_instance_count <= 3
    error_message = "neptune_instance_count must be between 1 and 3."
  }
}

variable "neptune_backup_retention_days" {
  description = "Neptune automated backup retention in days."
  type        = number
  default     = 7
}

variable "neptune_port" {
  description = "Neptune port (storage.neptunePort)."
  type        = number
  default     = 8182
}

# ---------------------------------------------------------------------------------------------
# S3 Vectors
# ---------------------------------------------------------------------------------------------

variable "embedding_dimensions" {
  description = "Vector dimension of every index (models.embeddingDimensions). It depends on the embedding model, which is not fixed in code. Required, no default. S3 Vectors allows 1..4096."
  type        = number

  validation {
    condition     = var.embedding_dimensions >= 1 && var.embedding_dimensions <= 4096 && floor(var.embedding_dimensions) == var.embedding_dimensions
    error_message = "embedding_dimensions must be an integer between 1 and 4096."
  }
}

variable "vector_distance_metric" {
  description = "Distance metric of every vector index: cosine or euclidean. Not fixed in code. Required, no default. Changing it replaces the indexes."
  type        = string

  validation {
    condition     = contains(["cosine", "euclidean"], var.vector_distance_metric)
    error_message = "vector_distance_metric must be cosine or euclidean."
  }
}

variable "vector_index_names" {
  description = "S3 Vectors index names. Defaults are the names proposed in modules/core Config.scala (storage.vectorIndexes.*)."
  type = object({
    researcher_profile        = string
    collaboration_community   = string
    paper_abstract            = string
    collaboration_path        = string
    topic_institution_summary = string
  })
  default = {
    researcher_profile        = "researcher-profile-v1"
    collaboration_community   = "collaboration-community-v1"
    paper_abstract            = "paper-abstract-v1"
    collaboration_path        = "collaboration-path-v1"
    topic_institution_summary = "topic-institution-summary-v1"
  }
}

variable "vector_admin_principal_arns" {
  description = "IAM principal ARNs exempt from the S3 Vectors deny-delete policy (for example the human admin role). Empty means the deny is unconditional: nobody, including Terraform, may delete an index or the vector bucket until cleanup_mode removes the policy. Consequence: a plan that REPLACES an index (for example after changing embedding_dimensions or vector_distance_metric) is accepted at plan time but FAILS at apply, after the replacement index create may already be in progress. Change these settings only together with cleanup_mode, or list the applying human's role here."
  type        = list(string)
  default     = []
}

# ---------------------------------------------------------------------------------------------
# Models and secrets (referenced by ID or ARN only; never values)
# ---------------------------------------------------------------------------------------------

variable "embedding_provider" {
  description = "Embedding provider (models.embeddingProvider, SCHOLARCHAIN_EMBEDDING_PROVIDER): voyage | bedrock. null = the variable is not set and the application default applies (voyage). Bedrock embedding permissions (runtime and loader) are granted ONLY when this is \"bedrock\"."
  type        = string
  default     = null

  validation {
    condition     = var.embedding_provider == null || contains(["voyage", "bedrock"], coalesce(var.embedding_provider, "-"))
    error_message = "embedding_provider must be voyage or bedrock (the values Config.scala accepts), or null."
  }
}

variable "generation_provider" {
  description = "Answer generation provider (models.generationProvider, SCHOLARCHAIN_GENERATION_PROVIDER): anthropic | bedrock. null = the variable is not set and the application default applies (anthropic). Bedrock generation permissions are granted ONLY when this is \"bedrock\"."
  type        = string
  default     = null

  validation {
    condition     = var.generation_provider == null || contains(["anthropic", "bedrock"], coalesce(var.generation_provider, "-"))
    error_message = "generation_provider must be anthropic or bedrock (the values Config.scala accepts), or null."
  }
}

variable "embedding_model_id" {
  description = "Embedding model ID of the selected provider (models.embeddingModelId, SCHOLARCHAIN_EMBEDDING_MODEL_ID). null = not set (application config decides). Becomes a Bedrock foundation-model grant ONLY when embedding_provider = \"bedrock\"; for voyage it is passed to the container and grants nothing."
  type        = string
  default     = null

  validation {
    condition     = var.embedding_provider != "bedrock" || var.embedding_model_id != null
    error_message = "embedding_provider = \"bedrock\" needs embedding_model_id (the Bedrock grant is built from it)."
  }
}

variable "generation_model_id" {
  description = "Answer generation model ID of the selected provider (models.generationModelId, SCHOLARCHAIN_GENERATION_MODEL_ID). null = not set (application config decides). Becomes a Bedrock foundation-model grant ONLY when generation_provider = \"bedrock\"; for anthropic it is passed to the container and grants nothing."
  type        = string
  default     = null

  validation {
    condition     = var.generation_provider != "bedrock" || var.generation_model_id != null
    error_message = "generation_provider = \"bedrock\" needs generation_model_id (the Bedrock grant is built from it)."
  }
}

variable "bedrock_inference_profiles" {
  description = <<-EOT
    Bedrock cross-Region inference profiles the runtime (and, with used_by_loader, the loader)
    may invoke. Granted only while a Bedrock provider is selected: the runtime needs
    embedding_provider or generation_provider = "bedrock", the loader needs
    embedding_provider = "bedrock"; otherwise the list grants nothing. Per the Bedrock docs, invoking a geographic cross-Region profile needs
    bedrock:InvokeModel on (1) the inference profile ARN and (2) the foundation model in the
    source Region and in EVERY destination Region of the profile; (2) is granted only with the
    condition bedrock:InferenceProfileArn = profile_arn. destination_regions must list every
    destination Region of the profile (take it from the Bedrock inference profile docs or
    GetInferenceProfile) and should include the source Region. Global profiles need an extra
    unqualified foundation-model ARN that is NOT modeled here (see the global cross-Region docs).
    https://docs.aws.amazon.com/bedrock/latest/userguide/geographic-cross-region-inference.html
  EOT
  type = list(object({
    profile_arn         = string
    model_id            = string
    destination_regions = list(string)
    used_by_loader      = optional(bool, false)
  }))
  default = []

  validation {
    condition = alltrue([for p in var.bedrock_inference_profiles :
      can(regex("^arn:aws[a-z-]*:bedrock:[a-z0-9-]+:[0-9]{12}:inference-profile/.+$", p.profile_arn)) &&
      length(p.destination_regions) > 0 && length(p.model_id) > 0
    ])
    error_message = "Each inference profile needs an inference-profile ARN, a model_id and at least one destination Region."
  }
}

# Container secrets. ECS injects each secret's full string value into the named environment
# variable at task start (task definition "secrets"); the ECS execution role (not a task role)
# reads them. The human creates every secret and its value; Terraform sees only the ARN. The
# three are REQUIRED ONLY WHILE THE SERVICE AND LOADER ARE DEPLOYED (image_tag set): with
# image_tag = null no task definition exists, nothing is injected, the execution role gets no
# secretsmanager grant, and plans (plan.sh, rollback.sh plan, cleanup.sh) do not need them. They
# belong in the human-local tfvars (the ARNs embed the account ID). For each:
#   (1) the FULL ARN including the 6-character suffix Secrets Manager appends to the name
#       (...:secret:<name>-AbCdEf); the validation enforces this, because the IAM grant matches
#       the exact ARN and a partial ARN grants nothing usable;
#   (2) a plaintext secret string holding only the value (no JSON key selector is used);
#   (3) encrypted with the AWS managed key aws/secretsmanager (the default): the execution role
#       has no kms:Decrypt (see modules/identity).
# A rotated value reaches a container only when a new task starts (ECS docs,
# secrets-envvar-secrets-manager.html).

variable "voyage_api_key_secret_arn" {
  description = "Full ARN of the Secrets Manager secret holding the Voyage AI API key. Injected as VOYAGE_API_KEY into the query-api and loader containers (the application default name of models.embeddingApiKeyEnvVar)."
  type        = string
  default     = null

  validation {
    condition     = var.voyage_api_key_secret_arn == null || can(regex("^arn:aws[a-z-]*:secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{6}$", coalesce(var.voyage_api_key_secret_arn, "-")))
    error_message = "voyage_api_key_secret_arn must be a FULL Secrets Manager secret ARN ending in -<6-character suffix>."
  }

  validation {
    condition     = var.image_tag == null || var.voyage_api_key_secret_arn != null
    error_message = "image_tag is set (query-api and loader are deployed), so voyage_api_key_secret_arn is required."
  }
}

variable "anthropic_api_key_secret_arn" {
  description = "Full ARN of the Secrets Manager secret holding the Anthropic API key. Injected as ANTHROPIC_API_KEY into the query-api container only (the application default name of models.generationApiKeyEnvVar)."
  type        = string
  default     = null

  validation {
    condition     = var.anthropic_api_key_secret_arn == null || can(regex("^arn:aws[a-z-]*:secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{6}$", coalesce(var.anthropic_api_key_secret_arn, "-")))
    error_message = "anthropic_api_key_secret_arn must be a FULL Secrets Manager secret ARN ending in -<6-character suffix>."
  }

  validation {
    condition     = var.image_tag == null || var.anthropic_api_key_secret_arn != null
    error_message = "image_tag is set (query-api is deployed), so anthropic_api_key_secret_arn is required."
  }
}

variable "api_token_secret_arn" {
  description = "Full ARN of the Secrets Manager secret holding the query-api bearer token (Phase 12 condition 10). Injected as SCHOLARCHAIN_API_TOKEN into the query-api container only (the default of SCHOLARCHAIN_SERVICES_AUTH_TOKEN_ENV_VAR in modules/services ServiceSettings.scala)."
  type        = string
  default     = null

  validation {
    condition     = var.api_token_secret_arn == null || can(regex("^arn:aws[a-z-]*:secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{6}$", coalesce(var.api_token_secret_arn, "-")))
    error_message = "api_token_secret_arn must be a FULL Secrets Manager secret ARN ending in -<6-character suffix>."
  }

  validation {
    condition     = var.image_tag == null || var.api_token_secret_arn != null
    error_message = "image_tag is set (query-api is deployed), so api_token_secret_arn is required."
  }
}

# ---------------------------------------------------------------------------------------------
# Runtime compute
# ---------------------------------------------------------------------------------------------

variable "image_tag" {
  description = "Container image tag to run: the full 40-character Git commit SHA the images were built from. null = no task definitions or services are created (ECR repositories and the cluster still are)."
  type        = string
  default     = null

  validation {
    condition     = var.image_tag == null || can(regex("^[0-9a-f]{40}$", var.image_tag))
    error_message = "image_tag must be a full 40-character lowercase Git commit SHA."
  }
}

variable "ecs_services" {
  description = <<-EOT
    The long-running ECS service. Layout from the Phase 10 service report
    (docs/agent-runs/phase-10/agent-report.md, section 9): ONE container, query-api, entry
    point ServiceMain, listening on port 8080. The Graph-RAG steps run in-process through the
    rag library. There is NO worker service and NO jobs queue: async jobs and Idempotency-Key
    records are held in memory per process, so only ONE replica behaves correctly (a second
    task would not see the first task's jobs). A worker split needs durable job and idempotency
    stores (storage-engineer) and a queue (infra-engineer) that do not exist yet; adding it is a
    layout change, not a tfvars edit.

    The validations below therefore accept exactly one entry, query-api, with role runtime,
    port 8080 and a task count of either 0 (off) or 1 (on):
      - min_count = desired_count = max_count = 1 (the default): one task runs while image_tag
        is set. No task definition or service exists while image_tag is null.
      - min_count = desired_count = max_count = 0: the service exists but runs nothing.
      - A min_count, desired_count or max_count above 1 is REJECTED here. This is NOT the
        replica limit: the running count is set by query_api_min_capacity /
        query_api_max_capacity (validation ceiling 3, human-approved; environments/dev.tfvars
        holds max 1). A max above 1 is accepted with only a tfvars edit, and the plan then
        warns (check query_api_multi_replica_splits_state) that a second replica splits the
        in-memory job, query-record and idempotency state and multiplies the spend caps.
    desired_count is used only when the service is first created (lifecycle ignore_changes).
    min_count / max_count switch the service on (1) or off (0); while it is on, the running
    count is held inside [query_api_min_capacity, query_api_max_capacity] by the scalable
    target (both 1 by default). Target tracking cannot scale out from 0 tasks, so a running
    service needs min_count 1.

    Health probes are fixed by the application, not configurable here (modules/runtime):
    load balancer target health GET /readyz, container liveness GET /healthz.
    ingress: true routes the optional HTTPS load balancer (ingress_enabled) to the service.
  EOT
  type = map(object({
    role          = string
    cpu           = number
    memory        = number
    port          = optional(number)
    desired_count = number
    min_count     = number
    max_count     = number
    use_spot      = optional(bool, false)
    ingress       = optional(bool, false)
  }))
  default = {
    query-api = {
      role          = "runtime"
      cpu           = 512
      memory        = 1024
      port          = 8080
      desired_count = 1
      min_count     = 1
      max_count     = 1
      ingress       = true
    }
  }

  validation {
    condition     = length(var.ecs_services) == 1 && contains(keys(var.ecs_services), "query-api")
    error_message = "ecs_services must contain exactly one service, query-api (Phase 10 layout: a single container; there is no worker service and no jobs queue)."
  }

  validation {
    condition = alltrue([
      for k, s in var.ecs_services :
      s.role == "runtime" && s.port == 8080
    ])
    error_message = "query-api must have role = \"runtime\" and port = 8080 (the port ServiceMain listens on; the container also receives SCHOLARCHAIN_SERVICES_PORT = 8080)."
  }

  validation {
    condition = alltrue([
      for k, s in var.ecs_services :
      s.min_count <= s.desired_count && s.desired_count <= s.max_count && s.desired_count <= 1 && s.max_count <= 1
    ])
    error_message = "query-api needs min_count <= desired_count <= max_count with desired_count <= 1 and max_count <= 1: jobs and idempotency records are in memory per process, so only one replica behaves correctly."
  }

  validation {
    condition     = alltrue([for k, s in var.ecs_services : s.min_count >= 1 || s.max_count == 0])
    error_message = "A service that may run (max_count > 0) needs min_count >= 1: request-count target tracking cannot scale out from 0 tasks. Use min_count = desired_count = max_count = 0 for a service that is off."
  }
}

# --- query-api autoscaling ----------------------------------------------------------------------
# EXPENSIVE SCALE CHANGE (Auto Scaling bounds): every edit of these values needs human approval.
# They bound the scalable target of query-api while the service is on (ecs_services max_count 1);
# while it is off (max_count 0) the target is [0, 0]. ecs_services min_count / max_count now only
# switch the service on or off.
#
# The human approved min 1 / max 3, conditional on nothing assuming a single replica. That
# precondition FAILED (service-engineer: in-memory job, query-record and idempotency stores,
# modules/services Stores.scala; per-process LLM and embedding spend caps), so both defaults are 1
# and dev.tfvars holds max at 1 until the human decides.

variable "query_api_min_capacity" {
  description = "Minimum query-api task count while the service is on. 1 <= min <= query_api_max_capacity <= 3."
  type        = number
  default     = 1

  validation {
    condition     = floor(var.query_api_min_capacity) == var.query_api_min_capacity && var.query_api_min_capacity >= 1
    error_message = "query_api_min_capacity must be a whole number >= 1: request-count target tracking cannot scale out from 0 tasks."
  }
}

variable "query_api_max_capacity" {
  description = "Maximum query-api task count while the service is on. query_api_min_capacity <= max <= 3 (the human-approved ceiling). Above 1, the in-memory stores and per-process spend caps of query-api are split or multiplied per task."
  type        = number
  default     = 1

  validation {
    condition = (
      floor(var.query_api_max_capacity) == var.query_api_max_capacity
      && var.query_api_max_capacity >= var.query_api_min_capacity
      && var.query_api_max_capacity <= 3
    )
    error_message = "query_api_max_capacity must be a whole number with query_api_min_capacity <= query_api_max_capacity <= 3 (3 is the human-approved ceiling)."
  }
}

variable "query_api_requests_per_target" {
  description = "Target value of the ALBRequestCountPerTarget tracking policy: load balancer requests per query-api target per minute. Default 20 is INFERRED (4 LLM workers per task, about 5-10 s per query; unmeasured)."
  type        = number
  default     = 20

  validation {
    condition     = var.query_api_requests_per_target > 0 && var.query_api_requests_per_target <= 1000
    error_message = "query_api_requests_per_target must be > 0 and <= 1000 requests per target per minute."
  }
}

variable "loader_cpu" {
  description = "Fargate CPU units of the one-off loader task."
  type        = number
  default     = 1024
}

variable "loader_memory" {
  description = "Fargate memory (MiB) of the one-off loader task."
  type        = number
  default     = 4096
}

variable "services_graph_run_id" {
  description = "The graph run that query-api (API and runtime) serves: SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID, \"run:\" or \"run-\" followed by 64 lowercase hex characters (modules/services ServiceSettings). /readyz needs it. Required only while query-api is deployed (image_tag set), like the container secret ARNs; null otherwise. Not account-specific: may be committed in environments/<env>.tfvars or set in the human-local tfvars."
  type        = string
  default     = null

  validation {
    condition     = var.services_graph_run_id == null || can(regex("^run[:-][0-9a-f]{64}$", coalesce(var.services_graph_run_id, "-")))
    error_message = "services_graph_run_id must be run:<64 lowercase hex> or run-<64 lowercase hex>."
  }

  validation {
    condition     = var.image_tag == null || var.services_graph_run_id != null
    error_message = "image_tag is set (query-api is deployed), so services_graph_run_id is required (/readyz needs the served graph run)."
  }
}

variable "services_graph_api_enabled" {
  description = "Turns on the query-api graph routes /v1/graph/* (SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED; the application default is off). Passed to the container only when true. REFUSED in dev (Phase 11b condition 1: the graph API stays off; GraphService can serve stale data) and refused whenever ingress_enabled is true, so the graph API is never reachable through the public load balancer from this configuration. Lifting either rule is a human decision."
  type        = bool
  default     = false
  nullable    = false

  validation {
    condition     = !var.services_graph_api_enabled || var.environment != "dev"
    error_message = "services_graph_api_enabled must stay false in dev (Phase 11b condition 1: the graph API stays off)."
  }

  validation {
    condition     = !var.services_graph_api_enabled || !var.ingress_enabled
    error_message = "services_graph_api_enabled cannot be true while ingress_enabled is true (the graph API must not be behind the public load balancer)."
  }
}

variable "ingress_enabled" {
  description = "Create the internet-facing HTTPS load balancer for services marked ingress = true. Network exposure: security change, human approval required."
  type        = bool
  default     = false
}

variable "ingress_allowed_cidr" {
  description = "The ONE client IPv4 CIDR allowed to reach the load balancer on 443 (one security group rule). No default, on purpose: every environment states it explicitly. Set it to null while ingress_enabled = false (environments/dev.tfvars does); a valid IPv4 CIDR is required when ingress_enabled = true, and it must then be a /32 (one client address; human decision D4, 2026-11-28, review F6-2). Any value given must also be /16 or longer; 0.0.0.0/0 and anything wider than /16 are refused. NETWORK EXPOSURE: security change, human approval required."
  type        = string

  validation {
    condition     = var.ingress_allowed_cidr == null || (can(regex("^([0-9]{1,3}\\.){3}[0-9]{1,3}/([0-9]|[12][0-9]|3[0-2])$", coalesce(var.ingress_allowed_cidr, "-"))) && try(cidrsubnet(var.ingress_allowed_cidr, 0, 0) == var.ingress_allowed_cidr, false))
    error_message = "ingress_allowed_cidr must be a single IPv4 CIDR in network form (host bits zero) such as 203.0.113.0/24 or 198.51.100.7/32, or null."
  }

  validation {
    condition     = var.ingress_allowed_cidr == null || try(tonumber(split("/", var.ingress_allowed_cidr)[1]) >= 16, false)
    error_message = "ingress_allowed_cidr must have a prefix length of at least /16 (/0 to /15 open the load balancer too widely)."
  }

  validation {
    condition     = !var.ingress_enabled || var.ingress_allowed_cidr != null
    error_message = "ingress_enabled = true needs ingress_allowed_cidr (one IPv4 CIDR)."
  }

  # Decision D4 (2026-11-28): ingress only to ONE human-supplied /32 (review F6-2: a failure,
  # not a warning). A null CIDR is reported by the validation above.
  validation {
    condition     = !var.ingress_enabled || var.ingress_allowed_cidr == null || try(endswith(var.ingress_allowed_cidr, "/32"), false)
    error_message = "ingress_enabled = true requires ingress_allowed_cidr to be a /32 (one client address; decision D4). A wider range needs a new human decision and a change to this validation."
  }
}

variable "ingress_certificate_arn" {
  description = "ACM certificate ARN for the HTTPS listener. Required when ingress_enabled."
  type        = string
  default     = null

  validation {
    condition     = !var.ingress_enabled || var.ingress_certificate_arn != null
    error_message = "ingress_enabled needs ingress_certificate_arn."
  }
}

variable "cloudwatch_log_retention_days" {
  description = "Retention of CloudWatch log groups."
  type        = number
  default     = 30
}

# ---------------------------------------------------------------------------------------------
# EMR pipeline (expensive scale change: disabled by default)
# ---------------------------------------------------------------------------------------------

variable "emr_enabled" {
  description = "Create the bounded pipeline state machine, which is the only component that creates (transient) EMR clusters. false = nothing can create an EMR cluster. Turning it on is an expensive scale change that needs human approval."
  type        = bool
  default     = false
}

variable "emr_release_label" {
  description = <<-EOT
    EMR release label of the pipeline clusters. Required when emr_enabled; no default. ALLOWLIST,
    human-approved: only "emr-spark-8.1.0" (EMR Release Guide emr-spark810-release.html: Spark
    4.1.1-amzn-0, Scala 2.13.17; Hadoop 3.4.2 per the human). The job jars are built for Spark
    4.1.x on Scala 2.13 (project/Dependencies.scala), so every classic emr-X.Y.Z label is
    refused: EMR 7.x ships Scala 2.12 / Spark 3.5.x, 6.x and older are older still. Other 8.x
    labels (for example emr-spark-8.2.0, Spark 4.1.3, listed in the Release Guide) are refused
    until the human adds them here; adding one is an explicit, reviewed change.
  EOT
  type        = string
  default     = null

  validation {
    condition     = var.emr_release_label == null || contains(["emr-spark-8.1.0"], coalesce(var.emr_release_label, "-"))
    error_message = "emr_release_label must be emr-spark-8.1.0 (Spark 4.1 on Scala 2.13). Classic emr-X.Y.Z labels (EMR 7.x: Scala 2.12 / Spark 3.5) cannot run the Spark jobs; other labels need human approval."
  }

  validation {
    condition     = !var.emr_enabled || var.emr_release_label != null
    error_message = "emr_release_label is required when emr_enabled is true."
  }
}

variable "emr_primary_instance_type" {
  description = "Primary node instance type (on-demand, 1 node)."
  type        = string
  default     = "m5.xlarge"
}

variable "emr_core_instance_type" {
  description = "Core node instance type (on-demand; holds HDFS, so never Spot)."
  type        = string
  default     = "m5.xlarge"
}

variable "emr_core_capacity" {
  description = "On-demand core capacity units at cluster start."
  type        = number
  default     = 2
}

variable "emr_task_instance_types" {
  description = "Spot task fleet instance types (several types improve Spot availability)."
  type        = list(string)
  default     = ["m5.xlarge", "m5a.xlarge", "m6i.xlarge"]
}

variable "emr_task_max_spot_capacity" {
  description = "Spot task capacity units at start. 0 = no Spot task fleet."
  type        = number
  default     = 0
}

variable "emr_max_capacity" {
  description = "Managed scaling upper bound in instance fleet units (primary excluded). Bounds the cost of one pipeline run."
  type        = number
  default     = 4

  validation {
    condition     = var.emr_max_capacity >= 1 && var.emr_max_capacity <= 10
    error_message = "emr_max_capacity must be 1..10; a larger cluster is an expensive scale change for the human."
  }
}

variable "emr_idle_timeout_seconds" {
  description = "EMR auto-termination idle timeout of a pipeline cluster: the safety net when the workflow could not terminate it (for example after a CreateCluster timeout, or if every TerminateCluster attempt fails). An idle cluster still bills for this long."
  type        = number
  default     = 3600

  validation {
    condition     = var.emr_idle_timeout_seconds >= 60 && var.emr_idle_timeout_seconds <= 7200
    error_message = "emr_idle_timeout_seconds must be 60..7200 (longer idle clusters are an unreviewed cost)."
  }
}

variable "pipeline_timeout_seconds" {
  description = "Run budget of one pipeline execution, measured from the execution start: cluster creation plus every EMR step must finish within it. Each step's Task timeout is the budget left when the step starts, so a timeout is caught and the cluster is terminated (TerminateClusterOnFailure). The execution-level timeout is a backstop set above this budget (see modules/pipeline)."
  type        = number
  default     = 14400

  validation {
    condition     = var.pipeline_timeout_seconds >= 1800 && var.pipeline_timeout_seconds <= 43200
    error_message = "pipeline_timeout_seconds must be 1800..43200 (a longer run is an expensive scale change for the human)."
  }
}

variable "pipeline_loader_timeout_seconds" {
  description = "Task timeout of the optional LoadStores ECS task (runs after the EMR cluster is terminated)."
  type        = number
  default     = 3600
}

# ---------------------------------------------------------------------------------------------
# Observability and deployment
# ---------------------------------------------------------------------------------------------

variable "alarm_emails" {
  description = "Email subscriptions for the alarm topic (each must be confirmed by its owner). Empty = alarms fire into a topic with no subscriber; the root check block alarm_topic_has_subscribers warns at plan time."
  type        = list(string)
  default     = []
}

# --- operator principals (SECURITY CHANGE: each role below needs human approval) -------------
#
# Three distinct operator roles, each created only when its principal list is non-empty:
#   plan-verify       terraform init/plan/output and read-only verification (plan.sh, deploy.sh
#                     plan|verify, rollback.sh, smoke-test.sh)
#   deployment        publish images and job jars (deploy.sh build-push|publish-jobs)
#   pipeline-operator start and track the bounded pipeline (run-bounded-pipeline.sh)
# All three read Terraform outputs, so they need read access to the state object; only
# plan-verify may also write the S3 lock file. None may write the state itself: only the
# human's own credentials apply.

variable "terraform_state_bucket_name" {
  description = "Name of the S3 bucket that holds the Terraform state (the 'bucket' value in the human-local <env>.backend.hcl named by SCHOLARCHAIN_BACKEND_CONFIG). Not hardcoded. null = no operator role gets state access (operator roles that need it then fail their precondition)."
  type        = string
  default     = null
}

variable "terraform_state_key" {
  description = "State object key (the 'key' value in the human-local <env>.backend.hcl named by SCHOLARCHAIN_BACKEND_CONFIG), for example scholarchain/dev/terraform.tfstate."
  type        = string
  default     = null

  validation {
    condition     = var.terraform_state_key == null || can(regex("^[A-Za-z0-9._/-]+\\.tfstate$", coalesce(var.terraform_state_key, "x")))
    error_message = "terraform_state_key must be an S3 key ending in .tfstate."
  }
}

variable "terraform_state_kms_key_arn" {
  description = "Customer managed KMS key of the state bucket, if the human uses one (kms_key_id in the backend config). null = SSE-S3, no KMS grant."
  type        = string
  default     = null
}

variable "deployment_principal_arns" {
  description = "IAM principals allowed to assume the deployment role (publish images and job jars; read-only on the state object). Empty = the role is not created."
  type        = list(string)
  default     = []
}

variable "plan_principal_arns" {
  description = "IAM principals allowed to assume the plan-verify role (AWS managed ReadOnlyAccess minus data-plane reads, state read, lock-file write). Empty = the role is not created. SECURITY CHANGE: broad configuration read across the account."
  type        = list(string)
  default     = []
}

variable "pipeline_operator_principal_arns" {
  description = "IAM principals allowed to assume the pipeline-operator role (states:StartExecution on the pipeline state machine, which creates EMR clusters). Empty = the role is not created. Only meaningful with emr_enabled. EXPENSIVE SCALE CHANGE and SECURITY CHANGE."
  type        = list(string)
  default     = []
}

variable "neptune_loader_trust_source_account" {
  description = "Add aws:SourceAccount = this account to the trust policy of the Neptune bulk-loader role (confused-deputy hardening). UNVERIFIED: the Neptune docs show the trust policy without conditions and do not state that rds.amazonaws.com sends aws:SourceAccount when Neptune assumes the role for a bulk load. Off by default; turn on only after a bulk load has been tested with it."
  type        = bool
  default     = false
}
