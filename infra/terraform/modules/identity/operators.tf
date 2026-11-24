# Operator roles. SECURITY CHANGE: every role here needs human approval. Each role is created
# only when its principal list is non-empty (all default to empty).
#
#   plan-verify        terraform init / plan / output and read-only verification
#                      (scripts/deploy/plan.sh, deploy.sh plan|verify, rollback.sh,
#                      scripts/smoke/smoke-test.sh). AWS managed ReadOnlyAccess for the plan
#                      refresh, MINUS explicit denies on data-plane reads (a denylist over a
#                      broad allowlist: completeness UNVERIFIED); reads the state object and
#                      writes only the S3 lock file (<key>.tflock).
#   deployment         publishes images and job jars (deploy.sh build-push|publish-jobs) only.
#                      No access to the data bucket (raw-input staging is part of the dataset
#                      flow, not of publishing). Reads the state object (for `terraform output`);
#                      no state write, no IAM, no change to any service.
#   pipeline-operator  starts and tracks the bounded pipeline (run-bounded-pipeline.sh). Only
#                      with emr_enabled. StartExecution creates EMR clusters: EXPENSIVE SCALE
#                      CHANGE. The state machine validates its own input (modules/pipeline), so
#                      a direct start-execution cannot run arbitrary commands.
#
# None of these roles can write the Terraform state or change infrastructure. The human runs
# terraform apply with their own credentials, in their own terminal, outside agent sessions.
#
# Terraform S3 backend permissions (s3:ListBucket on the bucket, s3:GetObject on the key, and
# s3:GetObject/PutObject/DeleteObject on <key>.tflock for use_lockfile) are from memory of the
# Terraform S3 backend documentation, which could not be fetched this session: INFERRED.

locals {
  state_read_statements = local.state_configured ? [1] : []
  state_kms_statements  = local.state_configured && var.state_kms_key_arn != null ? [1] : []
}

# --- plan-verify -----------------------------------------------------------------------------

data "aws_iam_policy_document" "trust_plan" {
  count = local.plan_enabled ? 1 : 0
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "AWS"
      identifiers = var.plan_principal_arns
    }
  }
}

resource "aws_iam_role" "plan" {
  count                = local.plan_enabled ? 1 : 0
  name                 = "${var.name_prefix}-plan-verify"
  assume_role_policy   = data.aws_iam_policy_document.trust_plan[0].json
  max_session_duration = 3600

  lifecycle {
    precondition {
      condition     = local.state_configured
      error_message = "plan_principal_arns is set, so terraform_state_bucket_name and terraform_state_key are required (the plan-verify role reads the state and writes the lock file)."
    }
  }
}

# Configuration read for the plan refresh. ReadOnlyAccess is broad (Describe, Get and List on
# every service); the inline policy below denies the data-plane reads it would otherwise allow.
resource "aws_iam_role_policy_attachment" "plan_readonly" {
  count      = local.plan_enabled ? 1 : 0
  role       = aws_iam_role.plan[0].name
  policy_arn = "arn:${local.p}:iam::aws:policy/ReadOnlyAccess"
}

data "aws_iam_policy_document" "plan" {
  count = local.plan_enabled && local.state_configured ? 1 : 0

  statement {
    sid       = "ReadState"
    actions   = ["s3:GetObject"]
    resources = [local.state_object_arn]
  }
  statement {
    sid       = "ListStateBucket"
    actions   = ["s3:ListBucket"]
    resources = [local.state_bucket_arn]
  }
  statement {
    sid       = "StateLockFile"
    actions   = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"]
    resources = [local.state_lock_arn]
  }
  dynamic "statement" {
    for_each = local.state_kms_statements
    content {
      sid       = "StateKey"
      actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey"]
      resources = [var.state_kms_key_arn]
    }
  }

  # Data-plane reads are never needed for a plan or a verification.
  #
  # DENYLIST OVER A BROAD ALLOWLIST; COMPLETENESS UNVERIFIED. ReadOnlyAccess is an AWS managed
  # policy that changes over time and grants Get/List/Describe (and some data reads) on most
  # services. The denies below cover the data reads identified so far; nothing proves the list
  # is complete. The alternative, an explicit describe/list allowlist for every resource type
  # Terraform refreshes here, was not adopted because it cannot be verified without running a
  # plan (a missing action fails the refresh). Revisit before granting this role to anyone but
  # the deploy operator.
  #
  # Not denied on purpose: lambda:GetFunction (returns a code download URL, but this
  # configuration has no Lambda functions and Terraform needs it to refresh one if added), and
  # metric reads (cloudwatch:GetMetricData etc.; aggregates only, no record contents).
  statement {
    sid           = "DenyObjectReadsExceptState"
    effect        = "Deny"
    actions       = ["s3:GetObject", "s3:GetObjectVersion", "s3:GetObjectAttributes", "s3:GetObjectTorrent"]
    not_resources = [local.state_object_arn, local.state_lock_arn]
  }
  statement {
    sid    = "DenyDataPlaneReads"
    effect = "Deny"
    actions = [
      # Application stores.
      "dynamodb:GetItem", "dynamodb:BatchGetItem", "dynamodb:Query", "dynamodb:Scan",
      "dynamodb:GetRecords", "dynamodb:GetShardIterator", "dynamodb:PartiQLSelect",
      "dynamodb:ExecuteStatement", "dynamodb:BatchExecuteStatement",
      "s3vectors:GetVectors", "s3vectors:QueryVectors", "s3vectors:ListVectors",
      "neptune-db:*",
      "sqs:ReceiveMessage",
      # Secrets and parameters.
      "secretsmanager:GetSecretValue", "secretsmanager:BatchGetSecretValue",
      "ssm:GetParameter", "ssm:GetParameters", "ssm:GetParametersByPath", "ssm:GetParameterHistory",
      # Log contents: application logs and Neptune audit logs (which hold query text).
      "logs:GetLogEvents", "logs:FilterLogEvents", "logs:StartQuery", "logs:GetQueryResults",
      "logs:StartLiveTail", "logs:GetLogRecord", "logs:Unmask",
      "rds:DownloadDBLogFilePortion", "rds:DownloadCompleteDBLogFile",
      # Container image contents (layers can embed data or configuration).
      "ecr:BatchGetImage", "ecr:GetDownloadUrlForLayer",
      # Step Functions execution input and output (the pipeline input and results).
      "states:GetExecutionHistory", "states:DescribeExecution", "states:GetActivityTask",
      # Other account-wide data reads ReadOnlyAccess may allow.
      "kinesis:GetRecords", "kinesis:GetShardIterator", "kinesis:SubscribeToShard",
      "codecommit:GetFile", "codecommit:GetBlob", "codecommit:GetFolder", "codecommit:GitPull",
      "athena:GetQueryResults", "athena:GetQueryResultsStream",
      "xray:BatchGetTraces",
      "ec2:GetConsoleOutput", "ec2:GetConsoleScreenshot",
    ]
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "plan" {
  count  = local.plan_enabled && local.state_configured ? 1 : 0
  name   = "plan-verify"
  role   = aws_iam_role.plan[0].id
  policy = data.aws_iam_policy_document.plan[0].json
}

# --- deployment ------------------------------------------------------------------------------

data "aws_iam_policy_document" "trust_deployment" {
  count = local.deployment_enabled ? 1 : 0
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "AWS"
      identifiers = var.deployment_principal_arns
    }
  }
}

resource "aws_iam_role" "deployment" {
  count                = local.deployment_enabled ? 1 : 0
  name                 = "${var.name_prefix}-deployment"
  assume_role_policy   = data.aws_iam_policy_document.trust_deployment[0].json
  max_session_duration = 3600

  lifecycle {
    precondition {
      condition     = local.state_configured
      error_message = "deployment_principal_arns is set, so terraform_state_bucket_name and terraform_state_key are required (deploy.sh reads Terraform outputs from the state)."
    }
  }
}

data "aws_iam_policy_document" "deployment" {
  count = local.deployment_enabled ? 1 : 0

  statement {
    sid       = "EcrAuth"
    actions   = ["ecr:GetAuthorizationToken"]
    resources = ["*"]
  }
  statement {
    sid = "EcrPushAndInspect"
    actions = [
      "ecr:BatchCheckLayerAvailability", "ecr:InitiateLayerUpload", "ecr:UploadLayerPart",
      "ecr:CompleteLayerUpload", "ecr:PutImage", "ecr:BatchGetImage", "ecr:DescribeImages",
      "ecr:DescribeImageScanFindings", "ecr:DescribeRepositories",
    ]
    resources = local.repo_arns
  }
  statement {
    sid       = "DataKey"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [var.data_key_arn]
  }
  statement {
    sid       = "PublishJobArtifacts"
    actions   = ["s3:PutObject", "s3:GetObject"]
    resources = ["${var.artifacts_bucket_arn}/jobs/*"]
  }
  statement {
    sid       = "ListJobArtifacts"
    actions   = ["s3:ListBucket"]
    resources = [var.artifacts_bucket_arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["jobs/*"]
    }
  }

  dynamic "statement" {
    for_each = local.state_read_statements
    content {
      sid       = "ReadStateForOutputs"
      actions   = ["s3:GetObject"]
      resources = [local.state_object_arn]
    }
  }
  dynamic "statement" {
    for_each = local.state_read_statements
    content {
      sid       = "ListStateBucket"
      actions   = ["s3:ListBucket"]
      resources = [local.state_bucket_arn]
    }
  }
  dynamic "statement" {
    for_each = local.state_kms_statements
    content {
      sid       = "StateKeyDecrypt"
      actions   = ["kms:Decrypt"]
      resources = [var.state_kms_key_arn]
    }
  }
}

resource "aws_iam_role_policy" "deployment" {
  count  = local.deployment_enabled ? 1 : 0
  name   = "deployment"
  role   = aws_iam_role.deployment[0].id
  policy = data.aws_iam_policy_document.deployment[0].json
}

# --- pipeline-operator -----------------------------------------------------------------------

data "aws_iam_policy_document" "trust_pipeline_operator" {
  count = local.pipeline_operator_enabled ? 1 : 0
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "AWS"
      identifiers = var.pipeline_operator_principal_arns
    }
  }
}

resource "aws_iam_role" "pipeline_operator" {
  count                = local.pipeline_operator_enabled ? 1 : 0
  name                 = "${var.name_prefix}-pipeline-operator"
  assume_role_policy   = data.aws_iam_policy_document.trust_pipeline_operator[0].json
  max_session_duration = 3600

  lifecycle {
    precondition {
      condition     = local.state_configured
      error_message = "pipeline_operator_principal_arns is set, so terraform_state_bucket_name and terraform_state_key are required (run-bounded-pipeline.sh reads Terraform outputs)."
    }
  }
}

data "aws_iam_policy_document" "pipeline_operator" {
  count = local.pipeline_operator_enabled ? 1 : 0

  statement {
    sid       = "RunPipeline"
    actions   = ["states:StartExecution"]
    resources = [local.state_machine_arn]
  }
  statement {
    sid       = "TrackPipeline"
    actions   = ["states:DescribeExecution", "states:GetExecutionHistory"]
    resources = [local.execution_arns]
  }
  statement {
    sid       = "InspectPipelineClusters"
    actions   = ["elasticmapreduce:DescribeCluster", "elasticmapreduce:ListSteps", "elasticmapreduce:DescribeStep"]
    resources = [local.emr_cluster_arns]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/ScholarChainPipeline"
      values   = [var.name_prefix]
    }
  }
  # The loader image revision check in run-bounded-pipeline.sh; no resource-level permissions.
  statement {
    sid       = "InspectLoaderTaskDefinition"
    actions   = ["ecs:DescribeTaskDefinition"]
    resources = ["*"]
  }
  statement {
    sid       = "CheckJobArtifacts"
    actions   = ["s3:GetObject"]
    resources = ["${var.artifacts_bucket_arn}/jobs/*"]
  }
  statement {
    sid       = "ListJobArtifacts"
    actions   = ["s3:ListBucket"]
    resources = [var.artifacts_bucket_arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["jobs/*"]
    }
  }
  statement {
    sid       = "WriteRunRecords"
    actions   = ["s3:PutObject", "s3:GetObject"]
    resources = ["${var.data_bucket_arn}/${var.data_prefixes["reports"]}runs/*"]
  }
  statement {
    sid       = "DataKey"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [var.data_key_arn]
  }

  dynamic "statement" {
    for_each = local.state_read_statements
    content {
      sid       = "ReadStateForOutputs"
      actions   = ["s3:GetObject"]
      resources = [local.state_object_arn]
    }
  }
  dynamic "statement" {
    for_each = local.state_read_statements
    content {
      sid       = "ListStateBucket"
      actions   = ["s3:ListBucket"]
      resources = [local.state_bucket_arn]
    }
  }
  dynamic "statement" {
    for_each = local.state_kms_statements
    content {
      sid       = "StateKeyDecrypt"
      actions   = ["kms:Decrypt"]
      resources = [var.state_kms_key_arn]
    }
  }
}

resource "aws_iam_role_policy" "pipeline_operator" {
  count  = local.pipeline_operator_enabled ? 1 : 0
  name   = "pipeline-operator"
  role   = aws_iam_role.pipeline_operator[0].id
  policy = data.aws_iam_policy_document.pipeline_operator[0].json
}
