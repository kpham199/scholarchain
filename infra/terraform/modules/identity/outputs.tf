output "ecs_execution_role_arn" { value = aws_iam_role.ecs_execution.arn }

output "task_role_arns" {
  value = {
    runtime = aws_iam_role.runtime.arn
    loader  = aws_iam_role.loader.arn
  }
}

output "neptune_loader_role_arn" { value = aws_iam_role.neptune_loader.arn }
output "emr_service_role_arn" { value = try(aws_iam_role.emr_service[0].arn, null) }
output "emr_instance_profile_arn" { value = try(aws_iam_instance_profile.emr_ec2[0].arn, null) }
output "sfn_role_arn" { value = try(aws_iam_role.sfn[0].arn, null) }
output "deployment_role_arn" { value = try(aws_iam_role.deployment[0].arn, null) }
output "plan_role_arn" { value = try(aws_iam_role.plan[0].arn, null) }
output "pipeline_operator_role_arn" { value = try(aws_iam_role.pipeline_operator[0].arn, null) }
