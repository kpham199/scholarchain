# S3 Vectors: one vector bucket (storage.vectorBucket) and one index per
# storage.vectorIndexes.* key (modules/core Config.scala).
#
# - Dimension and distance metric are required inputs with no default: neither is fixed in code.
#   Both force index replacement when changed (AWS docs), so the plan shows a replace.
# - Non-filterable metadata keys come from code: storage VectorMetadata.NonFilterable
#   (textKey, textSha256, runId, evidenceIds) plus rag RagVectorMetadata.DocRecord (docRecord).
#   The filterable keys (kind, entityId, window, embeddingModel, template) need no configuration.
# - SSE-KMS with the data key; the key policy grants the S3 Vectors indexing principal.
# - Access is granted by identity policies on the runtime and loader roles. The bucket policy
#   below is a deletion safeguard: it denies deleting indexes or the bucket to everyone except
#   vector_admin_principal_arns. cleanup_mode removes it.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

resource "aws_s3vectors_vector_bucket" "this" {
  vector_bucket_name = var.bucket_name
  force_destroy      = var.cleanup_mode

  encryption_configuration = [{
    sse_type    = "aws:kms"
    kms_key_arn = var.data_key_arn
  }]

  tags = { Name = var.bucket_name }
}

resource "aws_s3vectors_index" "this" {
  for_each = var.index_names

  vector_bucket_name = aws_s3vectors_vector_bucket.this.vector_bucket_name
  index_name         = each.value
  data_type          = "float32"
  dimension          = var.dimension
  distance_metric    = var.distance_metric

  metadata_configuration {
    non_filterable_metadata_keys = var.non_filterable_metadata_keys
  }

  tags = { Name = each.value, LogicalIndex = each.key }
}

# Resource ARNs, from the service authorization reference
# (https://docs.aws.amazon.com/service-authorization/latest/reference/list_s3vectors.html):
#   VectorBucket  arn:${Partition}:s3vectors:${Region}:${Account}:bucket/${BucketName}
#   Index         arn:${Partition}:s3vectors:${Region}:${Account}:bucket/${BucketName}/index/${IndexName}
# DeleteIndex requires the Index resource and DeleteVectorBucket the VectorBucket resource, so
# the two ARNs below cover both actions. That a vector bucket policy is evaluated for requests
# on the bucket's indexes is INFERRED (not stated on the pages read).
# With an empty admin_principal_arns the deny is unconditional, which makes an index REPLACE
# fail at apply time, not at plan time (see the root variable vector_admin_principal_arns).
data "aws_iam_policy_document" "deny_delete" {
  statement {
    sid       = "DenyIndexAndBucketDeletion"
    effect    = "Deny"
    actions   = ["s3vectors:DeleteIndex", "s3vectors:DeleteVectorBucket"]
    resources = [aws_s3vectors_vector_bucket.this.vector_bucket_arn, "${aws_s3vectors_vector_bucket.this.vector_bucket_arn}/index/*"]
    principals {
      type        = "*"
      identifiers = ["*"]
    }
    dynamic "condition" {
      for_each = length(var.admin_principal_arns) > 0 ? [1] : []
      content {
        test     = "ArnNotLike"
        variable = "aws:PrincipalArn"
        values   = var.admin_principal_arns
      }
    }
  }
}

resource "aws_s3vectors_vector_bucket_policy" "this" {
  count             = var.cleanup_mode ? 0 : 1
  vector_bucket_arn = aws_s3vectors_vector_bucket.this.vector_bucket_arn
  policy            = data.aws_iam_policy_document.deny_delete.json
}
