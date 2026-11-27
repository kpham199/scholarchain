# Outputs read by scripts/deploy, scripts/smoke, scripts/reproduce and scripts/cleanup (through
# `terraform output -json`). None of them is secret.

output "project" { value = var.project }
output "name_prefix" { value = local.name_prefix }
output "environment" { value = var.environment }
output "aws_region" { value = local.region }
output "account_id" { value = local.account_id }
output "cleanup_mode" { value = var.cleanup_mode }
output "image_tag" { value = var.image_tag }

output "bucket_names" { value = module.data_lake.bucket_names }
output "data_prefixes" { value = var.data_prefixes }
output "dynamodb_table_names" { value = module.dynamodb.table_names }

output "vector_bucket_name" { value = module.vectors.bucket_name }
output "vector_index_names" { value = module.vectors.index_names }

output "neptune" {
  value = {
    cluster_identifier = module.neptune.cluster_identifier
    writer_endpoint    = module.neptune.writer_endpoint
    reader_endpoint    = module.neptune.reader_endpoint
    port               = module.neptune.port
  }
}

output "ecr_repository_urls" { value = module.runtime.repository_urls }
output "ecs_cluster_name" { value = module.runtime.cluster_name }
output "ecs_service_names" { value = module.runtime.service_names }
output "ingress_dns_name" { value = module.runtime.ingress_dns_name }

# Per service behind the load balancer: the readiness path the target group checks (read from
# the planned target group) and the liveness path. Empty while ingress is off or image_tag is
# null. scripts/smoke/smoke-test.sh probes both through --base-url.
output "ingress_probe_paths" {
  value = { for k, hc in module.runtime.target_group_health_checks : k => { readiness = hc.path, liveness = module.runtime.probe_paths.liveness } }
}

# Target group per ingress service, for the read-only target-health check in smoke-test.sh.
output "ingress_target_group_arns" { value = module.runtime.target_group_arns }

output "pipeline_state_machine_arn" { value = module.pipeline.state_machine_arn }
output "loader_task_family" { value = local.task_families["loader"] }
output "deployment_role_arn" { value = module.identity.deployment_role_arn }
output "plan_role_arn" { value = module.identity.plan_role_arn }
output "pipeline_operator_role_arn" { value = module.identity.pipeline_operator_role_arn }
output "alarm_topic_arn" { value = module.observability.alarm_topic_arn }
output "dashboard_name" { value = module.observability.dashboard_name }

# The container environment, for local configuration files and the deploy record. No secrets:
# API keys and the service token are injected by ECS from Secrets Manager and are not in this map.
output "container_environment" { value = local.container_environment }
