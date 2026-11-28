# Root module tests: variable validations, check blocks, and the cost-free dev defaults.
#
# Offline: every run uses `command = plan` against a MOCKED AWS provider (no credentials, no
# AWS calls, no state). Run from the repository root with:
#
#   terraform -chdir=infra/terraform init -backend=false -input=false
#   terraform -chdir=infra/terraform test
#
# The file-level variables mirror environments/dev.tfvars plus the values a human-local
# dev.local.tfvars supplies (dummy account ID, dummy addresses). Keep them in step with
# dev.tfvars when that file changes. They override -var-file, so a run that must see the
# committed dev.tfvars reads it with file() (run dev_tfvars_holds_query_api_at_1_and_ingress_off,
# review F3-1).
#
# Computed attributes are unknown under the mock at plan time, except where a run sets them with
# override_resource { override_during = plan } (run query_api_scales_1_to_3_on_alb_request_count
# fixes the load balancer and target group arn_suffix to assert resource_label, review F3-2).
#
# Policy document contents are NOT asserted: aws_iam_policy_document is mocked with a fixed
# placeholder, so IAM, KMS key, bucket and topic policy contents are covered only by review and
# the human's reading of a real plan.

mock_provider "aws" {
  mock_data "aws_caller_identity" {
    defaults = {
      account_id = "123456789012"
      arn        = "arn:aws:iam::123456789012:user/test"
      user_id    = "AIDTESTTESTTESTTEST"
    }
  }
  mock_data "aws_partition" {
    defaults = {
      partition  = "aws"
      dns_suffix = "amazonaws.com"
    }
  }
  mock_data "aws_region" {
    defaults = {
      region = "us-east-2"
    }
  }
  mock_data "aws_availability_zones" {
    defaults = {
      names    = ["us-east-2a", "us-east-2b", "us-east-2c"]
      zone_ids = ["use2-az1", "use2-az2", "use2-az3"]
    }
  }
  # Without this, the mock fills the computed json / minified_json with random strings, and the
  # provider's policy-JSON validation on assume_role_policy, aws_kms_key.policy, bucket and topic
  # policies and source_policy_documents rejects them ("invalid character ..."). A fixed, valid
  # placeholder policy; statement CONTENTS are not asserted by these tests.
  mock_data "aws_iam_policy_document" {
    defaults = {
      json          = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"TestMock\",\"Effect\":\"Allow\",\"Action\":\"sts:GetCallerIdentity\",\"Resource\":\"*\"}]}"
      minified_json = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"TestMock\",\"Effect\":\"Allow\",\"Action\":\"sts:GetCallerIdentity\",\"Resource\":\"*\"}]}"
    }
  }
  # Dummy ARN (not the real ELB account for any Region): only keeps the principal well formed.
  mock_data "aws_elb_service_account" {
    defaults = {
      arn = "arn:aws:iam::123456789012:root"
    }
  }
}

variables {
  # environments/dev.tfvars
  environment                = "dev"
  aws_region                 = "us-east-2"
  cleanup_mode               = false
  budget_limit_usd           = 25
  az_count                   = 2
  nat_gateway_mode           = "single"
  interface_endpoints        = []
  neptune_min_ncu            = 1
  neptune_max_ncu            = 4
  neptune_instance_count     = 1
  ingress_enabled            = false
  emr_enabled                = false
  emr_core_capacity          = 2
  emr_task_max_spot_capacity = 0
  emr_max_capacity           = 4
  ingress_allowed_cidr       = null
  query_api_min_capacity     = 1
  query_api_max_capacity     = 1

  # human-local values (dummies)
  voyage_api_key_secret_arn      = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/voyage-AbCdEf"
  anthropic_api_key_secret_arn   = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/anthropic-GhIjKl"
  api_token_secret_arn           = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/api-token-MnOpQr"
  services_graph_run_id          = "run-0000000000000000000000000000000000000000000000000000000000000abc"
  allowed_account_ids            = ["123456789012"]
  neptune_engine_version         = "1.4.5.0"
  neptune_parameter_group_family = "neptune1.4"
  embedding_dimensions           = 1024
  vector_distance_metric         = "cosine"
  budget_notification_emails     = ["budget@example.com"]
  alarm_emails                   = ["alarms@example.com"]
}

# --- dev defaults: no running compute, no EMR, no load balancer ------------------------------

run "dev_defaults_create_no_services_no_emr_no_alb" {
  command = plan

  assert {
    condition     = length(output.ecs_service_names) == 0
    error_message = "dev defaults must create no ECS services (image_tag is null)."
  }
  assert {
    condition     = output.pipeline_state_machine_arn == null
    error_message = "dev defaults must create no pipeline state machine (emr_enabled = false)."
  }
  assert {
    condition     = output.ingress_dns_name == null
    error_message = "dev defaults must create no load balancer (ingress_enabled = false)."
  }
  assert {
    condition     = output.deployment_role_arn == null && output.plan_role_arn == null && output.pipeline_operator_role_arn == null
    error_message = "operator roles must not exist while their principal lists are empty."
  }
  assert {
    condition     = output.project == "scholarchain" && output.name_prefix == "scholarchain-dev"
    error_message = "the project and name_prefix outputs (checked by the scripts) must be scholarchain / scholarchain-dev."
  }
}

# --- neptune_engine_version: numeric comparison against 1.2.0.1 ------------------------------

run "neptune_1_2_0_0_rejected" {
  command = plan
  variables {
    neptune_engine_version = "1.2.0.0"
  }
  expect_failures = [var.neptune_engine_version]
}

run "neptune_1_1_1_0_rejected" {
  command = plan
  variables {
    neptune_engine_version = "1.1.1.0"
  }
  expect_failures = [var.neptune_engine_version]
}

run "neptune_three_part_version_rejected" {
  command = plan
  variables {
    neptune_engine_version = "1.2.0"
  }
  expect_failures = [var.neptune_engine_version]
}

run "neptune_1_2_0_1_accepted" {
  command = plan
  variables {
    neptune_engine_version         = "1.2.0.1"
    neptune_parameter_group_family = "neptune1.2"
  }

  # Accepted means the Neptune module is planned with this version (not skipped by a failed
  # validation upstream); cluster_identifier is configured, so it is known at plan time.
  assert {
    condition     = output.neptune.cluster_identifier == "scholarchain-dev"
    error_message = "engine version 1.2.0.1 must be accepted and the Neptune cluster planned."
  }
}

# A lexical comparison would put "1.10.0.0" below "1.2.0.1"; the rule is numeric.
run "neptune_1_10_0_0_accepted" {
  command = plan
  # The file-level neptune_parameter_group_family is kept unchanged on purpose; nothing
  # validates the engine/family pairing, so it is not an intended real-world pairing.
  variables {
    neptune_engine_version = "1.10.0.0"
  }

  assert {
    condition     = output.neptune.cluster_identifier == "scholarchain-dev"
    error_message = "engine version 1.10.0.0 must be accepted (numeric, not lexical, comparison) and the Neptune cluster planned."
  }
}

# --- ecs_services ------------------------------------------------------------------------------

run "ecs_service_that_may_run_needs_min_count_1" {
  command = plan
  variables {
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 0, min_count = 0, max_count = 1, ingress = true }
    }
  }
  expect_failures = [var.ecs_services]
}

run "ecs_service_running_with_min_count_1_accepted" {
  command = plan
  variables {
    # Dummy 40-hex image tag so the service is actually planned (services exist only with a tag).
    image_tag = "0000000000000000000000000000000000000000"
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 1, min_count = 1, max_count = 1, ingress = true }
    }
  }

  assert {
    condition     = length(output.ecs_service_names) == 1 && contains(keys(output.ecs_service_names), "query-api")
    error_message = "a service with min_count = 1 must be accepted and planned as an ECS service."
  }
}

# --- Phase 10 layout: one query-api replica on port 8080, no worker ---------------------------
# Each of the next four runs fails on the pre-round-7 code, whose validation accepted up to 4
# tasks, any port, a second service and role "worker" (its own default had a worker entry).

# ecs_services counts only switch the service on (1) or off (0); a count of 2 is rejected. The
# replica bounds are query_api_min_capacity / query_api_max_capacity (autoscaling runs below).
run "query_api_desired_and_max_count_2_rejected" {
  command = plan
  variables {
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 2, min_count = 1, max_count = 2, ingress = true }
    }
  }
  expect_failures = [var.ecs_services]
}

# desired_count 1 is not enough: ecs_services max_count 2 is rejected too. Raising the replica
# ceiling goes through query_api_max_capacity, which warns (query_api_multi_replica_splits_state).
run "query_api_max_count_2_rejected" {
  command = plan
  variables {
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 1, min_count = 1, max_count = 2, ingress = true }
    }
  }
  expect_failures = [var.ecs_services]
}

run "query_api_port_other_than_8080_rejected" {
  command = plan
  variables {
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8081, desired_count = 0, min_count = 0, max_count = 0, ingress = true }
    }
  }
  expect_failures = [var.ecs_services]
}

# The pre-round-7 default layout (query-api + worker), even switched off, is rejected.
run "worker_service_entry_rejected" {
  command = plan
  variables {
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 0, min_count = 0, max_count = 0, ingress = true }
      worker    = { role = "worker", cpu = 512, memory = 1024, desired_count = 0, min_count = 0, max_count = 0, use_spot = true }
    }
  }
  expect_failures = [var.ecs_services]
}

# Putting a running query-api behind the load balancer warns that /readyz has not yet run on dev
# (adapters exist in code; a 503 keeps the target unhealthy). Fails on pre-round-7 code: no such
# check existed.
run "ingress_with_running_query_api_is_flagged_not_ready" {
  command = plan
  variables {
    image_tag               = "0000000000000000000000000000000000000000"
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "203.0.113.7/32"
  }
  expect_failures = [check.query_api_not_ready_behind_alb]
}

# --- allowed_account_ids -----------------------------------------------------------------------

run "allowed_account_ids_must_not_be_empty" {
  command = plan
  variables {
    allowed_account_ids = []
  }
  expect_failures = [var.allowed_account_ids]
}

run "allowed_account_ids_must_be_12_digits" {
  command = plan
  variables {
    allowed_account_ids = ["12345"]
  }
  expect_failures = [var.allowed_account_ids]
}

# --- EMR needs a release label -----------------------------------------------------------------

run "emr_enabled_requires_release_label" {
  command = plan
  variables {
    emr_enabled = true
  }
  expect_failures = [var.emr_release_label]
}

# Human order: emr-spark-8.1.0 is the only accepted label; classic EMR 7.x (Scala 2.12 /
# Spark 3.5) and unreviewed 8.x labels are refused.
run "emr_release_label_emr_spark_8_1_0_accepted" {
  command = plan
  variables {
    emr_enabled       = true
    emr_release_label = "emr-spark-8.1.0"
  }
  # Passing = the plan succeeds with no validation or precondition failure.
}

run "emr_release_label_emr_7_refused" {
  command = plan
  variables {
    emr_enabled       = true
    emr_release_label = "emr-7.14.0"
  }
  expect_failures = [var.emr_release_label]
}

run "emr_release_label_emr_6_refused_even_when_disabled" {
  command = plan
  variables {
    emr_release_label = "emr-6.15.0"
  }
  expect_failures = [var.emr_release_label]
}

run "emr_release_label_unreviewed_8_2_0_refused" {
  command = plan
  variables {
    emr_enabled       = true
    emr_release_label = "emr-spark-8.2.0"
  }
  expect_failures = [var.emr_release_label]
}

# --- check blocks (warnings; a plan is still produced) -----------------------------------------

run "budget_without_subscribers_is_flagged" {
  command = plan
  variables {
    budget_notification_emails = []
  }
  expect_failures = [check.budget_has_subscribers]
}

run "alarm_topic_without_subscribers_is_flagged" {
  command = plan
  variables {
    alarm_emails = []
  }
  expect_failures = [check.alarm_topic_has_subscribers]
}

# --- ingress_allowed_cidr: one IPv4 CIDR, never the whole internet ----------------------------
# Fail on the previous code: the variable did not exist (it was the list ingress_allowed_cidrs).

run "ingress_enabled_without_cidr_rejected" {
  command = plan
  variables {
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = null
  }
  expect_failures = [var.ingress_allowed_cidr]
}

# Review F7: prefix length must be /16 or longer.
run "ingress_cidr_slash_15_rejected" {
  command = plan
  variables {
    ingress_allowed_cidr = "10.0.0.0/15"
  }
  expect_failures = [var.ingress_allowed_cidr]
}

run "ingress_cidr_slash_8_rejected" {
  command = plan
  variables {
    ingress_allowed_cidr = "10.0.0.0/8"
  }
  expect_failures = [var.ingress_allowed_cidr]
}

run "ingress_cidr_slash_16_accepted" {
  command = plan
  variables {
    ingress_allowed_cidr = "10.1.0.0/16"
  }
}

run "ingress_cidr_whole_internet_rejected" {
  command = plan
  variables {
    ingress_allowed_cidr = "0.0.0.0/0"
  }
  expect_failures = [var.ingress_allowed_cidr]
}

run "ingress_cidr_two_cidrs_rejected" {
  command = plan
  variables {
    ingress_allowed_cidr = "203.0.113.0/24,198.51.100.0/24"
  }
  expect_failures = [var.ingress_allowed_cidr]
}

run "ingress_cidr_host_bits_rejected" {
  command = plan
  variables {
    ingress_allowed_cidr = "203.0.113.7/24"
  }
  expect_failures = [var.ingress_allowed_cidr]
}

run "ingress_cidr_ipv6_rejected" {
  command = plan
  variables {
    ingress_allowed_cidr = "2001:db8::/32"
  }
  expect_failures = [var.ingress_allowed_cidr]
}

run "ingress_cidr_single_host_accepted" {
  command = plan
  variables {
    ingress_allowed_cidr = "198.51.100.7/32"
  }
}

# Decision D4 (2026-11-28): ingress is approved only to one /32. With ingress on, a wider CIDR
# (here /24, which the /16 rule alone accepts) is REJECTED at plan time (review F6-2). Fails on
# the previous code, which only warned (check ingress_cidr_not_single_host): no validation of
# ingress_allowed_cidr failed, so the expected failure did not occur.
run "ingress_enabled_with_slash_24_rejected" {
  command = plan
  variables {
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "203.0.113.0/24"
  }
  expect_failures = [var.ingress_allowed_cidr]
}

# The same with a /32: accepted (terraform test fails a run on any unexpected failure).
run "ingress_enabled_with_slash_32_accepted" {
  command = plan
  variables {
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "198.51.100.7/32"
  }
}

# --- secret ARNs: full ARN with the 6-character suffix ----------------------------------------

run "secret_arn_without_suffix_rejected" {
  command = plan
  variables {
    voyage_api_key_secret_arn = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/voyage"
  }
  expect_failures = [var.voyage_api_key_secret_arn]
}

# Secrets are required only while something is deployed (image_tag set).
run "secret_arns_not_needed_without_image_tag" {
  command = plan
  variables {
    voyage_api_key_secret_arn    = null
    anthropic_api_key_secret_arn = null
    api_token_secret_arn         = null
  }

  assert {
    condition     = length(output.ecs_service_names) == 0
    error_message = "with image_tag null and no secret ARNs the plan must succeed and deploy nothing."
  }
}

run "deploy_without_anthropic_secret_rejected" {
  command = plan
  variables {
    image_tag                    = "0000000000000000000000000000000000000000"
    anthropic_api_key_secret_arn = null
  }
  expect_failures = [var.anthropic_api_key_secret_arn]
}

run "deploy_without_voyage_secret_rejected" {
  command = plan
  variables {
    image_tag                 = "0000000000000000000000000000000000000000"
    voyage_api_key_secret_arn = null
  }
  expect_failures = [var.voyage_api_key_secret_arn]
}

run "deploy_without_api_token_secret_rejected" {
  command = plan
  variables {
    image_tag            = "0000000000000000000000000000000000000000"
    api_token_secret_arn = null
  }
  expect_failures = [var.api_token_secret_arn]
}

# --- query-api graph settings (step 5 service settings) ---------------------------------------

run "graph_run_id_not_needed_without_image_tag" {
  command = plan
  variables {
    services_graph_run_id = null
  }
}

run "deploy_without_graph_run_id_rejected" {
  command = plan
  variables {
    image_tag             = "0000000000000000000000000000000000000000"
    services_graph_run_id = null
  }
  expect_failures = [var.services_graph_run_id]
}

run "graph_run_id_short_hex_rejected" {
  command = plan
  variables {
    services_graph_run_id = "run-abc"
  }
  expect_failures = [var.services_graph_run_id]
}

run "graph_run_id_uppercase_hex_rejected" {
  command = plan
  variables {
    services_graph_run_id = "run:000000000000000000000000000000000000000000000000000000000000ABCD"
  }
  expect_failures = [var.services_graph_run_id]
}

run "graph_run_id_colon_form_accepted" {
  command = plan
  variables {
    services_graph_run_id = "run:0000000000000000000000000000000000000000000000000000000000000abc"
  }
}

# Phase 11b condition 1: the graph API stays off in dev. (dev is the only approved
# environment, so the separate "not with ingress" rule cannot be isolated in a root test; with
# ingress on as well, both validations of the same variable fail.)
run "graph_api_enabled_refused_in_dev" {
  command = plan
  variables {
    services_graph_api_enabled = true
  }
  expect_failures = [var.services_graph_api_enabled]
}

run "graph_api_enabled_refused_with_ingress" {
  command = plan
  variables {
    services_graph_api_enabled = true
    ingress_enabled            = true
    ingress_certificate_arn    = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr       = "203.0.113.7/32"
  }
  expect_failures = [var.services_graph_api_enabled]
}

run "secret_arn_not_secretsmanager_rejected" {
  command = plan
  variables {
    api_token_secret_arn = "arn:aws:ssm:us-east-2:123456789012:parameter/scholarchain-token-AbCdEf"
  }
  expect_failures = [var.api_token_secret_arn]
}

# --- providers -----------------------------------------------------------------------------------

run "unknown_embedding_provider_rejected" {
  command = plan
  variables {
    embedding_provider = "openai"
  }
  expect_failures = [var.embedding_provider]
}

run "bedrock_generation_without_model_id_rejected" {
  command = plan
  variables {
    generation_provider = "bedrock"
  }
  expect_failures = [var.generation_model_id]
}

# Fails on the previous code: SCHOLARCHAIN_DYNAMO_TABLE_AUDIT and the provider variables were not
# set, and SCHOLARCHAIN_LLM_SECRET_NAME was the secret design.
run "container_environment_audit_table_and_providers" {
  command = plan
  variables {
    embedding_provider  = "voyage"
    generation_provider = "anthropic"
    embedding_model_id  = "voyage-test-model"
    generation_model_id = "anthropic-test-model"
  }

  assert {
    condition     = output.container_environment["SCHOLARCHAIN_DYNAMO_TABLE_AUDIT"] == "scholarchain-dev-Audit"
    error_message = "the containers must receive SCHOLARCHAIN_DYNAMO_TABLE_AUDIT = scholarchain-dev-Audit."
  }
  assert {
    condition     = output.dynamodb_table_names["audit"] == "scholarchain-dev-Audit"
    error_message = "the Audit table must be named scholarchain-dev-Audit."
  }
  assert {
    condition     = !contains(keys(output.container_environment), "SCHOLARCHAIN_DYNAMO_TTL_AUDIT_SECONDS")
    error_message = "the audit TTL must come from the application default (no override)."
  }
  assert {
    condition     = !contains(keys(output.container_environment), "SCHOLARCHAIN_LLM_SECRET_NAME")
    error_message = "the superseded SCHOLARCHAIN_LLM_SECRET_NAME must not be set."
  }
  assert {
    condition     = output.container_environment["SCHOLARCHAIN_EMBEDDING_PROVIDER"] == "voyage" && output.container_environment["SCHOLARCHAIN_GENERATION_PROVIDER"] == "anthropic"
    error_message = "the provider selections must reach the containers."
  }
  assert {
    condition     = output.container_environment["SCHOLARCHAIN_EMBEDDING_MODEL_ID"] == "voyage-test-model" && output.container_environment["SCHOLARCHAIN_GENERATION_MODEL_ID"] == "anthropic-test-model"
    error_message = "the model IDs must reach the containers."
  }
  assert {
    # Keys only: some values (Neptune endpoints) are unknown until apply.
    condition     = length(setintersection(keys(output.container_environment), ["VOYAGE_API_KEY", "ANTHROPIC_API_KEY", "SCHOLARCHAIN_API_TOKEN"])) == 0
    error_message = "the secrets must not be in the plain container environment (ECS injects them)."
  }
}

run "dev_defaults_set_no_provider_variables" {
  command = plan

  assert {
    condition     = length([for k in keys(output.container_environment) : k if strcontains(k, "PROVIDER") || strcontains(k, "MODEL_ID")]) == 0
    error_message = "unset providers and model IDs must not be passed (the application defaults apply)."
  }
}

# --- dashboard body (module.observability.dashboard_body) ---------------------------------------
# CloudWatch PutDashboard rejects a metric widget whose metrics list is empty. The body is
# rendered by jsonencode from names that are configured values (known at plan, also under the
# mock), so it is decoded and asserted here. Whether CloudWatch accepts the body is NOT tested.
# These runs, and the last run below, reference child-module outputs and are kept at the end.

# Fails without the guard in modules/observability/dashboard.tf: at dev defaults (image_tag
# null -> no ECS services) the ECS widget was rendered with "metrics": [].
run "dashboard_dev_defaults_has_no_empty_metric_widget" {
  command = plan

  assert {
    condition     = alltrue([for w in jsondecode(module.observability.dashboard_body).widgets : length(w.properties.metrics) > 0])
    error_message = "every dashboard widget must have at least one metric (CloudWatch PutDashboard rejects an empty metrics list)."
  }
  assert {
    condition     = !contains([for w in jsondecode(module.observability.dashboard_body).widgets : w.properties.title], "ECS CPU and memory by service")
    error_message = "with no ECS services (dev default, image_tag null) the ECS widget must be omitted."
  }
  # Shape: every metrics entry must itself be a list (one metric row). A string or an object
  # entry fails: m[0] fails on a string or object, and tostring() succeeds on a string. Round-5
  # code failed this: flatten() is recursive, so the DynamoDB widget's metrics were one flat
  # list of 80 strings and 10 {yAxis} objects.
  assert {
    condition = alltrue([
      for w in jsondecode(module.observability.dashboard_body).widgets :
      alltrue([for m in w.properties.metrics : can(m[0]) && !can(tostring(m))])
    ])
    error_message = "every metrics entry in every dashboard widget must be a list (one metric row), not a flat string or object."
  }
  # Dev defaults: five DynamoDB tables x four metrics = 20 rows. Round-5 code gave 90 entries.
  assert {
    condition = length([
      for w in jsondecode(module.observability.dashboard_body).widgets : w
      if w.properties.title == "DynamoDB consumed capacity and throttles" && length(w.properties.metrics) == 24
    ]) == 1
    error_message = "the DynamoDB widget must have exactly 24 metric rows at dev defaults (6 tables x 4 metrics)."
  }
}

# Guards against an over-broad fix: with a running service the ECS widget is still present.
run "dashboard_with_service_renders_ecs_widget" {
  command = plan
  variables {
    image_tag = "0000000000000000000000000000000000000000"
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 1, min_count = 1, max_count = 1, ingress = true }
    }
  }

  assert {
    condition = length([
      for w in jsondecode(module.observability.dashboard_body).widgets : w
      if w.properties.title == "ECS CPU and memory by service" && length(w.properties.metrics) == 2
    ]) == 1
    error_message = "with one ECS service the ECS widget must be present with its CPU and memory metrics (2 metrics)."
  }
  assert {
    condition     = alltrue([for w in jsondecode(module.observability.dashboard_body).widgets : length(w.properties.metrics) > 0])
    error_message = "every dashboard widget must have at least one metric."
  }
  # Same shape check as the dev-defaults run; here it also covers the ECS widget. Round-5 code
  # failed it: the ECS metrics were one flat list of 12 strings.
  assert {
    condition = alltrue([
      for w in jsondecode(module.observability.dashboard_body).widgets :
      alltrue([for m in w.properties.metrics : can(m[0]) && !can(tostring(m))])
    ])
    error_message = "every metrics entry in every dashboard widget must be a list (one metric row), not a flat string or object."
  }
  assert {
    condition = length([
      for w in jsondecode(module.observability.dashboard_body).widgets : w
      if w.properties.title == "DynamoDB consumed capacity and throttles" && length(w.properties.metrics) == 24
    ]) == 1
    error_message = "the DynamoDB widget must have exactly 24 metric rows (6 tables x 4 metrics)."
  }
}

# --- Phase 10 layout at defaults, and the health probes (child-module outputs, kept at the end) --

# Fails on pre-round-7 code: its defaults had a worker service, a worker task role, a worker
# security group and an SQS jobs queue with DLQ (dashboard widget "SQS jobs queue and DLQ").
run "dev_defaults_single_query_api_no_worker_no_queue" {
  command = plan

  assert {
    condition     = length(var.ecs_services) == 1 && var.ecs_services["query-api"].port == 8080 && var.ecs_services["query-api"].desired_count == 1 && var.ecs_services["query-api"].max_count == 1
    error_message = "the default layout is one query-api service on port 8080 with desired_count = max_count = 1."
  }
  assert {
    condition     = !contains(keys(module.identity.task_role_arns), "worker")
    error_message = "there must be no worker task role."
  }
  assert {
    condition     = !contains(keys(module.network.security_group_ids), "worker")
    error_message = "there must be no worker security group."
  }
  assert {
    condition     = length([for w in jsondecode(module.observability.dashboard_body).widgets : w if strcontains(w.properties.title, "SQS")]) == 0
    error_message = "there must be no SQS jobs queue (the dashboard must not chart one)."
  }
}

# Fails on pre-round-7 code: the target group checked "/" (health_check_path unset) with matcher
# 200-399, the task definition had no container health check, and these outputs did not exist.
# This configuration (ingress on, running query-api) also trips check
# query_api_not_ready_behind_alb. terraform test fails a run on an unexpected check failure, so it
# is listed in expect_failures. A check block does not halt the plan, so the asserts below still
# run (unlike an expected variable validation failure, which stops the plan before any assert).
run "ingress_probes_readyz_and_container_probes_healthz" {
  command = plan
  variables {
    image_tag               = "0000000000000000000000000000000000000000"
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "203.0.113.7/32"
  }
  expect_failures = [check.query_api_not_ready_behind_alb]

  assert {
    condition     = module.runtime.target_group_health_checks["query-api"].path == "/readyz"
    error_message = "the load balancer target group must health-check GET /readyz."
  }
  assert {
    condition     = module.runtime.target_group_health_checks["query-api"].matcher == "200"
    error_message = "the target group matcher must be exactly 200 (a 503 from /readyz must NOT count as healthy)."
  }
  assert {
    condition     = module.runtime.target_group_health_checks["query-api"].port == 8080
    error_message = "the target group must forward to port 8080."
  }
  assert {
    condition     = output.ingress_probe_paths["query-api"].readiness == "/readyz" && output.ingress_probe_paths["query-api"].liveness == "/healthz"
    error_message = "ingress_probe_paths (read by smoke-test.sh) must be readiness /readyz and liveness /healthz."
  }
  assert {
    condition     = strcontains(join(" ", module.runtime.container_health_checks["query-api"].command), "GET /healthz ")
    error_message = "the query-api container health check must probe GET /healthz."
  }
  assert {
    condition     = strcontains(join(" ", module.runtime.container_health_checks["query-api"].command), "/dev/tcp/127.0.0.1/8080 ")
    error_message = "the query-api container health check must probe port 8080."
  }
  assert {
    condition     = !contains(keys(module.runtime.container_health_checks), "loader")
    error_message = "the one-off loader (no port) must get no container health check."
  }
}

# Kept last (with the dashboard runs above): it references a child-module output in an assertion.
run "budget_zero_needs_no_subscribers" {
  command = plan
  variables {
    budget_limit_usd           = 0
    budget_notification_emails = []
  }

  # budget_limit_usd = 0 creates no budget, which is why no subscriber is needed.
  assert {
    condition     = module.foundation.budget_name == null
    error_message = "budget_limit_usd = 0 must create no budget."
  }
}

# --- Phase 13b: audit table, secrets, Bedrock gating, graph refusal (child-module outputs) ------

# Fails on the previous code: there was no audit table.
run "audit_table_matches_dynamo_schema" {
  command = plan

  assert {
    condition     = module.dynamodb.table_settings["audit"].hash_key == "auditId" && module.dynamodb.table_settings["audit"].range_key == null
    error_message = "Audit must have hash key auditId and no sort key (DynamoSchemas.Audit)."
  }
  assert {
    condition     = module.dynamodb.table_settings["audit"].ttl == "expiresAt"
    error_message = "Audit TTL must be enabled on expiresAt."
  }
  assert {
    condition     = module.dynamodb.table_settings["audit"].pitr == true && module.dynamodb.table_settings["audit"].billing == "PAY_PER_REQUEST"
    error_message = "Audit must be on-demand with PITR, like the other non-disposable tables."
  }
  # Encryption is not asserted: the data key ARN is unknown until apply under the mock. Every
  # table, Audit included, gets the same server_side_encryption block (modules/dynamodb).
}

# Fails on the previous code: the model IDs alone produced Bedrock grants.
run "model_ids_without_bedrock_provider_grant_no_bedrock" {
  command = plan
  variables {
    embedding_model_id  = "voyage-test-model"
    generation_model_id = "anthropic-test-model"
    bedrock_inference_profiles = [{
      profile_arn         = "arn:aws:bedrock:us-east-2:123456789012:inference-profile/us.test-model"
      model_id            = "test-model"
      destination_regions = ["us-east-1", "us-east-2"]
      used_by_loader      = true
    }]
  }

  assert {
    condition     = alltrue([for k, v in module.identity.bedrock_grants : length(v) == 0])
    error_message = "with no provider set to bedrock, no Bedrock model or profile may be granted."
  }
}

run "bedrock_generation_grants_runtime_only" {
  command = plan
  variables {
    generation_provider = "bedrock"
    generation_model_id = "test.generation-model"
    embedding_model_id  = "voyage-test-model"
  }

  assert {
    condition     = jsonencode(module.identity.bedrock_grants.runtime_models) == jsonencode(["arn:aws:bedrock:us-east-2::foundation-model/test.generation-model"])
    error_message = "bedrock generation must grant exactly the generation model to the runtime (not the voyage embedding model ID)."
  }
  assert {
    condition     = length(module.identity.bedrock_grants.loader_models) == 0
    error_message = "the loader only embeds; a bedrock generation provider grants it nothing."
  }
}

run "bedrock_embedding_grants_runtime_and_loader" {
  command = plan
  variables {
    embedding_provider = "bedrock"
    embedding_model_id = "test.embedding-model"
  }

  assert {
    condition     = jsonencode(module.identity.bedrock_grants.runtime_models) == jsonencode(["arn:aws:bedrock:us-east-2::foundation-model/test.embedding-model"]) && jsonencode(module.identity.bedrock_grants.loader_models) == jsonencode(["arn:aws:bedrock:us-east-2::foundation-model/test.embedding-model"])
    error_message = "bedrock embedding must grant the embedding model to runtime and loader."
  }
}

# Fails on the previous code: no container had a secrets entry.
# Fails on the previous code: no SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID was passed, and the
# environment was the same for every container.
run "query_api_graph_settings_and_code_version" {
  command = plan
  variables {
    image_tag = "0123456789abcdef0123456789abcdef01234567"
  }

  assert {
    condition     = module.runtime.task_environment_known["query-api"]["SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID"] == "run-0000000000000000000000000000000000000000000000000000000000000abc"
    error_message = "query-api must receive SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID."
  }
  assert {
    condition     = !contains(module.runtime.task_environment_names["query-api"], "SCHOLARCHAIN_SERVICES_GRAPH_API_ENABLED")
    error_message = "the graph API switch must not be passed while it is false (the application default is off)."
  }
  assert {
    condition     = !contains(module.runtime.task_environment_names["loader"], "SCHOLARCHAIN_SERVICES_GRAPH_RUN_ID")
    error_message = "the loader must not receive query-api's service settings."
  }
  assert {
    condition     = alltrue([for k in ["query-api", "loader"] : can(regex("^[0-9a-f]{7,40}$", module.runtime.task_environment_known[k]["SCHOLARCHAIN_CODE_VERSION"]))])
    error_message = "SCHOLARCHAIN_CODE_VERSION must be a git commit ([0-9a-f]{7,40}) in every container."
  }
  assert {
    condition     = module.runtime.task_environment_known["query-api"]["SCHOLARCHAIN_CODE_VERSION"] == "0123456789abcdef0123456789abcdef01234567"
    error_message = "SCHOLARCHAIN_CODE_VERSION must be the image tag (the commit the images were built from)."
  }
}

run "no_secret_grant_or_injection_without_image_tag" {
  command = plan

  assert {
    condition     = length(module.identity.execution_secret_arns) == 0
    error_message = "with image_tag null the execution role must get no secretsmanager grant."
  }
  assert {
    condition     = length(module.runtime.container_secret_refs) == 0
    error_message = "with image_tag null there are no task definitions and no injected secrets."
  }
}

run "container_secrets_per_task_and_execution_role" {
  command = plan
  variables {
    image_tag = "0000000000000000000000000000000000000000"
  }

  assert {
    condition = module.runtime.container_secret_refs["query-api"] == {
      VOYAGE_API_KEY         = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/voyage-AbCdEf"
      ANTHROPIC_API_KEY      = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/anthropic-GhIjKl"
      SCHOLARCHAIN_API_TOKEN = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/api-token-MnOpQr"
    }
    error_message = "query-api must receive exactly VOYAGE_API_KEY, ANTHROPIC_API_KEY and SCHOLARCHAIN_API_TOKEN from their ARNs."
  }
  assert {
    condition = module.runtime.container_secret_refs["loader"] == {
      VOYAGE_API_KEY = "arn:aws:secretsmanager:us-east-2:123456789012:secret:scholarchain/dev/voyage-AbCdEf"
    }
    error_message = "the loader must receive only VOYAGE_API_KEY."
  }
  assert {
    condition     = length(module.identity.execution_secret_arns) == 3 && alltrue([for a in module.identity.execution_secret_arns : can(regex(":secret:scholarchain/dev/", a))])
    error_message = "the execution role must be granted exactly the three supplied secret ARNs."
  }
}

# Fails on the previous code: /v1/graph/* was forwarded by the /* rule.
run "alb_refuses_graph_api_before_forward" {
  command = plan
  variables {
    image_tag               = "0000000000000000000000000000000000000000"
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "203.0.113.7/32"
  }
  expect_failures = [check.query_api_not_ready_behind_alb]

  assert {
    condition     = module.runtime.graph_block_rule.priority < module.runtime.graph_block_rule.forward_min
    error_message = "the /v1/graph refusal must be evaluated before the /* forward rule."
  }
  assert {
    condition     = jsonencode(module.runtime.graph_block_rule.paths) == jsonencode(["/v1/graph", "/v1/graph/*"])
    error_message = "the refusal must cover /v1/graph and /v1/graph/*."
  }
  assert {
    condition     = module.runtime.graph_block_rule.status_code == "404"
    error_message = "the refusal must answer 404."
  }
}

run "dev_defaults_no_graph_rule" {
  command = plan

  assert {
    condition     = module.runtime.graph_block_rule == null
    error_message = "with ingress off there is no listener and no graph refusal rule."
  }
}

# --- query-api autoscaling: bounds, request-count tracking, draining ------------------------------
# Fail on the pre-6ed26ee code: there were no query_api_*_capacity variables (unknown variable),
# the policy was CPU target tracking, and deregistration_delay was unset (300 s) with no output to
# read it. The scale-in cooldown is 120 s, kept short by human decision D2 (2026-11-28); the
# cooldown assert fails on 6ed26ee, which had raised it to 300 s.

run "query_api_min_capacity_0_rejected" {
  command = plan
  variables {
    query_api_min_capacity = 0
  }
  expect_failures = [var.query_api_min_capacity]
}

run "query_api_min_capacity_fraction_rejected" {
  command = plan
  variables {
    query_api_min_capacity = 1.5
    query_api_max_capacity = 2
  }
  expect_failures = [var.query_api_min_capacity]
}

run "query_api_max_capacity_4_rejected" {
  command = plan
  variables {
    query_api_max_capacity = 4
  }
  expect_failures = [var.query_api_max_capacity]
}

run "query_api_max_below_min_rejected" {
  command = plan
  variables {
    query_api_min_capacity = 2
    query_api_max_capacity = 1
  }
  expect_failures = [var.query_api_max_capacity]
}

run "query_api_requests_per_target_0_rejected" {
  command = plan
  variables {
    query_api_requests_per_target = 0
  }
  expect_failures = [var.query_api_requests_per_target]
}

# Review F3-1: reads the COMMITTED environments/dev.tfvars (file-level variables above would
# otherwise mask it), so it fails if dev.tfvars raises max, lowers min or turns ingress on, or
# if one of those lines is removed (regex finds no match: error). Paths are relative to
# infra/terraform (terraform -chdir=infra/terraform test).
run "dev_tfvars_holds_query_api_at_1_and_ingress_off" {
  command = plan
  variables {
    image_tag              = "0000000000000000000000000000000000000000"
    query_api_min_capacity = tonumber(regex("(?m)^query_api_min_capacity[ \t]*=[ \t]*([0-9]+)[ \t]*$", file("environments/dev.tfvars"))[0])
    query_api_max_capacity = tonumber(regex("(?m)^query_api_max_capacity[ \t]*=[ \t]*([0-9]+)[ \t]*$", file("environments/dev.tfvars"))[0])
    ingress_enabled        = regex("(?m)^ingress_enabled[ \t]*=[ \t]*(true|false)[ \t]*$", file("environments/dev.tfvars"))[0] == "true"
  }

  assert {
    condition     = var.query_api_min_capacity == 1 && var.query_api_max_capacity == 1 && var.query_api_requests_per_target == 20
    error_message = "environments/dev.tfvars must hold query-api at min 1 / max 1 (max 3 only through the Experiment D overlay, decision D1), target 20 requests per target per minute."
  }
  assert {
    condition     = !var.ingress_enabled
    error_message = "environments/dev.tfvars must keep ingress_enabled = false (ingress only through the Experiment D overlay, decision D4)."
  }
  assert {
    condition     = module.runtime.autoscaling["query-api"].min_capacity == 1 && module.runtime.autoscaling["query-api"].max_capacity == 1 && module.runtime.autoscaling["query-api"].policy == null
    error_message = "with dev.tfvars the planned scalable target must be [1, 1] with no tracking policy."
  }
}

# Decisions D1 / D4: plans with the values of the committed overlay template, the placeholders
# replaced by dummies (the address part of the CIDR only: the /NN comes from the file). Fails if
# the template drops a key (regex finds no match: error), sets a max other than 3 or ingress
# off, or uses a prefix other than /32 (the ingress_allowed_cidr validation then fails the
# plan). The two expected warnings are the window's by-design consequences.
run "experiment_d_overlay_template_is_max_3_ingress_slash_32" {
  command = plan
  variables {
    image_tag               = "0000000000000000000000000000000000000000"
    query_api_max_capacity  = tonumber(regex("(?m)^query_api_max_capacity[ \t]*=[ \t]*([0-9]+)[ \t]*$", file("environments/dev.experiment-d.tfvars.example"))[0])
    ingress_enabled         = regex("(?m)^ingress_enabled[ \t]*=[ \t]*(true|false)[ \t]*$", file("environments/dev.experiment-d.tfvars.example"))[0] == "true"
    ingress_allowed_cidr    = "198.51.100.7${regex("(?m)^ingress_allowed_cidr[ \t]*=[ \t]*\"<HUMAN-SUPPLIED[^\"]*>(/[0-9]+)\"[ \t]*$", file("environments/dev.experiment-d.tfvars.example"))[0]}"
    ingress_certificate_arn = length(regex("(?m)^ingress_certificate_arn[ \t]*=[ \t]*\"(<HUMAN-SUPPLIED[^\"]*>)\"[ \t]*$", file("environments/dev.experiment-d.tfvars.example"))[0]) > 0 ? "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000" : null
  }
  expect_failures = [check.query_api_not_ready_behind_alb, check.query_api_multi_replica_splits_state]

  assert {
    condition     = var.query_api_max_capacity == 3 && var.ingress_enabled && endswith(var.ingress_allowed_cidr, "/32")
    error_message = "the Experiment D overlay must set query_api_max_capacity = 3, ingress_enabled = true and a <HUMAN-SUPPLIED ...>/32 ingress_allowed_cidr (decision D4: one /32 only)."
  }
  assert {
    condition     = var.ingress_enabled && length(regexall("(?m)^[a-z_]+[ \t]*=", file("environments/dev.experiment-d.tfvars.example"))) == 4
    error_message = "the Experiment D overlay must set exactly four keys (no other value changes in the window)."
  }
  assert {
    condition     = module.runtime.autoscaling["query-api"].max_capacity == 3 && module.runtime.autoscaling["query-api"].policy != null
    error_message = "with the overlay the scalable target max is 3 and the request-count tracking policy exists."
  }
}

# The Experiment D window configuration (environments/dev.experiment-d.tfvars.example merged):
# ingress on to one /32, max 3. Warns twice by design: /readyz not yet seen on dev, and the
# in-memory state split across replicas (review F3-3). The load balancer and target group
# arn_suffix are fixed with override_resource so that resource_label is known at plan time
# (review F3-2).
run "query_api_scales_1_to_3_on_alb_request_count" {
  command = plan
  variables {
    image_tag               = "0000000000000000000000000000000000000000"
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "203.0.113.7/32"
    query_api_min_capacity  = 1
    query_api_max_capacity  = 3
  }
  override_resource {
    target          = module.runtime.aws_lb.this
    override_during = plan
    values = {
      arn        = "arn:aws:elasticloadbalancing:us-east-2:123456789012:loadbalancer/app/scholarchain-dev-alb/0123456789abcdef"
      arn_suffix = "app/scholarchain-dev-alb/0123456789abcdef"
    }
  }
  override_resource {
    target          = module.runtime.aws_lb_target_group.this
    override_during = plan
    values = {
      arn        = "arn:aws:elasticloadbalancing:us-east-2:123456789012:targetgroup/scholarchain-dev-query-api/fedcba9876543210"
      arn_suffix = "targetgroup/scholarchain-dev-query-api/fedcba9876543210"
    }
  }
  expect_failures = [check.query_api_not_ready_behind_alb, check.query_api_multi_replica_splits_state]

  assert {
    condition     = module.runtime.autoscaling["query-api"].policy.resource_label == "app/scholarchain-dev-alb/0123456789abcdef/targetgroup/scholarchain-dev-query-api/fedcba9876543210"
    error_message = "resource_label must be <ALB arn_suffix>/<target group arn_suffix>: app/<lb>/<id>/targetgroup/<tg>/<id>."
  }
  assert {
    condition     = module.runtime.autoscaling["query-api"].min_capacity == 1 && module.runtime.autoscaling["query-api"].max_capacity == 3
    error_message = "the scalable target must be [1, 3]."
  }
  assert {
    condition     = module.runtime.autoscaling["query-api"].policy.metric_type == "ALBRequestCountPerTarget"
    error_message = "the tracking policy must use ALBRequestCountPerTarget (not CPU)."
  }
  assert {
    condition     = module.runtime.autoscaling["query-api"].policy.target_value == 20
    error_message = "the default target must be 20 requests per target per minute."
  }
  assert {
    condition     = module.runtime.autoscaling["query-api"].policy.scale_out_cooldown == 60 && module.runtime.autoscaling["query-api"].policy.scale_in_cooldown == 120
    error_message = "cooldowns must be scale-out 60 s and scale-in 120 s (decision D2)."
  }
  assert {
    condition     = module.runtime.target_group_deregistration_delays["query-api"] == 60
    error_message = "the target group deregistration delay must be 60 s."
  }
}

run "query_api_no_policy_without_ingress" {
  command = plan
  variables {
    image_tag = "0000000000000000000000000000000000000000"
  }

  assert {
    condition     = module.runtime.autoscaling["query-api"].policy == null
    error_message = "with ingress off there is no load balancer metric, so no tracking policy."
  }
  assert {
    condition     = module.runtime.autoscaling["query-api"].min_capacity == 1 && module.runtime.autoscaling["query-api"].max_capacity == 1
    error_message = "with ingress off the scalable target still holds [1, 1]."
  }
  assert {
    condition     = length(module.runtime.target_group_deregistration_delays) == 0
    error_message = "with ingress off there is no target group."
  }
}

run "query_api_max_above_min_without_ingress_warns" {
  command = plan
  variables {
    image_tag              = "0000000000000000000000000000000000000000"
    query_api_max_capacity = 3
  }
  expect_failures = [check.query_api_autoscaling_without_ingress, check.query_api_multi_replica_splits_state]

  assert {
    condition     = module.runtime.autoscaling["query-api"].policy == null
    error_message = "with ingress off there is no tracking policy, whatever the max."
  }
}

# Review F3-6: ingress on, but the running service has ingress = false. No target group, so no
# policy, and the plan must warn that max > min is then unused. Fails on the previous code: its
# check tested only ingress_enabled, so this plan raised no autoscaling warning (unexpected-pass
# of an expected failure fails the run).
run "query_api_max_above_min_with_service_ingress_false_warns" {
  command = plan
  variables {
    image_tag               = "0000000000000000000000000000000000000000"
    query_api_max_capacity  = 3
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "203.0.113.7/32"
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 1, min_count = 1, max_count = 1, ingress = false }
    }
  }
  expect_failures = [check.query_api_autoscaling_without_ingress, check.query_api_multi_replica_splits_state]

  assert {
    condition     = module.runtime.autoscaling["query-api"].policy == null
    error_message = "a service with ingress = false has no target group, so no tracking policy."
  }
}

# Review F3-3: any max above 1 warns that replicas split the in-memory state, even when
# min == max (so the autoscaling-unused warning does not fire). Fails on the previous code: no
# such check existed.
run "query_api_max_3_warns_multi_replica_splits_state" {
  command = plan
  variables {
    image_tag              = "0000000000000000000000000000000000000000"
    query_api_min_capacity = 3
    query_api_max_capacity = 3
  }
  expect_failures = [check.query_api_multi_replica_splits_state]
}

run "query_api_off_holds_scalable_target_at_0" {
  command = plan
  variables {
    image_tag               = "0000000000000000000000000000000000000000"
    query_api_max_capacity  = 3
    ingress_enabled         = true
    ingress_certificate_arn = "arn:aws:acm:us-east-2:123456789012:certificate/00000000-0000-0000-0000-000000000000"
    ingress_allowed_cidr    = "203.0.113.7/32"
    ecs_services = {
      query-api = { role = "runtime", cpu = 512, memory = 1024, port = 8080, desired_count = 0, min_count = 0, max_count = 0, ingress = true }
    }
  }
  expect_failures = [check.query_api_multi_replica_splits_state]

  assert {
    condition     = module.runtime.autoscaling["query-api"].min_capacity == 0 && module.runtime.autoscaling["query-api"].max_capacity == 0 && module.runtime.autoscaling["query-api"].policy == null
    error_message = "a service that is off (max_count 0) must be held at [0, 0] with no tracking policy."
  }
}
