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

  release_label            = "emr-spark-8.1.0"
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
    condition     = strcontains(aws_sfn_state_machine.this[0].definition, "$type($steps) = 'array'")
    error_message = "ValidateInput must require steps to be an array (a single object would fail later in the JSONPath Map with an uncaught States.Runtime)."
  }
  assert {
    condition     = strcontains(aws_sfn_state_machine.this[0].definition, "$type($args) = 'array'")
    error_message = "ValidateInput must require step args to be an array when present."
  }
  assert {
    condition     = strcontains(aws_sfn_state_machine.this[0].definition, "arn:aws:ecs:us-east-2:123456789012:task-definition/scholarchain-dev-loader:")
    error_message = "ValidateInput must restrict the loader task definition to revisions of this environment's loader family."
  }
  assert {
    condition     = jsondecode(aws_sfn_state_machine.this[0].definition).States.LoadStores.Arguments.TaskDefinition == "{% $states.input.loader.taskDefinitionArn %}"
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

# --- loader arguments (LoaderMain usage, modules/storage LoaderMain.scala) ----------------------
# Fails on the previous definition: LoadStores passed only SCHOLARCHAIN_RUN_ID and no Command, so
# LoaderMain exited with a usage error. The JSONata itself is not executed here (Step Functions
# evaluates it); these asserts pin the structure and the validation clauses.
run "loader_command_built_from_validated_input" {
  module {
    source = "./modules/pipeline"
  }
  command = plan

  assert {
    condition     = jsondecode(aws_sfn_state_machine.this[0].definition).States.LoadStores.QueryLanguage == "JSONata"
    error_message = "LoadStores must be a JSONata state (variable-length argument list)."
  }
  assert {
    condition = alltrue([for frag in [
      "['--graph-run', $l.graphRun]",
      "['--manifest-prefix', $l.manifestPrefix]",
      "['--stages', $stages]",
      "'neptune,s3vectors'",
      "['--neptune-confirm-polls', $string($l.neptuneConfirmPolls)]",
      "['--neptune-poll-interval-ms', $string($l.neptunePollIntervalMs)]",
    ] : strcontains(jsondecode(aws_sfn_state_machine.this[0].definition).States.LoadStores.Arguments.Overrides.ContainerOverrides[0].Command, frag)])
    error_message = "the loader Command must hold LoaderMain's arguments as separate elements, defaulting --stages to neptune,s3vectors."
  }
  assert {
    condition     = jsondecode(aws_sfn_state_machine.this[0].definition).States.LoadStores.Arguments.Overrides.ContainerOverrides[0].Environment[0].Name == "SCHOLARCHAIN_RUN_ID"
    error_message = "the loader must still receive SCHOLARCHAIN_RUN_ID."
  }
  assert {
    condition     = !strcontains(jsondecode(aws_sfn_state_machine.this[0].definition).States.LoadStores.Arguments.Overrides.ContainerOverrides[0].Command, "dynamodb")
    error_message = "the default stages must not include dynamodb (LoaderMain refuses it)."
  }
  assert {
    condition = alltrue([for frag in [
      "/^run-[0-9a-f]{64}$/",
      "$not($exists($inp.loader.manifestPrefix))",
      "$not($exists($inp.loader.graphRun))",
      "$not($contains($inp.loader.manifestPrefix, '..'))",
      "$allowedStages := [\"neptune\",\"s3vectors\"]",
      "$count($distinct($stagesIn)) = $count($stagesIn)",
      "$inp.loader.neptuneConfirmPolls <= 1000",
      "$inp.loader.neptunePollIntervalMs <= 600000",
    ] : strcontains(jsondecode(aws_sfn_state_machine.this[0].definition).States.ValidateInput.Choices[0].Condition, frag)])
    error_message = "ValidateInput must require exactly one of graphRun / manifestPrefix and bound stages and the poll arguments as LoaderMain does."
  }
  assert {
    condition     = !strcontains(jsondecode(aws_sfn_state_machine.this[0].definition).States.ValidateInput.Choices[0].Condition, "dynamodb")
    error_message = "ValidateInput must not accept the dynamodb stage."
  }
}

# Review F2: JSONata unwraps a one-element PATH sequence, so $type($inp.steps) was 'object' for
# a one-step run (and $type($inp.loader.stages) 'string' for one stage): valid input refused.
# The arrays are now read with $lookup (raw field value). These asserts pin the text only; the
# runtime behaviour is UNVERIFIED until the human's read-only `aws stepfunctions test-state`.
run "single_element_arrays_read_with_lookup" {
  module {
    source = "./modules/pipeline"
  }
  command = plan

  assert {
    condition = alltrue([for frag in [
      "$steps := $lookup($inp, 'steps')",
      "$type($steps) = 'array'",
      "$args := $type($s) = 'object' ? $lookup($s, 'args')",
      "$type($args) = 'array'",
      "$stagesIn := $lookup($lookup($inp, 'loader'), 'stages')",
      "$type($stagesIn) = 'array'",
    ] : strcontains(jsondecode(aws_sfn_state_machine.this[0].definition).States.ValidateInput.Choices[0].Condition, frag)])
    error_message = "steps, step args and loader.stages must be read with $lookup so one-element arrays stay arrays."
  }
  assert {
    condition = !anytrue([for frag in [
      "$type($inp.steps)",
      "$type($s.args)",
      "$type($inp.loader.stages)",
    ] : strcontains(jsondecode(aws_sfn_state_machine.this[0].definition).States.ValidateInput.Choices[0].Condition, frag)])
    error_message = "no array type check may read the array through a path (singleton unwrapping)."
  }
  assert {
    condition     = strcontains(jsondecode(aws_sfn_state_machine.this[0].definition).States.LoadStores.Arguments.Overrides.ContainerOverrides[0].Command, "$st := $lookup($l, 'stages')")
    error_message = "the loader command must read loader.stages with $lookup too."
  }
}

# --- release label (human order: emr-spark-8.1.0 only) -------------------------------------------

run "emr_spark_8_1_0_requests_spark_only" {
  module {
    source = "./modules/pipeline"
  }
  command = plan

  assert {
    condition     = jsondecode(aws_sfn_state_machine.this[0].definition).States.CreateCluster.Parameters.ReleaseLabel == "emr-spark-8.1.0"
    error_message = "CreateCluster must use the configured emr-spark-8.1.0 label."
  }
  assert {
    condition     = jsonencode(jsondecode(aws_sfn_state_machine.this[0].definition).States.CreateCluster.Parameters.Applications) == jsonencode([{ Name = "Spark" }])
    error_message = "for an emr-spark label only Spark is requested (the release lists no Hadoop application; Hadoop is its base)."
  }
}

run "emr_7_label_refused_by_module" {
  module {
    source = "./modules/pipeline"
  }
  command = plan
  variables {
    release_label = "emr-7.0.0"
  }
  expect_failures = [aws_sfn_state_machine.this]
}
