# modules/pipeline tests: creation switch, preconditions, and the parts of the state machine
# definition that carry the input-validation and loader-pinning guarantees.
#
# Offline: `command = plan` against a MOCKED AWS provider. The definition is rendered by
# Terraform from known values, so it can be asserted as a string. The JSONata expressions are
# NOT executed here (Step Functions evaluates them); these tests only prove they are present.
#
#   terraform -chdir=infra/terraform test -filter=tests/pipeline.tftest.hcl

mock_provider "aws" {
  # modules/pipeline reads no aws_iam_policy_document today; kept identical to the other test
  # files so that adding one cannot reintroduce random-string policy JSON.
  mock_data "aws_iam_policy_document" {
    defaults = {
      json          = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"TestMock\",\"Effect\":\"Allow\",\"Action\":\"sts:GetCallerIdentity\",\"Resource\":\"*\"}]}"
      minified_json = "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Sid\":\"TestMock\",\"Effect\":\"Allow\",\"Action\":\"sts:GetCallerIdentity\",\"Resource\":\"*\"}]}"
    }
  }
}

variables {
  enabled            = true
  name_prefix        = "scholarchain-dev"
  partition          = "aws"
  region             = "us-east-2"
  account_id         = "123456789012"
  tags               = { Project = "scholarchain", Environment = "dev", CostCenter = "scholarchain-course" }
  state_machine_name = "scholarchain-dev-pipeline"
  log_group_name     = "/aws/vendedlogs/states/scholarchain-dev-pipeline"
  log_retention_days = 30
  ops_key_arn        = "arn:aws:kms:us-east-2:123456789012:key/00000000-0000-0000-0000-000000000001"
  data_key_arn       = "arn:aws:kms:us-east-2:123456789012:key/00000000-0000-0000-0000-000000000000"
  log_bucket_name    = "scholarchain-dev-logs-123456789012-us-east-2"

  release_label            = "emr-7.0.0"
  primary_instance_type    = "m5.xlarge"
  core_instance_type       = "m5.xlarge"
  core_capacity            = 2
  task_instance_types      = ["m5.xlarge"]
  task_max_spot_capacity   = 0
  max_capacity             = 4
  idle_timeout_seconds     = 3600
  pipeline_timeout_seconds = 14400
  loader_timeout_seconds   = 3600
  artifacts_bucket_name    = "scholarchain-dev-artifacts-123456789012-us-east-2"

  subnet_ids               = ["subnet-00000000000000001", "subnet-00000000000000002"]
  security_group_ids       = { emr_primary = "sg-1", emr_core = "sg-2", emr_service = "sg-3", loader = "sg-4" }
  emr_service_role_arn     = "arn:aws:iam::123456789012:role/scholarchain-dev-emr-service"
  emr_instance_profile_arn = "arn:aws:iam::123456789012:instance-profile/scholarchain-dev-emr-ec2"
  sfn_role_arn             = "arn:aws:iam::123456789012:role/scholarchain-dev-pipeline-sfn"

  ecs_cluster_arn    = "arn:aws:ecs:us-east-2:123456789012:cluster/scholarchain-dev"
  loader_task_family = "scholarchain-dev-loader"
}

run "disabled_creates_nothing" {
  module {
    source = "./modules/pipeline"
  }
  command = plan
  variables {
    enabled = false
  }

  assert {
    condition     = length(aws_sfn_state_machine.this) == 0 && length(aws_emr_security_configuration.this) == 0 && length(aws_cloudwatch_log_group.sfn) == 0
    error_message = "with emr_enabled = false the pipeline module must create nothing."
  }
}

run "definition_validates_types_and_pins_loader_revision" {
  module {
    source = "./modules/pipeline"
  }
  command = plan

  assert {
    condition     = strcontains(aws_sfn_state_machine.this[0].definition, "$type($inp.steps) = 'array'")
    error_message = "ValidateInput must require steps to be an array (a single object would fail later in the JSONPath Map with an uncaught States.Runtime)."
  }
  assert {
    condition     = strcontains(aws_sfn_state_machine.this[0].definition, "$type($s.args) = 'array'")
    error_message = "ValidateInput must require step args to be an array when present."
  }
  assert {
    condition     = strcontains(aws_sfn_state_machine.this[0].definition, "arn:aws:ecs:us-east-2:123456789012:task-definition/scholarchain-dev-loader:")
    error_message = "ValidateInput must restrict the loader task definition to revisions of this environment's loader family."
  }
  assert {
    condition     = strcontains(aws_sfn_state_machine.this[0].definition, "\"TaskDefinition.$\":\"$.loader.taskDefinitionArn\"")
    error_message = "LoadStores must run the validated task definition revision from the input, not the family's latest ACTIVE revision."
  }
  assert {
    condition     = !strcontains(aws_sfn_state_machine.this[0].definition, "\"TaskDefinition\":\"scholarchain-dev-loader\"")
    error_message = "LoadStores must not resolve the loader family by name."
  }
}

run "max_capacity_below_core_capacity_rejected" {
  module {
    source = "./modules/pipeline"
  }
  command = plan
  variables {
    max_capacity = 1
  }
  expect_failures = [aws_sfn_state_machine.this]
}

run "release_label_required_when_enabled" {
  module {
    source = "./modules/pipeline"
  }
  command = plan
  variables {
    release_label = null
  }
  expect_failures = [aws_sfn_state_machine.this]
}
