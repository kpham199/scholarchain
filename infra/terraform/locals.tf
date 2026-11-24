locals {
  name_prefix = "${var.project}-${var.environment}"
  account_id  = data.aws_caller_identity.current.account_id
  partition   = data.aws_partition.current.partition
  region      = data.aws_region.current.region

  required_tags = {
    Project     = var.project
    Environment = var.environment
    Owner       = var.owner
    CostCenter  = var.cost_center
    ManagedBy   = "terraform"
    Repository  = "scholarchain"
  }

  # Globally unique S3 names are derived from the account and region, never hardcoded.
  bucket_suffix = "${local.account_id}-${local.region}"

  # Container images: one repository per long-running service, plus the one-off loader task.
  image_names = sort(concat(keys(var.ecs_services), ["loader"]))

  # Names shared between modules (IAM policies are built from these, so the policies are exact
  # without creating dependency cycles between modules).
  log_group_names = merge(
    { for k in local.image_names : k => "/${var.project}/${var.environment}/ecs/${k}" },
    { pipeline = "/aws/vendedlogs/states/${local.name_prefix}-pipeline" }
  )
  task_families    = { for k in local.image_names : k => "${local.name_prefix}-${k}" }
  ecs_cluster_name = local.name_prefix

  dynamo_tables = {
    run_ledger        = { name = "${local.name_prefix}-RunLedger", hash_key = "runId", range_key = "entry", ttl = null, pitr = true }
    entity_link_cache = { name = "${local.name_prefix}-EntityLinkCache", hash_key = "sourceRef", range_key = "linkType", ttl = null, pitr = true }
    query_session     = { name = "${local.name_prefix}-QuerySession", hash_key = "sessionId", range_key = null, ttl = "expiresAt", pitr = false }
    evidence_bundle   = { name = "${local.name_prefix}-EvidenceBundle", hash_key = "bundleId", range_key = null, ttl = null, pitr = true }
    artifact_registry = { name = "${local.name_prefix}-ArtifactRegistry", hash_key = "runId", range_key = "artifactKey", ttl = null, pitr = true }
  }

  vector_non_filterable_keys = ["docRecord", "evidenceIds", "runId", "textKey", "textSha256"]
}
