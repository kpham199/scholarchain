output "cluster_name" { value = aws_ecs_cluster.this.name }
output "cluster_arn" { value = aws_ecs_cluster.this.arn }
output "repository_urls" { value = { for k, r in aws_ecr_repository.this : k => r.repository_url } }
output "log_group_names" { value = { for k, g in aws_cloudwatch_log_group.this : k => g.name } }
output "service_names" { value = { for k, s in aws_ecs_service.this : k => s.name } }
output "task_definition_arns" { value = { for k, t in aws_ecs_task_definition.this : k => t.arn } }
output "loader_task_family" { value = try(aws_ecs_task_definition.this["loader"].family, null) }
output "service_discovery_namespace" { value = aws_service_discovery_private_dns_namespace.this.name }
output "ingress_dns_name" { value = try(aws_lb.this[0].dns_name, null) }
output "ingress_arn_suffix" { value = try(aws_lb.this[0].arn_suffix, null) }
output "target_group_arn_suffixes" { value = { for k, t in aws_lb_target_group.this : k => t.arn_suffix } }
output "target_group_arns" { value = { for k, t in aws_lb_target_group.this : k => t.arn } }

# Read from the planned resources (configured values, so known at plan time). Used by the root
# output ingress_probe_paths and by tests/root.tftest.hcl.
output "target_group_health_checks" {
  value = { for k, t in aws_lb_target_group.this : k => { path = t.health_check[0].path, matcher = t.health_check[0].matcher, port = t.port } }
}

output "target_group_deregistration_delays" {
  # The provider types deregistration_delay as a string; seconds as a number here.
  value = { for k, t in aws_lb_target_group.this : k => tonumber(t.deregistration_delay) }
}

# Scalable target bounds and the tracking policy per service (used by tests/root.tftest.hcl).
# An explicit key test, not try(): a wrong attribute path must fail the plan, not read as "no
# policy" (review F3-5).
output "autoscaling" {
  value = {
    for k, t in aws_appautoscaling_target.this : k => {
      min_capacity = t.min_capacity
      max_capacity = t.max_capacity
      policy = contains(keys(aws_appautoscaling_policy.requests), k) ? {
        metric_type        = aws_appautoscaling_policy.requests[k].target_tracking_scaling_policy_configuration[0].predefined_metric_specification[0].predefined_metric_type
        resource_label     = aws_appautoscaling_policy.requests[k].target_tracking_scaling_policy_configuration[0].predefined_metric_specification[0].resource_label
        target_value       = aws_appautoscaling_policy.requests[k].target_tracking_scaling_policy_configuration[0].target_value
        scale_in_cooldown  = aws_appautoscaling_policy.requests[k].target_tracking_scaling_policy_configuration[0].scale_in_cooldown
        scale_out_cooldown = aws_appautoscaling_policy.requests[k].target_tracking_scaling_policy_configuration[0].scale_out_cooldown
      } : null
    }
  }
}

# The healthCheck object each container definition receives (keyed by container name).
output "container_health_checks" { value = local.container_health_checks }

output "probe_paths" {
  value = { readiness = local.readiness_path, liveness = local.liveness_path }
}

# Secret NAMES and ARNs per task definition: the same local the container definitions use (no
# values: ECS resolves the ARNs at task start). Used by tests/root.tftest.hcl.
output "container_secret_refs" {
  value = { for k, l in local.container_secrets : k => { for s in l : s.name => s.valueFrom } }
}

# The /v1/graph refusal rule as planned (null while ingress is off). Used by tests/root.tftest.hcl.
output "graph_block_rule" {
  value = try({
    priority    = aws_lb_listener_rule.deny_graph[0].priority
    paths       = sort(flatten([for c in aws_lb_listener_rule.deny_graph[0].condition : [for p in c.path_pattern : tolist(p.values)]]))
    status_code = aws_lb_listener_rule.deny_graph[0].action[0].fixed_response[0].status_code
    forward_min = min([for r in aws_lb_listener_rule.this : r.priority]...)
  }, null)
}

# Environment variable names per task definition, and the values of a few settings that are
# known at plan time (non-secret; the same local the container definitions use). Used by
# tests/root.tftest.hcl.
output "task_environment_names" {
  value = { for k, l in local.task_environment : k => sort([for e in l : e.name]) }
}
output "task_environment_known" {
  value = { for k, l in local.task_environment : k => { for e in l : e.name => e.value if contains(["SCHOLARCHAIN_CODE_VERSION", "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID", "SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED", "SCHOLARCHAIN_SERVICE_NAME"], e.name) } }
}
