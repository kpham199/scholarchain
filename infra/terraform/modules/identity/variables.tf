variable "name_prefix" { type = string }
variable "account_id" { type = string }
variable "partition" { type = string }
variable "region" { type = string }

variable "data_bucket_arn" { type = string }
variable "artifacts_bucket_arn" { type = string }
variable "logs_bucket_arn" { type = string }
variable "data_prefixes" { type = map(string) }

variable "data_key_arn" { type = string }

variable "table_arns" { type = map(string) }
variable "vector_bucket_arn" { type = string }
variable "vector_index_arns" { type = map(string) }
variable "neptune_cluster_resource_id" { type = string }
variable "neptune_cluster_identifier" { type = string }

variable "image_names" { type = list(string) }
variable "log_group_names" { type = map(string) }
variable "task_families" { type = map(string) }
variable "ecs_cluster_name" { type = string }
variable "pipeline_state_machine_name" { type = string }
variable "metrics_namespace" { type = string }

variable "embedding_provider" {
  description = "Selected embedding provider (voyage | bedrock), or null for the application default (voyage). Bedrock embedding grants exist only for \"bedrock\"."
  type        = string
}
variable "generation_provider" {
  description = "Selected generation provider (anthropic | bedrock), or null for the application default (anthropic). Bedrock generation grants exist only for \"bedrock\"."
  type        = string
}
variable "embedding_model_id" { type = string }
variable "generation_model_id" { type = string }
variable "inference_profiles" {
  type = list(object({
    profile_arn         = string
    model_id            = string
    destination_regions = list(string)
    used_by_loader      = optional(bool, false)
  }))
}
variable "container_secret_arns" {
  description = "Full Secrets Manager ARNs that ECS injects into containers; the execution role gets GetSecretValue on exactly these. Empty while nothing is deployed (no statement is rendered)."
  type        = list(string)
}

variable "emr_enabled" { type = bool }
variable "neptune_loader_trust_source_account" { type = bool }

variable "deployment_principal_arns" { type = list(string) }
variable "plan_principal_arns" { type = list(string) }
variable "pipeline_operator_principal_arns" { type = list(string) }
variable "state_bucket_name" { type = string }
variable "state_key" { type = string }
variable "state_kms_key_arn" { type = string }
