# Neptune Serverless v2 cluster in the data subnets.
#
# - IAM database authentication is on: the storage adapters call the Neptune data API with SigV4
#   (AWS SDK neptunedata client), so access is governed by IAM (neptune-db:*) per role.
# - The bulk-loader role (identity module) is attached to the cluster; the loader reads only the
#   bulk-load staging prefix.
# - Encrypted with the data key, 7-day backups by default, deletion protection and a final
#   snapshot unless cleanup_mode.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

resource "aws_neptune_subnet_group" "this" {
  name       = var.name_prefix
  subnet_ids = var.subnet_ids
  tags       = { Name = var.name_prefix }
}

resource "aws_neptune_cluster_parameter_group" "this" {
  name        = "${var.name_prefix}-cluster"
  family      = var.parameter_group_family
  description = "${var.name_prefix} Neptune cluster parameters"

  parameter {
    name  = "neptune_enable_audit_log"
    value = "1"
  }
}

# Audit log export target, created by Terraform BEFORE the cluster so Neptune uses it instead of
# creating its own group (which would never expire and use no customer key). Name format from
# https://docs.aws.amazon.com/neptune/latest/userguide/cloudwatch-logs.html:
# /aws/neptune/<cluster-name>/<log_type>. "If a log group with the specified name exists,
# Neptune uses that log group." After the first apply the human should confirm that Neptune
# writes to this group (aws logs describe-log-groups --log-group-name-prefix /aws/neptune/).
resource "aws_cloudwatch_log_group" "audit" {
  name              = "/aws/neptune/${var.name_prefix}/audit"
  retention_in_days = var.log_retention_days
  kms_key_id        = var.ops_key_arn
}

resource "aws_neptune_cluster" "this" {
  cluster_identifier                   = var.name_prefix
  engine                               = "neptune"
  engine_version                       = var.engine_version
  port                                 = var.port
  neptune_subnet_group_name            = aws_neptune_subnet_group.this.name
  neptune_cluster_parameter_group_name = aws_neptune_cluster_parameter_group.this.name
  vpc_security_group_ids               = [var.security_group_id]

  storage_encrypted                   = true
  kms_key_arn                         = var.data_key_arn
  iam_database_authentication_enabled = true
  iam_roles                           = [var.loader_role_arn]
  enable_cloudwatch_logs_exports      = ["audit"]

  backup_retention_period   = var.backup_retention_days
  copy_tags_to_snapshot     = true
  deletion_protection       = !var.cleanup_mode
  skip_final_snapshot       = var.cleanup_mode
  final_snapshot_identifier = "${var.name_prefix}-final"
  apply_immediately         = false

  serverless_v2_scaling_configuration {
    min_capacity = var.min_ncu
    max_capacity = var.max_ncu
  }

  tags = { Name = var.name_prefix }

  depends_on = [aws_cloudwatch_log_group.audit]
}

resource "aws_neptune_cluster_instance" "this" {
  count = var.instance_count

  identifier                 = "${var.name_prefix}-${count.index}"
  cluster_identifier         = aws_neptune_cluster.this.id
  engine                     = "neptune"
  instance_class             = "db.serverless"
  auto_minor_version_upgrade = true
  promotion_tier             = count.index
  apply_immediately          = false

  tags = { Name = "${var.name_prefix}-${count.index}" }
}
