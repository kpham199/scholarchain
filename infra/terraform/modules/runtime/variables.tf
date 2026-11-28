variable "name_prefix" { type = string }
variable "region" { type = string }
variable "cluster_name" { type = string }
variable "image_names" { type = list(string) }
variable "image_tag" { type = string }
variable "log_group_names" { type = map(string) }
variable "task_families" { type = map(string) }
variable "log_retention_days" { type = number }
variable "ops_key_arn" { type = string }
variable "cleanup_mode" { type = bool }

variable "images_to_keep" {
  type    = number
  default = 30
}

variable "services" {
  description = "Validated by the root variable ecs_services: exactly one service, query-api, port 8080, at most one task."
  type = map(object({
    role          = string
    cpu           = number
    memory        = number
    port          = optional(number)
    desired_count = number
    min_count     = number
    max_count     = number
    use_spot      = optional(bool, false)
    ingress       = optional(bool, false)
  }))
}

# Validated by the root variables of the same names (1 <= min <= max <= 3).
variable "query_api_min_capacity" { type = number }
variable "query_api_max_capacity" { type = number }
variable "query_api_requests_per_target" { type = number }

variable "loader_cpu" { type = number }
variable "loader_memory" { type = number }

variable "execution_role_arn" { type = string }
variable "task_role_arns" { type = map(string) }

variable "environment" {
  description = "Non-secret SCHOLARCHAIN_* deployment settings passed to every container."
  type        = map(string)
}

variable "role_environment" {
  description = "Per task role (runtime, loader): extra non-secret environment variables for that role's containers only (added after the shared environment)."
  type        = map(map(string))
  default     = {}
}

variable "container_secrets" {
  description = "Per task role (runtime, loader): container environment variable name => Secrets Manager ARN. ECS injects the value at task start using the execution role; the value never passes through Terraform."
  type        = map(map(string))
}

variable "vpc_id" { type = string }
variable "app_subnet_ids" { type = list(string) }
variable "public_subnet_ids" { type = list(string) }
variable "security_group_ids" { type = map(string) }

variable "ingress_enabled" { type = bool }
variable "ingress_certificate_arn" { type = string }
variable "log_bucket_name" { type = string }
