# Foundation: customer managed KMS keys, the account budget and cost allocation tags.
#
# Two keys keep the blast radius and the key policies small:
#   data: S3 data and artifact buckets, DynamoDB, Neptune, S3 Vectors.
#   ops:  CloudWatch Logs log groups and the SNS alarm topic.
# The log bucket and ECR repositories use AWS-managed SSE-S3 (AES256): ALB access log delivery
# requires SSE-S3 on its target bucket, and container images hold no dataset content.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

locals {
  root_arn = "arn:${var.partition}:iam::${var.account_id}:root"
}

# --- data key --------------------------------------------------------------------------------

data "aws_iam_policy_document" "data_key" {
  # Standard key administration statement: the account (through IAM policies) controls the key.
  # Without it the key can become unmanageable. Use of the key is granted per role in identity.
  statement {
    sid       = "AccountAdministration"
    actions   = ["kms:*"]
    resources = ["*"]
    principals {
      type        = "AWS"
      identifiers = [local.root_arn]
    }
  }

  # Required for SSE-KMS on S3 Vectors (AWS docs: s3-vectors-data-encryption).
  statement {
    sid       = "S3VectorsIndexing"
    actions   = ["kms:Decrypt"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["indexing.s3vectors.amazonaws.com"]
    }
    condition {
      test     = "ArnLike"
      variable = "aws:SourceArn"
      values   = ["arn:${var.partition}:s3vectors:${var.region}:${var.account_id}:bucket/*"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }
    condition {
      test     = "ForAnyValue:StringEquals"
      variable = "kms:EncryptionContextKeys"
      values   = ["aws:s3vectors:arn", "aws:s3vectors:resource-id"]
    }
  }
}

resource "aws_kms_key" "data" {
  description             = "${var.name_prefix} data at rest (S3 data lake, DynamoDB, Neptune, S3 Vectors)"
  enable_key_rotation     = true
  deletion_window_in_days = var.deletion_window_days
  policy                  = data.aws_iam_policy_document.data_key.json
}

resource "aws_kms_alias" "data" {
  name          = "alias/${var.name_prefix}-data"
  target_key_id = aws_kms_key.data.key_id
}

# --- ops key ---------------------------------------------------------------------------------

data "aws_iam_policy_document" "ops_key" {
  statement {
    sid       = "AccountAdministration"
    actions   = ["kms:*"]
    resources = ["*"]
    principals {
      type        = "AWS"
      identifiers = [local.root_arn]
    }
  }

  statement {
    sid       = "CloudWatchLogs"
    actions   = ["kms:Encrypt", "kms:Decrypt", "kms:ReEncrypt*", "kms:GenerateDataKey*", "kms:Describe*"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["logs.${var.region}.amazonaws.com"]
    }
    condition {
      test     = "ArnLike"
      variable = "kms:EncryptionContext:aws:logs:arn"
      values   = ["arn:${var.partition}:logs:${var.region}:${var.account_id}:log-group:*"]
    }
  }

  # CloudWatch alarms and EventBridge rules publish to the encrypted SNS alarm topic.
  statement {
    sid       = "AlarmPublishers"
    actions   = ["kms:Decrypt", "kms:GenerateDataKey*"]
    resources = ["*"]
    principals {
      type        = "Service"
      identifiers = ["cloudwatch.amazonaws.com", "events.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "aws:SourceAccount"
      values   = [var.account_id]
    }
  }
}

resource "aws_kms_key" "ops" {
  description             = "${var.name_prefix} operations (CloudWatch Logs, SNS alarms)"
  enable_key_rotation     = true
  deletion_window_in_days = var.deletion_window_days
  policy                  = data.aws_iam_policy_document.ops_key.json
}

resource "aws_kms_alias" "ops" {
  name          = "alias/${var.name_prefix}-ops"
  target_key_id = aws_kms_key.ops.key_id
}

# --- budget ----------------------------------------------------------------------------------

resource "aws_budgets_budget" "monthly" {
  count = var.budget_limit_usd > 0 ? 1 : 0

  name         = "${var.name_prefix}-monthly-cost"
  budget_type  = "COST"
  limit_amount = format("%.2f", var.budget_limit_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  dynamic "notification" {
    for_each = length(var.budget_notification_emails) > 0 ? toset(["50", "80", "100"]) : toset([])
    content {
      comparison_operator        = "GREATER_THAN"
      threshold                  = tonumber(notification.value)
      threshold_type             = "PERCENTAGE"
      notification_type          = "ACTUAL"
      subscriber_email_addresses = var.budget_notification_emails
    }
  }

  dynamic "notification" {
    for_each = length(var.budget_notification_emails) > 0 ? toset(["100"]) : toset([])
    content {
      comparison_operator        = "GREATER_THAN"
      threshold                  = tonumber(notification.value)
      threshold_type             = "PERCENTAGE"
      notification_type          = "FORECASTED"
      subscriber_email_addresses = var.budget_notification_emails
    }
  }
}

# --- cost allocation tags (payer account only) ----------------------------------------------

resource "aws_ce_cost_allocation_tag" "this" {
  for_each = var.activate_cost_allocation_tags ? toset(["Project", "Environment", "CostCenter"]) : toset([])

  tag_key = each.value
  status  = "Active"
}
