# Observability: alarm topic, alarms, log metric filters, a pipeline-failure EventBridge rule and
# one dashboard.
#
# Application metrics contract (PROPOSED here; service-engineer and rag-engineer must emit them,
# for example with CloudWatch embedded metric format): namespace var.metrics_namespace,
# dimension Environment, metrics:
#   ApiLatencyMs (per request), ApiErrors (count), LlmCalls (count), LlmInputTokens,
#   LlmOutputTokens (count), S3VectorsClientErrors (count), NeptuneClientErrors (count).
# Until they are emitted the alarms on them stay in INSUFFICIENT_DATA (missing data is treated
# as not breaching), and the dashboard widgets are empty.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

locals {
  ns  = var.metrics_namespace
  env = var.environment
}

# --- alarm topic -----------------------------------------------------------------------------

resource "aws_sns_topic" "alarms" {
  name              = "${var.name_prefix}-alarms"
  kms_master_key_id = var.ops_key_arn
}

data "aws_iam_policy_document" "alarms_topic" {
  statement {
    sid       = "AlarmPublishers"
    actions   = ["sns:Publish"]
    resources = [aws_sns_topic.alarms.arn]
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

resource "aws_sns_topic_policy" "alarms" {
  arn    = aws_sns_topic.alarms.arn
  policy = data.aws_iam_policy_document.alarms_topic.json
}

resource "aws_sns_topic_subscription" "email" {
  for_each  = toset(var.alarm_emails)
  topic_arn = aws_sns_topic.alarms.arn
  protocol  = "email"
  endpoint  = each.value
}

# --- ECS -------------------------------------------------------------------------------------

resource "aws_cloudwatch_metric_alarm" "ecs_cpu_high" {
  for_each            = var.ecs_service_names
  alarm_name          = "${var.name_prefix}-${each.key}-cpu-high"
  alarm_description   = "ECS service ${each.key} CPU above 85% for 15 minutes (a single replica by design: it cannot scale out)."
  namespace           = "AWS/ECS"
  metric_name         = "CPUUtilization"
  dimensions          = { ClusterName = var.ecs_cluster_name, ServiceName = each.value }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = 85
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_log_metric_filter" "errors" {
  for_each       = var.ecs_log_group_names
  name           = "${var.name_prefix}-${each.key}-error-lines"
  log_group_name = each.value
  pattern        = "ERROR"

  metric_transformation {
    name          = "ErrorLogLines-${each.key}"
    namespace     = "${local.ns}/Logs"
    value         = "1"
    default_value = "0"
  }
}

resource "aws_cloudwatch_metric_alarm" "error_lines" {
  for_each            = var.ecs_log_group_names
  alarm_name          = "${var.name_prefix}-${each.key}-error-log-lines"
  alarm_description   = "More than ${var.error_log_line_threshold} ERROR log lines from ${each.key} in 5 minutes."
  namespace           = "${local.ns}/Logs"
  metric_name         = "ErrorLogLines-${each.key}"
  statistic           = "Sum"
  period              = 300
  evaluation_periods  = 1
  threshold           = var.error_log_line_threshold
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]

  depends_on = [aws_cloudwatch_log_metric_filter.errors]
}

# --- Neptune ---------------------------------------------------------------------------------

resource "aws_cloudwatch_metric_alarm" "neptune_capacity_ceiling" {
  alarm_name          = "${var.name_prefix}-neptune-at-max-capacity"
  alarm_description   = "Neptune Serverless capacity near its configured maximum for 15 minutes."
  namespace           = "AWS/Neptune"
  metric_name         = "ServerlessDatabaseCapacity"
  dimensions          = { DBClusterIdentifier = var.neptune_cluster_identifier }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = var.neptune_max_ncu * 0.9
  comparison_operator = "GreaterThanOrEqualToThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_metric_alarm" "neptune_cpu" {
  alarm_name          = "${var.name_prefix}-neptune-cpu-high"
  alarm_description   = "Neptune CPU above 85% for 15 minutes."
  namespace           = "AWS/Neptune"
  metric_name         = "CPUUtilization"
  dimensions          = { DBClusterIdentifier = var.neptune_cluster_identifier }
  statistic           = "Average"
  period              = 300
  evaluation_periods  = 3
  threshold           = 85
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}

# --- DynamoDB --------------------------------------------------------------------------------

resource "aws_cloudwatch_metric_alarm" "dynamodb_throttles" {
  for_each            = var.dynamodb_table_names
  alarm_name          = "${var.name_prefix}-${each.key}-throttles"
  alarm_description   = "Read or write throttle events on ${each.value}."
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]

  metric_query {
    id          = "total"
    expression  = "FILL(r, 0) + FILL(w, 0)"
    label       = "throttle events"
    return_data = true
  }
  metric_query {
    id = "r"
    metric {
      namespace   = "AWS/DynamoDB"
      metric_name = "ReadThrottleEvents"
      dimensions  = { TableName = each.value }
      stat        = "Sum"
      period      = 300
    }
  }
  metric_query {
    id = "w"
    metric {
      namespace   = "AWS/DynamoDB"
      metric_name = "WriteThrottleEvents"
      dimensions  = { TableName = each.value }
      stat        = "Sum"
      period      = 300
    }
  }
}

# --- Step Functions pipeline -----------------------------------------------------------------

resource "aws_cloudwatch_metric_alarm" "pipeline_failed" {
  count               = var.pipeline_enabled ? 1 : 0
  alarm_name          = "${var.name_prefix}-pipeline-failed"
  alarm_description   = "A bounded pipeline execution failed, timed out or was aborted."
  namespace           = "AWS/States"
  metric_name         = "ExecutionsFailed"
  dimensions          = { StateMachineArn = var.state_machine_arn }
  statistic           = "Sum"
  period              = 300
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_event_rule" "pipeline_failed" {
  count       = var.pipeline_enabled ? 1 : 0
  name        = "${var.name_prefix}-pipeline-failed"
  description = "Notify on failed, timed out or aborted pipeline executions."
  event_pattern = jsonencode({
    source        = ["aws.states"]
    "detail-type" = ["Step Functions Execution Status Change"]
    detail = {
      stateMachineArn = [var.state_machine_arn]
      status          = ["FAILED", "TIMED_OUT", "ABORTED"]
    }
  })
}

resource "aws_cloudwatch_event_target" "pipeline_failed" {
  count     = var.pipeline_enabled ? 1 : 0
  rule      = aws_cloudwatch_event_rule.pipeline_failed[0].name
  target_id = "alarms-topic"
  arn       = aws_sns_topic.alarms.arn
}

# --- ingress (ALB) ---------------------------------------------------------------------------

resource "aws_cloudwatch_metric_alarm" "alb_5xx" {
  count               = var.ingress_enabled ? 1 : 0
  alarm_name          = "${var.name_prefix}-ingress-5xx"
  alarm_description   = "Load balancer or target 5xx responses."
  evaluation_periods  = 2
  threshold           = 5
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]

  metric_query {
    id          = "total"
    expression  = "FILL(e, 0) + FILL(t, 0)"
    label       = "5xx"
    return_data = true
  }
  metric_query {
    id = "e"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "HTTPCode_ELB_5XX_Count"
      dimensions  = { LoadBalancer = var.alb_arn_suffix }
      stat        = "Sum"
      period      = 300
    }
  }
  metric_query {
    id = "t"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "HTTPCode_Target_5XX_Count"
      dimensions  = { LoadBalancer = var.alb_arn_suffix }
      stat        = "Sum"
      period      = 300
    }
  }
}

# --- application metrics (proposed contract above) -------------------------------------------

resource "aws_cloudwatch_metric_alarm" "api_latency_p95" {
  alarm_name          = "${var.name_prefix}-api-latency-p95"
  alarm_description   = "API p95 latency above ${var.api_latency_p95_threshold_ms} ms for 15 minutes."
  namespace           = local.ns
  metric_name         = "ApiLatencyMs"
  dimensions          = { Environment = local.env }
  extended_statistic  = "p95"
  period              = 300
  evaluation_periods  = 3
  threshold           = var.api_latency_p95_threshold_ms
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_metric_alarm" "api_errors" {
  alarm_name          = "${var.name_prefix}-api-errors"
  alarm_description   = "API errors above ${var.api_error_threshold} in 5 minutes."
  namespace           = local.ns
  metric_name         = "ApiErrors"
  dimensions          = { Environment = local.env }
  statistic           = "Sum"
  period              = 300
  evaluation_periods  = 1
  threshold           = var.api_error_threshold
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_metric_alarm" "llm_calls_high" {
  alarm_name          = "${var.name_prefix}-llm-calls-per-hour"
  alarm_description   = "More than ${var.llm_calls_per_hour_threshold} LLM calls in one hour (cost guard)."
  namespace           = local.ns
  metric_name         = "LlmCalls"
  dimensions          = { Environment = local.env }
  statistic           = "Sum"
  period              = 3600
  evaluation_periods  = 1
  threshold           = var.llm_calls_per_hour_threshold
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}

resource "aws_cloudwatch_metric_alarm" "s3vectors_client_errors" {
  alarm_name          = "${var.name_prefix}-s3vectors-client-errors"
  alarm_description   = "S3 Vectors client errors reported by the application."
  namespace           = local.ns
  metric_name         = "S3VectorsClientErrors"
  dimensions          = { Environment = local.env }
  statistic           = "Sum"
  period              = 300
  evaluation_periods  = 1
  threshold           = 5
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alarms.arn]
}
