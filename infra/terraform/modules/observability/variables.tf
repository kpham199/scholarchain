variable "name_prefix" { type = string }
variable "environment" { type = string }
variable "region" { type = string }
variable "account_id" { type = string }
variable "ops_key_arn" { type = string }
variable "alarm_emails" { type = list(string) }
variable "metrics_namespace" { type = string }

variable "ecs_cluster_name" { type = string }
variable "ecs_service_names" { type = map(string) }
variable "ecs_log_group_names" { type = map(string) }
variable "neptune_cluster_identifier" { type = string }
variable "neptune_max_ncu" { type = number }
variable "dynamodb_table_names" { type = map(string) }
variable "state_machine_arn" { type = string }
variable "alb_arn_suffix" { type = string }

variable "error_log_line_threshold" {
  type    = number
  default = 10
}

variable "api_latency_p95_threshold_ms" {
  type    = number
  default = 5000
}

variable "api_error_threshold" {
  type    = number
  default = 10
}

variable "llm_calls_per_hour_threshold" {
  type    = number
  default = 500
}

# Plan-time switches: the ARNs above are unknown until the resources exist, so they cannot drive
# count.
variable "pipeline_enabled" { type = bool }
variable "ingress_enabled" { type = bool }
