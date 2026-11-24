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

variable "embedding_model_id" {
  description = "Bedrock embedding model ID (models.embeddingModelId). null = no Bedrock embedding permission is granted."
  type        = string
  default     = null
}

variable "generation_model_id" {
  description = "Bedrock answer generation model ID (models.generationModelId). null = no Bedrock generation permission is granted."
  type        = string
  default     = null
}

variable "bedrock_inference_profiles" {
  description = <<-EOT
    Bedrock cross-Region inference profiles the runtime (and, with used_by_loader, the loader)
    may invoke. Per the Bedrock docs, invoking a geographic cross-Region profile needs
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

variable "llm_secret_arn" {
  description = "ARN of an existing Secrets Manager secret for an external LLM provider (secrets.llmSecretName). The human creates the secret and its value; Terraform never sees the value. null = no secret access granted. REQUIREMENTS (not checked by the validation below): (1) give the FULL ARN including the 6-character suffix Secrets Manager appends to the name (...:secret:<name>-AbCdEf); the runtime role's GetSecretValue grant matches this exact ARN, so a partial ARN grants nothing usable. (2) Encrypt the secret with the AWS managed key aws/secretsmanager (the default); the runtime role has kms:Decrypt only on the data key, so a secret under any other customer managed key cannot be read."
  type        = string
  default     = null

  validation {
    condition     = var.llm_secret_arn == null || can(regex("^arn:aws[a-z-]*:secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:.+$", var.llm_secret_arn))
    error_message = "llm_secret_arn must be a Secrets Manager secret ARN."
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
      - Any count above 1 is REJECTED at plan time (not just defaulted), because a second
        replica would silently split the in-memory job and idempotency state.
    desired_count is used only when the service is first created (lifecycle ignore_changes);
    the running count afterwards is held inside [min_count, max_count] by the scalable target.
    CPU target tracking cannot scale out from 0 tasks, so a running service needs min_count 1.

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
    error_message = "A service that may run (max_count > 0) needs min_count >= 1: CPU target tracking cannot scale out from 0 tasks. Use min_count = desired_count = max_count = 0 for a service that is off."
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

variable "ingress_enabled" {
  description = "Create the internet-facing HTTPS load balancer for services marked ingress = true. Network exposure: security change, human approval required."
  type        = bool
  default     = false
}

variable "ingress_allowed_cidrs" {
  description = "Client CIDRs allowed to reach the load balancer on 443. Required (non-empty) when ingress_enabled."
  type        = list(string)
  default     = []
}

variable "ingress_certificate_arn" {
  description = "ACM certificate ARN for the HTTPS listener. Required when ingress_enabled."
  type        = string
  default     = null

  validation {
    condition     = !var.ingress_enabled || (var.ingress_certificate_arn != null && length(var.ingress_allowed_cidrs) > 0)
    error_message = "ingress_enabled needs ingress_certificate_arn and a non-empty ingress_allowed_cidrs."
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
  description = "EMR release label (for example an emr-7.x label). Required when emr_enabled; not verified this session, so no default. Its Spark and Scala versions must match the job jars built by build-engineer."
  type        = string
  default     = null

  validation {
    condition     = !var.emr_enabled || (var.emr_release_label != null && can(regex("^emr-[0-9]+\\.[0-9]+\\.[0-9]+$", coalesce(var.emr_release_label, "-"))))
    error_message = "emr_release_label (emr-X.Y.Z) is required when emr_enabled is true."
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
