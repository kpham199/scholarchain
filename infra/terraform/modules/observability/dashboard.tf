# Every metric widget must carry at least one metric: CloudWatch PutDashboard rejects a metric
# widget whose metrics list is empty. Widgets whose metrics come from a for-expression over a map
# that can be empty (ecs_service_names is {} while image_tag is null, the dev default;
# dynamodb_table_names is guarded the same way for safety) are therefore added only when the map
# is non-empty, like the pipeline and ingress widgets below. The ECS case is covered by
# tests/root.tftest.hcl (dashboard_* runs); the DynamoDB map is never empty from the root module
# (five fixed tables), so its guard is defensive and not reachable from a root test.
locals {
  region = var.region

  widgets = concat(
    length(var.ecs_service_names) == 0 ? [] : [{
      type = "metric", width = 12, height = 6
      properties = {
        title = "ECS CPU and memory by service", region = local.region, stat = "Average", period = 300
        # One row per (metric, service). concat joins the per-metric row lists one level only;
        # flatten() must not be used here, because it is recursive and would merge the rows
        # into one flat list of strings.
        metrics = concat(
          [for k, s in var.ecs_service_names : ["AWS/ECS", "CPUUtilization", "ClusterName", var.ecs_cluster_name, "ServiceName", s]],
          [for k, s in var.ecs_service_names : ["AWS/ECS", "MemoryUtilization", "ClusterName", var.ecs_cluster_name, "ServiceName", s]],
        )
      }
    }],
    [
      {
        type = "metric", width = 12, height = 6
        properties = {
          title = "Neptune", region = local.region, stat = "Average", period = 300
          metrics = [
            ["AWS/Neptune", "ServerlessDatabaseCapacity", "DBClusterIdentifier", var.neptune_cluster_identifier],
            ["AWS/Neptune", "CPUUtilization", "DBClusterIdentifier", var.neptune_cluster_identifier, { yAxis = "right" }],
            ["AWS/Neptune", "TotalRequestsPerSec", "DBClusterIdentifier", var.neptune_cluster_identifier],
            ["AWS/Neptune", "TotalClientErrorsPerSec", "DBClusterIdentifier", var.neptune_cluster_identifier],
            ["AWS/Neptune", "TotalServerErrorsPerSec", "DBClusterIdentifier", var.neptune_cluster_identifier],
          ]
        }
      },
    ],
    length(var.dynamodb_table_names) == 0 ? [] : [{
      type = "metric", width = 12, height = 6
      properties = {
        title = "DynamoDB consumed capacity and throttles", region = local.region, stat = "Sum", period = 300
        # One row per (metric, table), grouped by metric; see the ECS widget for why not flatten().
        metrics = concat(
          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "ConsumedReadCapacityUnits", "TableName", t]],
          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "ConsumedWriteCapacityUnits", "TableName", t]],
          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "ReadThrottleEvents", "TableName", t, { yAxis = "right" }]],
          [for k, t in var.dynamodb_table_names : ["AWS/DynamoDB", "WriteThrottleEvents", "TableName", t, { yAxis = "right" }]],
        )
      }
    }],
    [
      {
        type = "metric", width = 12, height = 6
        properties = {
          title = "EMR pipeline clusters (all JobFlowIds)", region = local.region, period = 300
          metrics = [
            [{ expression = "SEARCH('{AWS/ElasticMapReduce,JobFlowId} MetricName=\"AppsFailed\"', 'Sum', 300)", id = "failed", label = "AppsFailed" }],
            [{ expression = "SEARCH('{AWS/ElasticMapReduce,JobFlowId} MetricName=\"YARNMemoryAvailablePercentage\"', 'Average', 300)", id = "mem", label = "YARN memory available %" }],
            [{ expression = "SEARCH('{AWS/ElasticMapReduce,JobFlowId} MetricName=\"TotalUnitsRunning\"', 'Average', 300)", id = "units", label = "Fleet units running" }],
          ]
        }
      },
      {
        type = "metric", width = 12, height = 6
        properties = {
          title = "Application: API latency and errors", region = local.region, period = 300
          metrics = [
            [local.ns, "ApiLatencyMs", "Environment", local.env, { stat = "p50" }],
            [local.ns, "ApiLatencyMs", "Environment", local.env, { stat = "p95" }],
            [local.ns, "ApiErrors", "Environment", local.env, { stat = "Sum", yAxis = "right" }],
          ]
        }
      },
      {
        type = "metric", width = 12, height = 6
        properties = {
          title = "Application: LLM usage and store client errors", region = local.region, stat = "Sum", period = 300
          metrics = [
            [local.ns, "LlmCalls", "Environment", local.env],
            [local.ns, "LlmInputTokens", "Environment", local.env, { yAxis = "right" }],
            [local.ns, "LlmOutputTokens", "Environment", local.env, { yAxis = "right" }],
            [local.ns, "S3VectorsClientErrors", "Environment", local.env],
            [local.ns, "NeptuneClientErrors", "Environment", local.env],
          ]
        }
      },
    ],
    !var.pipeline_enabled ? [] : [{
      type = "metric", width = 12, height = 6
      properties = {
        title = "Pipeline executions", region = local.region, stat = "Sum", period = 300
        metrics = [
          ["AWS/States", "ExecutionsStarted", "StateMachineArn", var.state_machine_arn],
          ["AWS/States", "ExecutionsSucceeded", "StateMachineArn", var.state_machine_arn],
          ["AWS/States", "ExecutionsFailed", "StateMachineArn", var.state_machine_arn],
        ]
      }
    }],
    !var.ingress_enabled ? [] : [{
      type = "metric", width = 12, height = 6
      properties = {
        title = "Ingress latency and 5xx", region = local.region, period = 300
        metrics = [
          ["AWS/ApplicationELB", "TargetResponseTime", "LoadBalancer", var.alb_arn_suffix, { stat = "p95" }],
          ["AWS/ApplicationELB", "HTTPCode_Target_5XX_Count", "LoadBalancer", var.alb_arn_suffix, { stat = "Sum", yAxis = "right" }],
          ["AWS/ApplicationELB", "HTTPCode_ELB_5XX_Count", "LoadBalancer", var.alb_arn_suffix, { stat = "Sum", yAxis = "right" }],
        ]
      }
    }],
  )
}

resource "aws_cloudwatch_dashboard" "this" {
  dashboard_name = var.name_prefix
  dashboard_body = jsonencode({ widgets = local.widgets })
}
