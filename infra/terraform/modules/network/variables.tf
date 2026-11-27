variable "name_prefix" { type = string }
variable "region" { type = string }
variable "vpc_cidr" { type = string }
variable "az_count" { type = number }
variable "nat_gateway_mode" { type = string }
variable "interface_endpoints" { type = list(string) }
variable "flow_logs_enabled" { type = bool }
variable "log_bucket_arn" { type = string }
variable "neptune_port" { type = number }
variable "ingress_enabled" { type = bool }
variable "ingress_allowed_cidr" {
  description = "The one client IPv4 CIDR allowed to reach the ALB on 443 (validated at the root). null while ingress is off."
  type        = string
}

variable "runtime_ingress_ports" {
  description = "Container ports of runtime services that sit behind the ALB."
  type        = list(number)
}

variable "runtime_internal_ports" {
  description = "Container ports of runtime services reachable from other runtime services."
  type        = list(number)
}
