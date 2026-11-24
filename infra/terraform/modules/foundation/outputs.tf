output "data_key_arn" { value = aws_kms_key.data.arn }
output "ops_key_arn" { value = aws_kms_key.ops.arn }
output "budget_name" { value = try(aws_budgets_budget.monthly[0].name, null) }
