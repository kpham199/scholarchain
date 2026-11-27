# DynamoDB operational tables. Key schemas come from modules/storage Dynamo.scala
# (DynamoSchemas): all key attributes are strings, and the adapter uses only conditional PutItem
# and strongly consistent GetItem on the full primary key, so no secondary index is needed.
#
# Capacity: on-demand (PAY_PER_REQUEST). Load is bursty (loader runs) and otherwise tiny
# (interactive queries), so provisioned capacity would sit idle or throttle.
# PITR: on for every table except QuerySession, which holds disposable runtime state with a TTL.
# TTL: QuerySession and Audit (attribute expiresAt, epoch seconds, written by the application).
# Deletion protection: on unless cleanup_mode.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

resource "aws_dynamodb_table" "this" {
  for_each = var.tables

  name                        = each.value.name
  billing_mode                = "PAY_PER_REQUEST"
  hash_key                    = each.value.hash_key
  range_key                   = each.value.range_key
  deletion_protection_enabled = !var.cleanup_mode

  attribute {
    name = each.value.hash_key
    type = "S"
  }

  dynamic "attribute" {
    for_each = each.value.range_key == null ? [] : [each.value.range_key]
    content {
      name = attribute.value
      type = "S"
    }
  }

  dynamic "ttl" {
    for_each = each.value.ttl == null ? [] : [each.value.ttl]
    content {
      attribute_name = ttl.value
      enabled        = true
    }
  }

  point_in_time_recovery {
    enabled = each.value.pitr
  }

  server_side_encryption {
    enabled     = true
    kms_key_arn = var.data_key_arn
  }

  tags = { Name = each.value.name }
}
