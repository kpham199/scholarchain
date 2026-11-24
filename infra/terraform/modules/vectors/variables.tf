variable "bucket_name" { type = string }
variable "index_names" { type = map(string) }
variable "dimension" { type = number }
variable "distance_metric" { type = string }
variable "non_filterable_metadata_keys" { type = list(string) }
variable "data_key_arn" { type = string }
variable "admin_principal_arns" { type = list(string) }
variable "cleanup_mode" { type = bool }
