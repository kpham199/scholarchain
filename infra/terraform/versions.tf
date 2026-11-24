# Provider and Terraform version pins.
#
# - The AWS provider is pinned to the 6.x line at or above 6.73. 6.73.0 is the version this
#   configuration was validated against, and it provides the S3 Vectors resources
#   (aws_s3vectors_vector_bucket, aws_s3vectors_index, aws_s3vectors_vector_bucket_policy).
# - .terraform.lock.hcl is committed. It records the exact provider build and its checksums, so
#   every plan uses the same provider. Upgrade it deliberately with `terraform init -upgrade`
#   and review the lock diff.
# - Terraform >= 1.10 is required for S3-native state locking (`use_lockfile`, see backend.tf).
terraform {
  required_version = ">= 1.10.0, < 2.0.0"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.73"
    }
  }
}
