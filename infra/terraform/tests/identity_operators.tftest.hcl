# modules/identity operator-role tests: creation switches and the state-access preconditions.
#
# Offline: `command = plan` against a MOCKED AWS provider. Policy JSON comes from the mocked
# aws_iam_policy_document data source (a fixed placeholder below), so statement CONTENTS (for
# example the plan-verify Deny list) are not asserted here; they are covered by review and by
# the human's plan reading.
#
#   terraform -chdir=infra/terraform test -filter=tests/identity_operators.tftest.hcl

mock_provider "aws" {
  # Without this, the mock fills the computed json / minified_json with random strings, and the
  # provider's policy-JSON validation on assume_role_policy and aws_iam_role_policy.policy (and
  # on source_policy_documents) rejects them ("invalid character ...").
  mock_data "aws_iam_policy_document" {
    defaults = {
      json          = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"TestMock\",\"Effect\":\"Allow\",\"Action\":\"sts:GetCallerIdentity\",\"Resource\":\"*\"}]}"
      minified_json = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"TestMock\",\"Effect\":\"Allow\",\"Action\":\"sts:GetCallerIdentity\",\"Resource\":\"*\"}]}"
    }
  }
}

variables {
  name_prefix = "scholarchain-dev"
  account_id  = "123456789012"
  partition   = "aws"
  region      = "us-east-2"

  data_bucket_arn      = "arn:aws:s3:::scholarchain-dev-data-123456789012-us-east-2"
  artifacts_bucket_arn = "arn:aws:s3:::scholarchain-dev-artifacts-123456789012-us-east-2"
  logs_bucket_arn      = "arn:aws:s3:::scholarchain-dev-logs-123456789012-us-east-2"
  data_prefixes = {
    raw              = "raw/"
    curated          = "curated/"
    graph            = "graph/"
    semantic_context = "semantic-context/"
    reports          = "reports/"
    logs             = "logs/"
    bulk_load        = "bulk-load-staging/"
  }
  data_key_arn = "arn:aws:kms:us-east-2:123456789012:key/00000000-0000-0000-0000-000000000000"

  table_arns = {
    run_ledger        = "arn:aws:dynamodb:us-east-2:123456789012:table/scholarchain-dev-RunLedger"
    entity_link_cache = "arn:aws:dynamodb:us-east-2:123456789012:table/scholarchain-dev-EntityLinkCache"
    query_session     = "arn:aws:dynamodb:us-east-2:123456789012:table/scholarchain-dev-QuerySession"
    evidence_bundle   = "arn:aws:dynamodb:us-east-2:123456789012:table/scholarchain-dev-EvidenceBundle"
    artifact_registry = "arn:aws:dynamodb:us-east-2:123456789012:table/scholarchain-dev-ArtifactRegistry"
    audit             = "arn:aws:dynamodb:us-east-2:123456789012:table/scholarchain-dev-Audit"
  }
  vector_bucket_arn = "arn:aws:s3vectors:us-east-2:123456789012:bucket/scholarchain-dev-vectors"
  vector_index_arns = {
    researcher_profile        = "arn:aws:s3vectors:us-east-2:123456789012:bucket/scholarchain-dev-vectors/index/researcher-profile"
    collaboration_community   = "arn:aws:s3vectors:us-east-2:123456789012:bucket/scholarchain-dev-vectors/index/collaboration-community"
    paper_abstract            = "arn:aws:s3vectors:us-east-2:123456789012:bucket/scholarchain-dev-vectors/index/paper-abstract"
    collaboration_path        = "arn:aws:s3vectors:us-east-2:123456789012:bucket/scholarchain-dev-vectors/index/collaboration-path"
    topic_institution_summary = "arn:aws:s3vectors:us-east-2:123456789012:bucket/scholarchain-dev-vectors/index/topic-institution-summary"
  }
  neptune_cluster_resource_id = "cluster-TESTTESTTESTTEST"
  neptune_cluster_identifier  = "scholarchain-dev"

  image_names = ["loader", "query-api"]
  log_group_names = {
    loader    = "/scholarchain/dev/ecs/loader"
    query-api = "/scholarchain/dev/ecs/query-api"
    pipeline  = "/aws/vendedlogs/states/scholarchain-dev-pipeline"
  }
  task_families = {
    loader    = "scholarchain-dev-loader"
    query-api = "scholarchain-dev-query-api"
  }
  ecs_cluster_name            = "scholarchain-dev"
  pipeline_state_machine_name = "scholarchain-dev-pipeline"
  metrics_namespace           = "ScholarChain"

  embedding_provider  = null
  generation_provider = null
  embedding_model_id  = null
  generation_model_id = null
  inference_profiles  = []
  container_secret_arns = [
    "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/voyage-AbCdEf",
  ]

  emr_enabled                         = false
  neptune_loader_trust_source_account = false

  deployment_principal_arns        = []
  plan_principal_arns              = []
  pipeline_operator_principal_arns = []
  state_bucket_name                = null
  state_key                        = null
  state_kms_key_arn                = null
}

run "no_operator_roles_by_default" {
  module {
    source = "./modules/identity"
  }
  command = plan

  assert {
    condition     = length(aws_iam_role.plan) == 0 && length(aws_iam_role.deployment) == 0 && length(aws_iam_role.pipeline_operator) == 0
    error_message = "operator roles must not exist while their principal lists are empty."
  }
  # Phase 10 layout: one container (query-api), no worker. Fails on the pre-round-7 module,
  # whose task_role_arns also carried a worker role (and which required jobs_queue_arn/dlq_arn).
  assert {
    condition     = length(output.task_role_arns) == 2 && contains(keys(output.task_role_arns), "runtime") && contains(keys(output.task_role_arns), "loader")
    error_message = "the only ECS task roles are runtime (query-api) and loader; there is no worker role."
  }
  assert {
    condition     = length(aws_iam_role.emr_service) == 0 && length(aws_iam_role.sfn) == 0
    error_message = "pipeline roles must not exist while emr_enabled is false."
  }
}

run "plan_role_requires_state_location" {
  module {
    source = "./modules/identity"
  }
  command = plan
  variables {
    plan_principal_arns = ["arn:aws:iam::123456789012:role/operator"]
  }
  expect_failures = [aws_iam_role.plan]
}

run "deployment_role_requires_state_location" {
  module {
    source = "./modules/identity"
  }
  command = plan
  variables {
    deployment_principal_arns = ["arn:aws:iam::123456789012:role/operator"]
  }
  expect_failures = [aws_iam_role.deployment]
}

run "pipeline_operator_role_requires_state_location" {
  module {
    source = "./modules/identity"
  }
  command = plan
  variables {
    emr_enabled                      = true
    pipeline_operator_principal_arns = ["arn:aws:iam::123456789012:role/operator"]
  }
  expect_failures = [aws_iam_role.pipeline_operator]
}

run "pipeline_operator_role_needs_emr_enabled" {
  module {
    source = "./modules/identity"
  }
  command = plan
  variables {
    pipeline_operator_principal_arns = ["arn:aws:iam::123456789012:role/operator"]
    state_bucket_name                = "example-state-bucket"
    state_key                        = "scholarchain/dev/terraform.tfstate"
  }

  assert {
    condition     = length(aws_iam_role.pipeline_operator) == 0
    error_message = "the pipeline-operator role must not exist while emr_enabled is false."
  }
}

run "operator_roles_created_with_state_location" {
  module {
    source = "./modules/identity"
  }
  command = plan
  variables {
    emr_enabled                      = true
    plan_principal_arns              = ["arn:aws:iam::123456789012:role/operator"]
    deployment_principal_arns        = ["arn:aws:iam::123456789012:role/operator"]
    pipeline_operator_principal_arns = ["arn:aws:iam::123456789012:role/operator"]
    state_bucket_name                = "example-state-bucket"
    state_key                        = "scholarchain/dev/terraform.tfstate"
  }

  assert {
    condition     = length(aws_iam_role.plan) == 1 && length(aws_iam_role_policy.plan) == 1 && length(aws_iam_role_policy_attachment.plan_readonly) == 1
    error_message = "the plan-verify role, its inline policy and the ReadOnlyAccess attachment must exist."
  }
  assert {
    condition     = length(aws_iam_role.deployment) == 1 && length(aws_iam_role_policy.deployment) == 1
    error_message = "the deployment role and its inline policy must exist."
  }
  assert {
    condition     = length(aws_iam_role.pipeline_operator) == 1 && length(aws_iam_role_policy.pipeline_operator) == 1
    error_message = "the pipeline-operator role and its inline policy must exist."
  }
  assert {
    condition     = aws_iam_role.plan[0].max_session_duration == 3600 && aws_iam_role.deployment[0].max_session_duration == 3600
    error_message = "operator sessions are limited to one hour."
  }
}
