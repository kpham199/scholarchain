# Bounded reproduction pipeline (created only when emr_enabled; EXPENSIVE SCALE CHANGE).
#
# One Step Functions state machine:
#   ValidateInput  JSONata Choice: rejects any input that is not exactly the contract below,
#                  BEFORE a cluster is created. This is the security boundary for whoever can
#                  call states:StartExecution (the pipeline-operator role): the script-side
#                  checks in scripts/reproduce are a convenience, not the control. It checks
#                  JSON types explicitly (steps and args must be arrays, each step an object),
#                  so no later JSONPath state (RunSteps ItemsPath, LoadStores) can hit a
#                  States.Runtime error after the cluster exists: States.Runtime is not caught
#                  by States.ALL, so such an error would skip TerminateClusterOnFailure.
#                  Remaining gap: the JSONata type checks were not executed this session
#                  (UNVERIFIED, see the note at the end of this header); if $type() behaves
#                  differently than read, valid input is rejected here (fail closed, no cluster).
#   CreateCluster  transient EMR cluster (Hadoop + Spark) with a fixed, bounded fleet shape:
#                  1 on-demand primary, emr_core_capacity on-demand core units (HDFS), optional
#                  Spot task fleet; managed scaling capped at emr_max_capacity units, with core
#                  and on-demand capacity pinned so that scaling only ever adds Spot task units.
#   RunSteps       the run's steps, strictly one at a time (Map, MaxConcurrency 1). The state
#                  machine builds every EMR step itself; the input chooses only a job name, a
#                  kind and application arguments:
#                    kind spark : command-runner.jar spark-submit --deploy-mode cluster
#                                 s3://<artifacts>/jobs/<codeVersion>/<job>.jar <args...>
#                    kind hadoop: s3://<artifacts>/jobs/<codeVersion>/<job>.jar <args...>
#                  So only code published under jobs/<codeVersion>/ (deployment role, through
#                  deploy.sh publish-jobs) can run; the jar's manifest Main-Class is the entry
#                  point; no shell command, spark option or main class comes from the input.
#   TerminateCluster always: on success, and from every failure path (with retries).
#   LoadStores     optional ECS Fargate loader task with the image's FIXED command. It runs the
#                  exact task definition REVISION named in the input (loader.taskDefinitionArn),
#                  which must be a revision of this environment's loader family; the script
#                  checks that revision's image tag before starting the execution, so the
#                  checked revision is the one that runs (no "latest ACTIVE" resolution).
#
# Input contract (validated in ValidateInput):
#   runId        ^[a-z0-9][a-z0-9-]{0,79}$
#   codeVersion  40 lowercase hex characters (the Git commit of the published jars)
#   steps        ARRAY of 1..10 objects { name ^[A-Za-z0-9 ._-]{1,100}$, kind spark|hadoop,
#                job ^[a-z0-9][a-z0-9-]{0,40}$, args: array of strings (optional) }
#   loader       optional object { run: boolean, taskDefinitionArn: string }; when run is true,
#                taskDefinitionArn must be
#                arn:<partition>:ecs:<region>:<account>:task-definition/<loader family>:<revision>
#   Other fields (datasetId, datasetVersion, stepsFile, approvedCostRef) are provenance only.
#
# Cost bound (see variables pipeline_timeout_seconds and emr_idle_timeout_seconds):
#   - CreateCluster times out after 30 min. Every step's Task timeout is the run budget left
#     (pipeline_timeout_seconds measured from the execution start, minimum 60 s), so a slow or
#     hung step is caught by the Map Catch and the cluster is terminated.
#   - Terminate states retry 3 times. If termination still fails, or CreateCluster timed out
#     before a cluster ID was known, EMR auto-termination ends the cluster after
#     emr_idle_timeout_seconds of idleness (a still-running YARN application is not idle).
#   - The execution-level TimeoutSeconds is only a backstop above all per-state timeouts. It
#     runs NO Catch, so it does not terminate the cluster by itself.
#   Worst case cluster lifetime with defaults: about pipeline_timeout_seconds + terminate time;
#   longer only if every terminate attempt fails AND a YARN application keeps running.
#
# Spot failure behavior: core nodes are on-demand, so HDFS and YARN application masters survive
# Spot reclaims. Lost task-node containers are retried by YARN/Spark task retry. If Spot capacity
# cannot be provisioned within 10 minutes, the task fleet switches to on-demand. A step that
# still fails fails the run (ActionOnFailure CONTINUE, then the Map fails and the cluster is
# terminated).
#
# The JSONata expressions were not executed this session (no AWS calls allowed). Before the
# first apply the human can check the rendered definition with the read-only API
# `aws stepfunctions validate-state-machine-definition` (UNVERIFIED until then).

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

locals {
  enabled = var.enabled ? 1 : 0

  create_timeout_seconds    = 1800
  terminate_timeout_seconds = 1800
  # Backstop only (no Catch runs on an execution timeout): above every per-state timeout.
  execution_timeout_seconds = var.pipeline_timeout_seconds + 2 * local.terminate_timeout_seconds + var.loader_timeout_seconds + 600

  jobs_prefix = "s3://${var.artifacts_bucket_name}/jobs/"

  task_fleet = var.task_max_spot_capacity > 0 ? [{
    Name                   = "task-spot"
    InstanceFleetType      = "TASK"
    TargetSpotCapacity     = var.task_max_spot_capacity
    TargetOnDemandCapacity = 0
    InstanceTypeConfigs    = [for t in var.task_instance_types : { InstanceType = t, WeightedCapacity = 1 }]
    LaunchSpecifications = {
      SpotSpecification = {
        TimeoutDurationMinutes = 10
        TimeoutAction          = "SWITCH_TO_ON_DEMAND"
        AllocationStrategy     = "capacity-optimized"
      }
    }
  }] : []

  cluster_tags = [
    { Key = "for-use-with-amazon-emr-managed-policies", Value = "true" },
    { Key = "ScholarChainPipeline", Value = var.name_prefix },
    { Key = "Project", Value = var.tags["Project"] },
    { Key = "Environment", Value = var.tags["Environment"] },
    { Key = "CostCenter", Value = var.tags["CostCenter"] },
    { Key = "ManagedBy", Value = "terraform-step-functions" },
  ]

  # Prefix every accepted loader task definition ARN must start with (followed by a revision).
  loader_task_def_prefix = "arn:${var.partition}:ecs:${var.region}:${var.account_id}:task-definition/${var.loader_task_family}:"

  # JSONata (Step Functions JSONata 2.0.6). Types are checked explicitly with $type(): a field
  # read directly from the input keeps its JSON type, including a one-element array (INFERRED
  # from the JSONata path semantics: singleton unwrapping applies to sequences built by path
  # navigation over arrays, not to an array value read as the last step of a path). A single
  # object passed as "steps" is therefore rejected here instead of failing later in the JSONPath
  # Map (States.Runtime, which no Catch handles).
  input_rule = <<-EOT
    (
      $inp := $states.input;
      $isStr := function($v) { $type($v) = 'string' };
      $loaderPrefix := '${local.loader_task_def_prefix}';
      $isStr($inp.runId) and $contains($inp.runId, /^[a-z0-9][a-z0-9-]{0,79}$/)
      and $isStr($inp.codeVersion) and $contains($inp.codeVersion, /^[0-9a-f]{40}$/)
      and $type($inp.steps) = 'array'
      and $count($inp.steps) >= 1 and $count($inp.steps) <= 10
      and $count($filter($inp.steps, function($s) {
        $not(
          $type($s) = 'object'
          and $isStr($s.name) and $contains($s.name, /^[A-Za-z0-9 ._-]{1,100}$/)
          and ($s.kind = 'spark' or $s.kind = 'hadoop')
          and $isStr($s.job) and $contains($s.job, /^[a-z0-9][a-z0-9-]{0,40}$/)
          and (
            $not($exists($s.args))
            or ($type($s.args) = 'array' and $count($filter($s.args, function($a) { $not($isStr($a)) })) = 0)
          )
        )
      })) = 0
      and (
        $not($exists($inp.loader))
        or (
          $type($inp.loader) = 'object' and $type($inp.loader.run) = 'boolean'
          and (
            $inp.loader.run = false
            or (
              $isStr($inp.loader.taskDefinitionArn)
              and $substring($inp.loader.taskDefinitionArn, 0, $length($loaderPrefix)) = $loaderPrefix
              and $contains($substring($inp.loader.taskDefinitionArn, $length($loaderPrefix)), /^[0-9]{1,9}$/)
            )
          )
        )
      )
    )
  EOT

  hadoop_jar_step = <<-EOT
    (
      $jar := '${local.jobs_prefix}' & $states.input.CodeVersion & '/' & $states.input.Step.job & '.jar';
      $states.input.Step.kind = 'spark'
        ? { 'Jar': 'command-runner.jar', 'Args': $append(['spark-submit', '--deploy-mode', 'cluster', $jar], $states.input.Step.args) }
        : { 'Jar': $jar, 'Args': $append([], $states.input.Step.args) }
    )
  EOT

  step_timeout = "$max([60, $round(${var.pipeline_timeout_seconds} - ($toMillis($now()) - $toMillis($states.context.Execution.StartTime)) / 1000)])"

  terminate_retry = [{ ErrorEquals = ["States.ALL"], IntervalSeconds = 30, MaxAttempts = 3, BackoffRate = 2 }]

  definition = {
    Comment        = "ScholarChain bounded pipeline: validated input, transient EMR cluster, sequential published-jar steps, optional fixed loader task."
    TimeoutSeconds = local.execution_timeout_seconds
    StartAt        = "ValidateInput"
    States = {
      ValidateInput = {
        Type          = "Choice"
        QueryLanguage = "JSONata"
        Choices = [{
          Condition = "{% ${trimspace(local.input_rule)} %}"
          Next      = "CreateCluster"
        }]
        Default = "InvalidInput"
      }
      InvalidInput = {
        Type  = "Fail"
        Error = "InvalidInput"
        Cause = "Execution input does not match the pipeline input contract (see infra/terraform/modules/pipeline/main.tf). No cluster was created."
      }
      CreateCluster = {
        Type           = "Task"
        Resource       = "arn:${var.partition}:states:::elasticmapreduce:createCluster.sync"
        TimeoutSeconds = local.create_timeout_seconds
        Parameters = {
          "Name.$"              = "States.Format('${var.name_prefix}-{}', $.runId)"
          ReleaseLabel          = var.release_label
          Applications          = [{ Name = "Hadoop" }, { Name = "Spark" }]
          ServiceRole           = var.emr_service_role_arn
          JobFlowRole           = var.emr_instance_profile_arn
          LogUri                = "s3://${var.log_bucket_name}/emr/"
          SecurityConfiguration = try(aws_emr_security_configuration.this[0].name, null)
          VisibleToAllUsers     = true
          StepConcurrencyLevel  = 1
          AutoTerminationPolicy = { IdleTimeout = var.idle_timeout_seconds }
          Instances = {
            Ec2SubnetIds                  = var.subnet_ids
            EmrManagedMasterSecurityGroup = var.security_group_ids.emr_primary
            EmrManagedSlaveSecurityGroup  = var.security_group_ids.emr_core
            ServiceAccessSecurityGroup    = var.security_group_ids.emr_service
            KeepJobFlowAliveWhenNoSteps   = true
            TerminationProtected          = false
            InstanceFleets = concat([
              {
                Name                   = "primary"
                InstanceFleetType      = "MASTER"
                TargetOnDemandCapacity = 1
                InstanceTypeConfigs    = [{ InstanceType = var.primary_instance_type }]
              },
              {
                Name                   = "core"
                InstanceFleetType      = "CORE"
                TargetOnDemandCapacity = var.core_capacity
                InstanceTypeConfigs    = [{ InstanceType = var.core_instance_type, WeightedCapacity = 1 }]
              },
            ], local.task_fleet)
          }
          # The Step Functions role may need elasticmapreduce:PutManagedScalingPolicy for this
          # (UNVERIFIED; granted, tag-scoped, in modules/identity/pipeline_roles.tf
          # PipelineClusterCreationPolicies).
          ManagedScalingPolicy = {
            ComputeLimits = {
              UnitType                     = "InstanceFleetUnits"
              MinimumCapacityUnits         = var.core_capacity
              MaximumCapacityUnits         = var.max_capacity
              MaximumOnDemandCapacityUnits = var.core_capacity
              MaximumCoreCapacityUnits     = var.core_capacity
            }
          }
          Tags = concat(local.cluster_tags, [{ Key = "RunId", "Value.$" = "$.runId" }])
        }
        ResultSelector = { "ClusterId.$" = "$.ClusterId" }
        ResultPath     = "$.cluster"
        Next           = "RunSteps"
        # No cluster ID is known here; an orphaned cluster is ended by EMR auto-termination.
        Catch = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "PipelineFailed" }]
      }
      RunSteps = {
        Type           = "Map"
        ItemsPath      = "$.steps"
        MaxConcurrency = 1
        ItemSelector = {
          "ClusterId.$"   = "$.cluster.ClusterId"
          "CodeVersion.$" = "$.codeVersion"
          "Step.$"        = "$$.Map.Item.Value"
        }
        ItemProcessor = {
          ProcessorConfig = { Mode = "INLINE" }
          StartAt         = "AddStep"
          States = {
            AddStep = {
              Type           = "Task"
              QueryLanguage  = "JSONata"
              Resource       = "arn:${var.partition}:states:::elasticmapreduce:addStep.sync"
              TimeoutSeconds = "{% ${local.step_timeout} %}"
              Arguments = {
                ClusterId = "{% $states.input.ClusterId %}"
                Step = {
                  Name            = "{% $states.input.Step.name %}"
                  ActionOnFailure = "CONTINUE"
                  HadoopJarStep   = "{% ${trimspace(local.hadoop_jar_step)} %}"
                }
              }
              End = true
            }
          }
        }
        ResultPath = null
        Next       = "TerminateCluster"
        Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "TerminateClusterOnFailure" }]
      }
      TerminateCluster = {
        Type           = "Task"
        Resource       = "arn:${var.partition}:states:::elasticmapreduce:terminateCluster.sync"
        TimeoutSeconds = local.terminate_timeout_seconds
        Parameters     = { "ClusterId.$" = "$.cluster.ClusterId" }
        ResultPath     = null
        Next           = "MaybeLoad"
        Retry          = local.terminate_retry
        Catch          = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "PipelineFailed" }]
      }
      MaybeLoad = {
        Type = "Choice"
        Choices = [{
          And = [
            { Variable = "$.loader", IsPresent = true },
            { Variable = "$.loader.run", IsPresent = true },
            { Variable = "$.loader.run", BooleanEquals = true },
          ]
          Next = "LoadStores"
        }]
        Default = "Succeeded"
      }
      LoadStores = {
        Type           = "Task"
        Resource       = "arn:${var.partition}:states:::ecs:runTask.sync"
        TimeoutSeconds = var.loader_timeout_seconds
        Parameters = {
          Cluster = var.ecs_cluster_arn
          # The exact revision validated in ValidateInput (never "latest ACTIVE").
          "TaskDefinition.$" = "$.loader.taskDefinitionArn"
          LaunchType         = "FARGATE"
          NetworkConfiguration = {
            AwsvpcConfiguration = {
              Subnets        = var.subnet_ids
              SecurityGroups = [var.security_group_ids.loader]
              AssignPublicIp = "DISABLED"
            }
          }
          # The image's own command runs; only the (validated) run ID is passed in.
          Overrides = {
            ContainerOverrides = [{
              Name        = "loader"
              Environment = [{ Name = "SCHOLARCHAIN_RUN_ID", "Value.$" = "$.runId" }]
            }]
          }
        }
        ResultPath = null
        Next       = "Succeeded"
        Catch      = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.error", Next = "PipelineFailed" }]
      }
      TerminateClusterOnFailure = {
        Type           = "Task"
        Resource       = "arn:${var.partition}:states:::elasticmapreduce:terminateCluster.sync"
        TimeoutSeconds = local.terminate_timeout_seconds
        Parameters     = { "ClusterId.$" = "$.cluster.ClusterId" }
        ResultPath     = "$.terminate"
        Next           = "PipelineFailed"
        Retry          = local.terminate_retry
        Catch          = [{ ErrorEquals = ["States.ALL"], ResultPath = "$.terminateError", Next = "PipelineFailed" }]
      }
      PipelineFailed = {
        Type  = "Fail"
        Error = "PipelineFailed"
        Cause = "A pipeline state failed or timed out; see the execution history and the EMR step logs under s3://${var.log_bucket_name}/emr/."
      }
      Succeeded = { Type = "Succeed" }
    }
  }
}

resource "aws_emr_security_configuration" "this" {
  count = local.enabled
  name  = "${var.name_prefix}-pipeline"

  # At-rest encryption with the data key: EMRFS S3 writes (SSE-KMS) and local disks (EBS and
  # instance store). In-transit encryption needs a certificate provider and is not enabled yet.
  configuration = jsonencode({
    EncryptionConfiguration = {
      EnableInTransitEncryption = false
      EnableAtRestEncryption    = true
      AtRestEncryptionConfiguration = {
        S3EncryptionConfiguration = {
          EncryptionMode = "SSE-KMS"
          AwsKmsKey      = var.data_key_arn
        }
        LocalDiskEncryptionConfiguration = {
          EncryptionKeyProviderType = "AwsKms"
          AwsKmsKey                 = var.data_key_arn
          EnableEbsEncryption       = true
        }
      }
    }
  })
}

resource "aws_cloudwatch_log_group" "sfn" {
  count             = local.enabled
  name              = var.log_group_name
  retention_in_days = var.log_retention_days
  kms_key_id        = var.ops_key_arn
}

resource "aws_sfn_state_machine" "this" {
  count    = local.enabled
  name     = var.state_machine_name
  role_arn = var.sfn_role_arn
  type     = "STANDARD"

  definition = jsonencode(local.definition)

  logging_configuration {
    log_destination        = "${aws_cloudwatch_log_group.sfn[0].arn}:*"
    include_execution_data = false
    level                  = "ERROR"
  }

  lifecycle {
    precondition {
      condition     = var.max_capacity >= var.core_capacity
      error_message = "emr_max_capacity must be >= emr_core_capacity."
    }
    precondition {
      condition     = var.release_label != null
      error_message = "emr_release_label is required when emr_enabled."
    }
  }
}
