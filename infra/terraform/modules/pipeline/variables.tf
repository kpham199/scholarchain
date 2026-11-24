variable "enabled" { type = bool }
variable "name_prefix" { type = string }
variable "partition" { type = string }
variable "region" { type = string }
variable "account_id" { type = string }
variable "tags" { type = map(string) }
variable "state_machine_name" { type = string }
variable "log_group_name" { type = string }
variable "log_retention_days" { type = number }
variable "ops_key_arn" { type = string }
variable "data_key_arn" { type = string }
variable "log_bucket_name" { type = string }

variable "release_label" { type = string }
variable "primary_instance_type" { type = string }
variable "core_instance_type" { type = string }
variable "core_capacity" { type = number }
variable "task_instance_types" { type = list(string) }
variable "task_max_spot_capacity" { type = number }
variable "max_capacity" { type = number }
variable "idle_timeout_seconds" { type = number }
variable "pipeline_timeout_seconds" { type = number }

variable "subnet_ids" { type = list(string) }
variable "security_group_ids" { type = map(string) }
variable "emr_service_role_arn" { type = string }
variable "emr_instance_profile_arn" { type = string }
variable "sfn_role_arn" { type = string }

variable "ecs_cluster_arn" { type = string }
variable "loader_task_family" { type = string }
variable "loader_timeout_seconds" { type = number }
variable "artifacts_bucket_name" { type = string }
