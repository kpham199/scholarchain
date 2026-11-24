variable "tables" {
  type = map(object({
    name      = string
    hash_key  = string
    range_key = optional(string)
    ttl       = optional(string)
    pitr      = bool
  }))
}

variable "data_key_arn" { type = string }
variable "cleanup_mode" { type = bool }
