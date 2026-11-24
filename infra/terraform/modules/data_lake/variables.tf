variable "name_prefix" { type = string }
variable "bucket_suffix" { type = string }
variable "account_id" { type = string }
variable "data_key_arn" { type = string }
variable "cleanup_mode" { type = bool }
variable "noncurrent_version_retention_days" { type = number }
variable "s3_log_retention_days" { type = number }
variable "bulk_load_staging_expiration_days" { type = number }

variable "data_prefixes" {
  type = object({
    raw              = string
    curated          = string
    graph            = string
    semantic_context = string
    reports          = string
    logs             = string
    bulk_load        = string
  })
}
