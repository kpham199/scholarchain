output "state_machine_arn" { value = try(aws_sfn_state_machine.this[0].arn, null) }
output "state_machine_name" { value = try(aws_sfn_state_machine.this[0].name, null) }
