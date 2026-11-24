variable "name_prefix" { type = string }
variable "account_id" { type = string }
variable "partition" { type = string }
variable "region" { type = string }
variable "deletion_window_days" { type = number }
variable "budget_limit_usd" { type = number }
variable "budget_notification_emails" { type = list(string) }
variable "activate_cost_allocation_tags" { type = bool }
