# Identity: every IAM role ScholarChain uses, in one module so that the security review has one
# place to read. SECURITY CHANGE: every role and policy here needs human approval.
#
# Separation:
#   runtime  (query-api)        read-only on stores, plus its own sessions and evidence bundles
#                               and the audit log (PutItem/GetItem; append-only is enforced by
#                               the app's conditional put, not by IAM)
#                               (no worker role and no queue grants: Phase 10 has one container)
#   loader   (one-off ECS task) writes the stores from pipeline outputs
#   neptune-loader (assumed by Neptune itself) reads the bulk-load staging prefix only
#   emr-service / emr-ec2 (pipeline clusters) and sfn (pipeline orchestration), only if emr_enabled
#   ecs-execution (ECS agent) pulls images, writes logs, and reads the injected container secrets
# Operator roles (operators.tf), each created only when its principal list is non-empty:
#   plan-verify        terraform init/plan/output and read-only checks; state read + lock file
#   deployment         publishes images and job jars; state read only
#   pipeline-operator  starts and tracks the pipeline; state read only
#   None of them can write the Terraform state or change infrastructure; the human applies with
#   their own credentials.
# No policy grants a wildcard action on a data store. Resource "*" appears only where the API
# has no resource-level permissions (ecr:GetAuthorizationToken, cloudwatch:PutMetricData with a
# namespace condition, Step Functions log delivery, elasticmapreduce:RunJobFlow with a request
# tag condition, ecs:DescribeTaskDefinition) and in explicit Deny statements.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

locals {
  p = var.partition

  prefix_arn = { for k, v in var.data_prefixes : k => "${var.data_bucket_arn}/${v}*" }

  repo_arns      = [for n in var.image_names : "arn:${local.p}:ecr:${var.region}:${var.account_id}:repository/${var.name_prefix}/${n}"]
  log_group_arns = { for k, n in var.log_group_names : k => "arn:${local.p}:logs:${var.region}:${var.account_id}:log-group:${n}" }

  neptune_db_arn = "arn:${local.p}:neptune-db:${var.region}:${var.account_id}:${var.neptune_cluster_resource_id}/*"

  vector_index_arns = values(var.vector_index_arns)

  # Bedrock grants follow the SELECTED provider, not the model IDs: a model ID is also set for the
  # external providers (Voyage, Anthropic) and must never turn into a Bedrock grant. A model ID
  # becomes an in-Region foundation-model ARN only when its provider is "bedrock".
  embedding_bedrock  = var.embedding_provider == "bedrock"
  generation_bedrock = var.generation_provider == "bedrock"
  any_bedrock        = local.embedding_bedrock || local.generation_bedrock

  runtime_model_ids = compact([
    local.embedding_bedrock ? var.embedding_model_id : null,
    local.generation_bedrock ? var.generation_model_id : null,
  ])
  runtime_model_arn = [for m in local.runtime_model_ids : "arn:${local.p}:bedrock:${var.region}::foundation-model/${m}"]
  loader_model_arn  = local.embedding_bedrock && var.embedding_model_id != null ? ["arn:${local.p}:bedrock:${var.region}::foundation-model/${var.embedding_model_id}"] : []

  # Cross-Region inference profiles: the profile ARN, plus the model in every destination Region
  # (conditioned on the profile). Bedrock docs: geographic-cross-region-inference.html. Granted
  # only while a Bedrock provider is selected; the loader only embeds, so its profiles need the
  # embedding provider to be Bedrock.
  runtime_profiles = local.any_bedrock ? { for i, p in var.inference_profiles : tostring(i) => p } : {}
  loader_profiles  = local.embedding_bedrock ? { for i, p in var.inference_profiles : tostring(i) => p if p.used_by_loader } : {}
  profile_model_arns = { for i, p in var.inference_profiles : tostring(i) => [
    for r in p.destination_regions : "arn:${local.p}:bedrock:${r}::foundation-model/${p.model_id}"
  ] }

  cluster_arn         = "arn:${local.p}:ecs:${var.region}:${var.account_id}:cluster/${var.ecs_cluster_name}"
  loader_task_def_arn = "arn:${local.p}:ecs:${var.region}:${var.account_id}:task-definition/${var.task_families["loader"]}:*"
  state_machine_arn   = "arn:${local.p}:states:${var.region}:${var.account_id}:stateMachine:${var.pipeline_state_machine_name}"
  execution_arns      = "arn:${local.p}:states:${var.region}:${var.account_id}:execution:${var.pipeline_state_machine_name}:*"
  emr_cluster_arns    = "arn:${local.p}:elasticmapreduce:${var.region}:${var.account_id}:cluster/*"

  deployment_enabled        = length(var.deployment_principal_arns) > 0
  plan_enabled              = length(var.plan_principal_arns) > 0
  pipeline_operator_enabled = var.emr_enabled && length(var.pipeline_operator_principal_arns) > 0

  state_configured = var.state_bucket_name != null && var.state_key != null
  state_bucket_arn = var.state_bucket_name == null ? null : "arn:${local.p}:s3:::${var.state_bucket_name}"
  state_object_arn = local.state_configured ? "${local.state_bucket_arn}/${var.state_key}" : null
  state_lock_arn   = local.state_configured ? "${local.state_bucket_arn}/${var.state_key}.tflock" : null
}

# --- trust policies --------------------------------------------------------------------------

data "aws_iam_policy_document" "trust_ecs_tasks" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }
  }
}

# The Neptune docs (bulk-load-tutorial-IAM-CreateRole) show this trust policy without
# conditions. aws:SourceAccount is added only when the human enables it after testing
# (UNVERIFIED that Neptune bulk load sends it; see var.neptune_loader_trust_source_account).
data "aws_iam_policy_document" "trust_neptune" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["rds.amazonaws.com"]
    }
    dynamic "condition" {
      for_each = var.neptune_loader_trust_source_account ? [1] : []
      content {
        test     = "StringEquals"
        variable = "aws:SourceAccount"
        values   = [var.account_id]
      }
    }
  }
}

# --- shared policy fragments -----------------------------------------------------------------

data "aws_iam_policy_document" "data_key_use" {
  statement {
    sid       = "DataKeyUse"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [var.data_key_arn]
  }
}

data "aws_iam_policy_document" "app_metrics" {
  statement {
    sid       = "AppMetrics"
    actions   = ["cloudwatch:PutMetricData"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "cloudwatch:namespace"
      values   = [var.metrics_namespace]
    }
  }
}

# --- ECS task execution role -----------------------------------------------------------------

resource "aws_iam_role" "ecs_execution" {
  name               = "${var.name_prefix}-ecs-execution"
  assume_role_policy = data.aws_iam_policy_document.trust_ecs_tasks.json
}

data "aws_iam_policy_document" "ecs_execution" {
  statement {
    sid       = "EcrAuth"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    sid       = "EcrPull"
    actions   = ["ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer", "ecr:BatchCheckLayerAvailability"]
    resources = local.repo_arns
  }
  statement {
    sid       = "Logs"
    actions   = ["logs:CreateLogStream", "logs:PutLogEvents"]
    resources = [for k in var.image_names : "${local.log_group_arns[k]}:*"]
  }
  # ECS injects the API keys and the service token into the containers at task start (task
  # definition "secrets"). The ECS agent reads them with THIS role, so neither task role can read
  # any secret. GetSecretValue on exactly the supplied full ARNs (with the 6-character suffix).
  # No kms:Decrypt: the secrets must use the AWS managed key aws/secretsmanager. ECS docs
  # (AmazonECS/latest/developerguide/task_execution_IAM_role.html): kms:Decrypt is "required only
  # if your secret uses a custom KMS key and not the default key". A customer managed key would
  # need kms:Decrypt on that key ARN added here (a security change).
  # This role is shared by the query-api and loader task definitions, so it can read all three
  # secrets; only the containers named in each task definition receive them (modules/runtime).
  # Present only while task definitions exist (root image_tag set); an empty resource list would
  # be an invalid statement.
  dynamic "statement" {
    for_each = length(var.container_secret_arns) > 0 ? [1] : []
    content {
      sid       = "InjectContainerSecrets"
      actions   = ["secretsmanager:GetSecretValue"]
      resources = var.container_secret_arns
    }
  }
}

resource "aws_iam_role_policy" "ecs_execution" {
  name   = "execution"
  role   = aws_iam_role.ecs_execution.id
  policy = data.aws_iam_policy_document.ecs_execution.json
}

# --- runtime role ----------------------------------------------------------------------------

data "aws_iam_policy_document" "runtime" {
  source_policy_documents = [data.aws_iam_policy_document.data_key_use.json, data.aws_iam_policy_document.app_metrics.json]

  statement {
    sid       = "ReadPublishedData"
    actions   = ["s3:GetObject"]
    resources = [local.prefix_arn["semantic_context"], local.prefix_arn["graph"], local.prefix_arn["curated"]]
  }
  statement {
    sid       = "ListPublishedData"
    actions   = ["s3:ListBucket"]
    resources = [var.data_bucket_arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = [for k in ["semantic_context", "graph", "curated"] : "${var.data_prefixes[k]}*"]
    }
  }
  statement {
    sid       = "SessionsAndEvidence"
    actions   = ["dynamodb:GetItem", "dynamodb:PutItem"]
    resources = [var.table_arns["query_session"], var.table_arns["evidence_bundle"]]
  }
  # Audit log: PutItem plus GetItem read-back (modules/storage Audit.scala). No UpdateItem,
  # DeleteItem, Query or Scan. IAM does NOT make the table append-only: PutItem can overwrite an
  # existing item. Append-only is enforced by the application, whose every put carries
  # attribute_not_exists(auditId). (A dynamodb:Attributes / ReturnValues condition cannot
  # require that ConditionExpression, so IAM alone cannot enforce it.)
  statement {
    sid       = "AuditAppend"
    actions   = ["dynamodb:PutItem", "dynamodb:GetItem"]
    resources = [var.table_arns["audit"]]
  }
  statement {
    sid       = "ReadOperationalTables"
    actions   = ["dynamodb:GetItem"]
    resources = [var.table_arns["entity_link_cache"], var.table_arns["run_ledger"], var.table_arns["artifact_registry"]]
  }
  statement {
    sid       = "VectorQuery"
    actions   = ["s3vectors:QueryVectors", "s3vectors:GetVectors", "s3vectors:GetIndex"]
    resources = local.vector_index_arns
  }
  statement {
    sid       = "NeptuneRead"
    actions   = ["neptune-db:connect", "neptune-db:ReadDataViaQuery", "neptune-db:GetQueryStatus"]
    resources = [local.neptune_db_arn]
  }
  dynamic "statement" {
    for_each = length(local.runtime_model_arn) > 0 ? [1] : []
    content {
      sid       = "BedrockInvoke"
      actions   = ["bedrock:InvokeModel", "bedrock:InvokeModelWithResponseStream"]
      resources = local.runtime_model_arn
    }
  }

  dynamic "statement" {
    for_each = local.runtime_profiles
    content {
      sid       = "BedrockProfile${statement.key}"
      actions   = ["bedrock:InvokeModel", "bedrock:InvokeModelWithResponseStream"]
      resources = [statement.value.profile_arn]
    }
  }

  dynamic "statement" {
    for_each = local.runtime_profiles
    content {
      sid       = "BedrockProfileModels${statement.key}"
      actions   = ["bedrock:InvokeModel", "bedrock:InvokeModelWithResponseStream"]
      resources = local.profile_model_arns[statement.key]
      condition {
        test     = "StringEquals"
        variable = "bedrock:InferenceProfileArn"
        values   = [statement.value.profile_arn]
      }
    }
  }

  # No secretsmanager grant on the runtime (task) role: the API keys and the service token are
  # injected by ECS through the execution role (see ecs_execution above).
}

resource "aws_iam_role" "runtime" {
  name               = "${var.name_prefix}-runtime"
  assume_role_policy = data.aws_iam_policy_document.trust_ecs_tasks.json
}

resource "aws_iam_role_policy" "runtime" {
  name   = "runtime"
  role   = aws_iam_role.runtime.id
  policy = data.aws_iam_policy_document.runtime.json
}

# --- loader role -----------------------------------------------------------------------------

data "aws_iam_policy_document" "loader" {
  source_policy_documents = [data.aws_iam_policy_document.app_metrics.json]

  statement {
    sid       = "DataKey"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [var.data_key_arn]
  }
  statement {
    sid       = "ReadPipelineOutputs"
    actions   = ["s3:GetObject"]
    resources = [local.prefix_arn["curated"], local.prefix_arn["graph"], local.prefix_arn["semantic_context"], local.prefix_arn["bulk_load"]]
  }
  statement {
    sid       = "WriteLoaderOutputs"
    actions   = ["s3:PutObject"]
    resources = [local.prefix_arn["bulk_load"], local.prefix_arn["semantic_context"], local.prefix_arn["reports"], local.prefix_arn["logs"]]
  }
  statement {
    sid       = "ListLoaderPrefixes"
    actions   = ["s3:ListBucket"]
    resources = [var.data_bucket_arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = [for k in ["curated", "graph", "semantic_context", "bulk_load", "reports", "logs"] : "${var.data_prefixes[k]}*"]
    }
  }
  statement {
    sid       = "LoaderTables"
    actions   = ["dynamodb:GetItem", "dynamodb:PutItem"]
    resources = [var.table_arns["run_ledger"], var.table_arns["entity_link_cache"], var.table_arns["artifact_registry"]]
  }
  statement {
    sid       = "VectorWrite"
    actions   = ["s3vectors:PutVectors", "s3vectors:GetVectors", "s3vectors:ListVectors", "s3vectors:GetIndex"]
    resources = local.vector_index_arns
  }
  statement {
    sid       = "NeptuneBulkLoad"
    actions   = ["neptune-db:connect", "neptune-db:StartLoaderJob", "neptune-db:GetLoaderJobStatus", "neptune-db:ListLoaderJobs", "neptune-db:ReadDataViaQuery"]
    resources = [local.neptune_db_arn]
  }

  dynamic "statement" {
    for_each = length(local.loader_model_arn) > 0 ? [1] : []
    content {
      sid       = "BedrockEmbed"
      actions   = ["bedrock:InvokeModel"]
      resources = local.loader_model_arn
    }
  }

  dynamic "statement" {
    for_each = local.loader_profiles
    content {
      sid       = "BedrockEmbedProfile${statement.key}"
      actions   = ["bedrock:InvokeModel"]
      resources = [statement.value.profile_arn]
    }
  }

  dynamic "statement" {
    for_each = local.loader_profiles
    content {
      sid       = "BedrockEmbedProfileModels${statement.key}"
      actions   = ["bedrock:InvokeModel"]
      resources = local.profile_model_arns[statement.key]
      condition {
        test     = "StringEquals"
        variable = "bedrock:InferenceProfileArn"
        values   = [statement.value.profile_arn]
      }
    }
  }
}

resource "aws_iam_role" "loader" {
  name               = "${var.name_prefix}-loader"
  assume_role_policy = data.aws_iam_policy_document.trust_ecs_tasks.json
}

resource "aws_iam_role_policy" "loader" {
  name   = "loader"
  role   = aws_iam_role.loader.id
  policy = data.aws_iam_policy_document.loader.json
}

# --- Neptune bulk-loader role (assumed by Neptune) -------------------------------------------

data "aws_iam_policy_document" "neptune_loader" {
  statement {
    sid       = "ReadStaging"
    actions   = ["s3:GetObject"]
    resources = [local.prefix_arn["bulk_load"]]
  }
  statement {
    sid       = "ListStaging"
    actions   = ["s3:ListBucket"]
    resources = [var.data_bucket_arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["${var.data_prefixes.bulk_load}*"]
    }
  }
  statement {
    sid       = "DecryptStaging"
    actions   = ["kms:Decrypt"]
    resources = [var.data_key_arn]
  }
}

resource "aws_iam_role" "neptune_loader" {
  name               = "${var.name_prefix}-neptune-loader"
  assume_role_policy = data.aws_iam_policy_document.trust_neptune.json
}

resource "aws_iam_role_policy" "neptune_loader" {
  name   = "bulk-load-staging"
  role   = aws_iam_role.neptune_loader.id
  policy = data.aws_iam_policy_document.neptune_loader.json
}
