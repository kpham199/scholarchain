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

# The healthCheck object each container definition receives (keyed by container name).
output "container_health_checks" { value = local.container_health_checks }

output "probe_paths" {
  value = { readiness = local.readiness_path, liveness = local.liveness_path }
}
