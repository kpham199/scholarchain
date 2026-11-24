provider "aws" {
  region = var.aws_region

  # Refuse to run against any account other than the approved one(s). allowed_account_ids is a
  # required, non-empty variable (see variables.tf), so this check is always on.
  allowed_account_ids = var.allowed_account_ids

  # Required tags on every taggable resource.
  default_tags {
    tags = local.required_tags
  }
}

data "aws_caller_identity" "current" {}
data "aws_partition" "current" {}
data "aws_region" "current" {}
