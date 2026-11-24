# Pipeline roles: EMR service, EMR EC2 instance profile, Step Functions. Created only when
# emr_enabled, so nothing can create an EMR cluster while the pipeline is off.

locals {
  emr_count = var.emr_enabled ? 1 : 0
}

# --- EMR service role ------------------------------------------------------------------------

data "aws_iam_policy_document" "trust_emr" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["elasticmapreduce.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }
  }
}

resource "aws_iam_role" "emr_service" {
  count              = local.emr_count
  name               = "${var.name_prefix}-emr-service"
  assume_role_policy = data.aws_iam_policy_document.trust_emr.json
}

# AWS managed v2 service policy. Its EC2 actions only apply to resources tagged
# for-use-with-amazon-emr-managed-policies=true (app subnets and EMR security groups are tagged).
resource "aws_iam_role_policy_attachment" "emr_service" {
  count      = local.emr_count
  role       = aws_iam_role.emr_service[0].name
  policy_arn = "arn:${local.p}:iam::aws:policy/service-role/AmazonEMRServicePolicy_v2"
}

data "aws_iam_policy_document" "emr_service_passrole" {
  count = local.emr_count
  statement {
    sid       = "PassInstanceRole"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.emr_ec2[0].arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ec2.amazonaws.com"]
    }
  }
  # EBS volume encryption with the data key (security configuration) needs grants for EC2.
  statement {
    sid       = "EbsEncryptionKey"
    actions   = ["kms:CreateGrant", "kms:DescribeKey", "kms:GenerateDataKeyWithoutPlaintext", "kms:ReEncrypt*", "kms:Decrypt", "kms:Encrypt"]
    resources = [var.data_key_arn]
  }
  statement {
    sid       = "EbsEncryptionGrantsOnlyForAwsResources"
    effect    = "Deny"
    actions   = ["kms:CreateGrant"]
    resources = [var.data_key_arn]
    condition {
      test     = "Bool"
      variable = "kms:GrantIsForAWSResource"
      values   = ["false"]
    }
  }
}

resource "aws_iam_role_policy" "emr_service_passrole" {
  count  = local.emr_count
  name   = "pass-instance-role"
  role   = aws_iam_role.emr_service[0].id
  policy = data.aws_iam_policy_document.emr_service_passrole[0].json
}

# --- EMR EC2 instance role -------------------------------------------------------------------

data "aws_iam_policy_document" "trust_ec2" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ec2.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "emr_ec2" {
  count              = local.emr_count
  name               = "${var.name_prefix}-emr-ec2"
  assume_role_policy = data.aws_iam_policy_document.trust_ec2.json
}

resource "aws_iam_instance_profile" "emr_ec2" {
  count = local.emr_count
  name  = "${var.name_prefix}-emr-ec2"
  role  = aws_iam_role.emr_ec2[0].name
}

data "aws_iam_policy_document" "emr_ec2" {
  statement {
    sid       = "DataKey"
    actions   = ["kms:Decrypt", "kms:Encrypt", "kms:GenerateDataKey", "kms:DescribeKey"]
    resources = [var.data_key_arn]
  }
  statement {
    sid       = "ReadInputs"
    actions   = ["s3:GetObject"]
    resources = [local.prefix_arn["raw"], local.prefix_arn["curated"], local.prefix_arn["graph"]]
  }
  statement {
    sid       = "WriteOutputs"
    actions   = ["s3:PutObject", "s3:AbortMultipartUpload", "s3:ListMultipartUploadParts"]
    resources = [local.prefix_arn["curated"], local.prefix_arn["graph"], local.prefix_arn["reports"], local.prefix_arn["logs"]]
  }
  statement {
    sid       = "ListDataPrefixes"
    actions   = ["s3:ListBucket", "s3:ListBucketMultipartUploads"]
    resources = [var.data_bucket_arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = [for k in ["raw", "curated", "graph", "reports", "logs"] : "${var.data_prefixes[k]}*"]
    }
  }
  statement {
    sid       = "ReadJobArtifacts"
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
    sid       = "WriteEmrLogs"
    actions   = ["s3:PutObject"]
    resources = ["${var.logs_bucket_arn}/emr/*"]
  }
  statement {
    sid       = "ListEmrLogs"
    actions   = ["s3:ListBucket"]
    resources = [var.logs_bucket_arn]
    condition {
      test     = "StringLike"
      variable = "s3:prefix"
      values   = ["emr/*"]
    }
  }
  # EMR nodes read their own regional support files (for example command-runner dependencies).
  statement {
    sid       = "EmrRegionalSupportFiles"
    actions   = ["s3:GetObject"]
    resources = ["arn:${local.p}:s3:::${var.region}.elasticmapreduce/*", "arn:${local.p}:s3:::elasticmapreduce/*"]
  }
}

resource "aws_iam_role_policy" "emr_ec2" {
  count  = local.emr_count
  name   = "pipeline-data"
  role   = aws_iam_role.emr_ec2[0].id
  policy = data.aws_iam_policy_document.emr_ec2.json
}

# --- Step Functions role ---------------------------------------------------------------------

data "aws_iam_policy_document" "trust_states" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["states.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }
  }
}

resource "aws_iam_role" "sfn" {
  count              = local.emr_count
  name               = "${var.name_prefix}-pipeline-sfn"
  assume_role_policy = data.aws_iam_policy_document.trust_states.json
}

data "aws_iam_policy_document" "sfn" {
  count = local.emr_count

  # RunJobFlow has no resource-level permissions; it supports aws:RequestTag (service
  # authorization reference, list_emr.html), so only clusters tagged for this pipeline can be
  # created. The state machine always sets this tag (modules/pipeline cluster_tags).
  statement {
    sid       = "CreatePipelineCluster"
    actions   = ["elasticmapreduce:RunJobFlow"]
    resources = ["*"]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/ScholarChainPipeline"
      values   = [var.name_prefix]
    }
  }
  # Policies the state machine attaches at cluster creation (modules/pipeline CreateCluster):
  #   - AutoTerminationPolicy: RunJobFlow with it needs PutAutoTerminationPolicy (VERIFIED:
  #     EMR Management Guide, emr-auto-termination-policy.html, "Permissions to use
  #     auto-termination").
  #   - ManagedScalingPolicy: whether RunJobFlow with it also needs PutManagedScalingPolicy is
  #     UNVERIFIED (no AWS page read this session states it either way). Granted with the same
  #     scope so that cluster creation does not fail on it; remove it if the first pipeline run
  #     shows it is unnecessary.
  # Both actions support the aws:ResourceTag condition key on the cluster resource (VERIFIED:
  # service authorization reference, list_amazonelasticmapreduce.html), so they are limited to
  # clusters tagged for this pipeline. UNVERIFIED: whether the tags passed in RunJobFlow are
  # already visible when EMR authorizes these implicit calls. If they are not, CreateCluster
  # fails with AccessDenied (fail closed; that this happens before instances start is
  # INFERRED); the human then decides whether to drop the condition.
  statement {
    sid = "PipelineClusterCreationPolicies"
    actions = [
      "elasticmapreduce:PutAutoTerminationPolicy", "elasticmapreduce:GetAutoTerminationPolicy",
      "elasticmapreduce:PutManagedScalingPolicy",
    ]
    resources = [local.emr_cluster_arns]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/ScholarChainPipeline"
      values   = [var.name_prefix]
    }
  }
  # The EMR cleanup service-linked role, created on first use in an account. Scoped exactly as in
  # the AWS managed AmazonEMRFullAccessPolicy_v2 (emr-managed-policy-fullaccess-v2.html).
  statement {
    sid       = "EmrCleanupServiceLinkedRole"
    actions   = ["iam:CreateServiceLinkedRole"]
    resources = ["arn:${local.p}:iam::${var.account_id}:role/aws-service-role/elasticmapreduce.amazonaws.com*/AWSServiceRoleForEMRCleanup*"]
    condition {
      test     = "StringEquals"
      variable = "iam:AWSServiceName"
      values   = ["elasticmapreduce.amazonaws.com"]
    }
  }
  statement {
    sid       = "OperatePipelineClusters"
    actions   = ["elasticmapreduce:DescribeCluster", "elasticmapreduce:TerminateJobFlows", "elasticmapreduce:AddJobFlowSteps", "elasticmapreduce:DescribeStep", "elasticmapreduce:CancelSteps", "elasticmapreduce:ListSteps"]
    resources = [local.emr_cluster_arns]
    condition {
      test     = "StringEquals"
      variable = "aws:ResourceTag/ScholarChainPipeline"
      values   = [var.name_prefix]
    }
  }
  # Tag-on-create of the pipeline cluster (RunJobFlow with Tags).
  statement {
    sid       = "TagPipelineClusterOnCreate"
    actions   = ["elasticmapreduce:AddTags"]
    resources = [local.emr_cluster_arns]
    condition {
      test     = "StringEquals"
      variable = "aws:RequestTag/ScholarChainPipeline"
      values   = [var.name_prefix]
    }
  }
  # PassedToService values as in AmazonEMRFullAccessPolicy_v2 (PassRoleForElasticMapReduce and
  # PassRoleForEC2).
  statement {
    sid       = "PassEmrServiceRole"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.emr_service[0].arn]
    condition {
      test     = "StringLike"
      variable = "iam:PassedToService"
      values   = ["elasticmapreduce.amazonaws.com*"]
    }
  }
  statement {
    sid       = "PassEmrInstanceRole"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.emr_ec2[0].arn]
    condition {
      test     = "StringLike"
      variable = "iam:PassedToService"
      values   = ["ec2.amazonaws.com*"]
    }
  }
  statement {
    sid       = "PassLoaderRoles"
    actions   = ["iam:PassRole"]
    resources = [aws_iam_role.loader.arn, aws_iam_role.ecs_execution.arn]
    condition {
      test     = "StringEquals"
      variable = "iam:PassedToService"
      values   = ["ecs-tasks.amazonaws.com"]
    }
  }
  statement {
    sid     = "SyncIntegrationRules"
    actions = ["events:PutTargets", "events:PutRule", "events:DescribeRule"]
    resources = [
      "arn:${local.p}:events:${var.region}:${var.account_id}:rule/StepFunctionsGetEventForEMRRunJobFlowRule",
      "arn:${local.p}:events:${var.region}:${var.account_id}:rule/StepFunctionsGetEventForEMRAddJobFlowStepsRule",
      "arn:${local.p}:events:${var.region}:${var.account_id}:rule/StepFunctionsGetEventForEMRTerminateJobFlowsRule",
      "arn:${local.p}:events:${var.region}:${var.account_id}:rule/StepFunctionsGetEventsForECSTaskRule",
    ]
  }
  statement {
    sid       = "RunLoaderTask"
    actions   = ["ecs:RunTask"]
    resources = [local.loader_task_def_arn]
    condition {
      test     = "ArnEquals"
      variable = "ecs:cluster"
      values   = [local.cluster_arn]
    }
  }
  statement {
    sid       = "TrackLoaderTask"
    actions   = ["ecs:StopTask", "ecs:DescribeTasks"]
    resources = ["arn:${local.p}:ecs:${var.region}:${var.account_id}:task/${var.ecs_cluster_name}/*"]
  }
  # Step Functions log delivery APIs have no resource-level permissions.
  statement {
    sid       = "LogDelivery"
    actions   = ["logs:CreateLogDelivery", "logs:GetLogDelivery", "logs:UpdateLogDelivery", "logs:DeleteLogDelivery", "logs:ListLogDeliveries", "logs:PutResourcePolicy", "logs:DescribeResourcePolicies", "logs:DescribeLogGroups"]
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "sfn" {
  count  = local.emr_count
  name   = "pipeline"
  role   = aws_iam_role.sfn[0].id
  policy = data.aws_iam_policy_document.sfn[0].json
}
