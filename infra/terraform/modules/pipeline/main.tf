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
#                  Array fields are read with $lookup so that one-element arrays (a one-step run,
#                  one loader stage) are not unwrapped by JSONata path semantics (see input_rule).
#                  Remaining gap: the JSONata type checks were not executed this session
#                  (UNVERIFIED, see the note at the end of this header); if $type() or $lookup
#                  behave differently than read, valid input is rejected here (fail closed, no
#                  cluster).
#   CreateCluster  transient EMR cluster (release emr-spark-8.1.0: Spark requested, Hadoop/YARN/
#                  HDFS/MapReduce as the release base, see emr_applications) with a fixed,
#                  bounded fleet shape:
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
#   LoadStores     optional ECS Fargate loader task. It runs the exact task definition REVISION
#                  named in the input (loader.taskDefinitionArn), which must be a revision of
#                  this environment's loader family; the script checks that revision's image tag
#                  before starting the execution, so the checked revision is the one that runs
#                  (no "latest ACTIVE" resolution). Its container Command is LoaderMain's
#                  argument list, built by the state machine from validated loader fields, one
#                  array element per argument (no shell). SCHOLARCHAIN_RUN_ID is set as before.
#                  packaging/images.tsv (build-engineer) declares the loader ENTRYPOINT as
#                  "/opt/docker/bin/loader --", so the Command elements arrive after "--" as
#                  LoaderMain's arguments; deploy.sh build-push refuses to push an image whose
#                  entrypoint differs from that table. Pass-through by the start script is
#                  checked by scripts/package.sh, not by these tests.
#
# Input contract (validated in ValidateInput):
#   runId        ^[a-z0-9][a-z0-9-]{0,79}$
#   codeVersion  40 lowercase hex characters (the Git commit of the published jars)
#   steps        ARRAY of 1..10 objects { name ^[A-Za-z0-9 ._-]{1,100}$, kind spark|hadoop,
#                job ^[a-z0-9][a-z0-9-]{0,40}$, args: array of strings (optional) }
#   loader       optional object { run: boolean, taskDefinitionArn, graphRun | manifestPrefix,
#                stages, neptuneConfirmPolls, neptunePollIntervalMs }; when run is true:
#                  taskDefinitionArn  arn:<partition>:ecs:<region>:<account>:task-definition/
#                                     <loader family>:<revision>
#                  EXACTLY ONE of
#                    graphRun         ^run-[0-9a-f]{64}$                   -> --graph-run
#                    manifestPrefix   ^[A-Za-z0-9][A-Za-z0-9._=/-]{0,1000}/$, no "..", no "//"
#                                                                          -> --manifest-prefix
#                  stages             optional array, 1..2 distinct of neptune | s3vectors
#                                     (default neptune,s3vectors; dynamodb is refused because
#                                     LoaderMain has no DynamoDB manifest loader) -> --stages
#                  neptuneConfirmPolls    optional integer 1..1000      -> --neptune-confirm-polls
#                  neptunePollIntervalMs  optional integer 1..600000    -> --neptune-poll-interval-ms
#                The bounds are LoaderMain's (LoaderArgs); a mismatch fails here, before a cluster.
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

  # Applications requested at CreateCluster. The emr-spark-8.1.0 Release Guide page
  # (emr/latest/ReleaseGuide/emr-spark810-release.html) lists its applications as
  # AmazonCloudWatchAgent, Delta, Hudi, Iceberg, JupyterEnterpriseGateway, Livy and Spark: NO
  # "Hadoop" application. The same page lists Hadoop in its default-Java table and a core-site
  # classification that restarts HDFS, YARN and the MapReduce-HistoryServer, so Hadoop (HDFS,
  # YARN, MapReduce) is INFERRED to be installed as the base of every emr-spark cluster rather than
  # requested. Requesting "Hadoop" for an emr-spark label is therefore NOT done: an application
  # the release does not list may be rejected by CreateCluster (UNVERIFIED either way).
  # UNVERIFIED, for the human before enabling EMR, with read-only calls:
  #   aws emr describe-release-label --release-label emr-spark-8.1.0   (Applications list)
  # and that a hadoop-kind JAR step (MapReduce) runs on such a cluster (first bounded run).
  # Classic emr-X.Y.Z labels (refused by the root variable) keep Hadoop + Spark.
  emr_applications = startswith(coalesce(var.release_label, "-"), "emr-spark-") ? [{ Name = "Spark" }] : [{ Name = "Hadoop" }, { Name = "Spark" }]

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

  # Loader stages the input may ask for (modules/storage LoaderMain.scala, LoaderStage). dynamodb
  # is deliberately NOT accepted: LoaderMain refuses it ("no DynamoDB manifest loader"), so a run
  # asking for it would fail only after the cluster has run. Add it here once that loader exists.
  loader_allowed_stages = ["neptune", "s3vectors"]
  # Used when the input gives no loader.stages.
  loader_default_stages = ["neptune", "s3vectors"]

  # The loader container's command: LoaderMain's arguments as SEPARATE array elements (ECS passes
  # them to the image's entry point as argv; no shell parses them), built only from values that
  # ValidateInput has already checked:
  #   (--graph-run <graphRun> | --manifest-prefix <manifestPrefix>) --stages <a,b>
  #   [--neptune-confirm-polls <n>] [--neptune-poll-interval-ms <ms>]
  loader_command = <<-EOT
    (
      $l := $states.input.loader;
      $src := $exists($l.graphRun) ? ['--graph-run', $l.graphRun] : ['--manifest-prefix', $l.manifestPrefix];
      $st := $lookup($l, 'stages');
      $stages := $exists($st) ? $join($st, ',') : '${join(",", local.loader_default_stages)}';
      $polls := $exists($l.neptuneConfirmPolls) ? ['--neptune-confirm-polls', $string($l.neptuneConfirmPolls)] : [];
      $interval := $exists($l.neptunePollIntervalMs) ? ['--neptune-poll-interval-ms', $string($l.neptunePollIntervalMs)] : [];
      $append($append($append($src, ['--stages', $stages]), $polls), $interval)
    )
  EOT

  # Prefix every accepted loader task definition ARN must start with (followed by a revision).
  loader_task_def_prefix = "arn:${var.partition}:ecs:${var.region}:${var.account_id}:task-definition/${var.loader_task_family}:"

  # JSONata (Step Functions JSONata 2.0.6). Types are checked explicitly with $type().
  # Singleton arrays: a PATH such as $inp.steps yields a sequence, and JSONata unwraps a
  # one-element sequence to its only item, so $type($inp.steps) would be 'object' for a one-step
  # run and a valid input would be refused. Every array field (steps, a step's args,
  # loader.stages) is therefore read with $lookup(<object>, '<field>'), which returns the
  # field's value itself rather than a path sequence, so a one-element array stays an array,
  # while a single object passed as "steps" is still rejected here instead of failing later in
  # the JSONPath Map (States.Runtime, which no Catch handles). UNVERIFIED: no JSONata was
  # executed this session; that $lookup keeps a one-element array must be confirmed by the
  # human's read-only `aws stepfunctions test-state` on ValidateInput with a one-step input and
  # a one-stage loader (both should take the CreateCluster branch). If it does not hold, those
  # inputs are refused here (fail closed, no cluster is created).
  input_rule = <<-EOT
    (
      $inp := $states.input;
      $isStr := function($v) { $type($v) = 'string' };
      $isInt := function($v) { $type($v) = 'number' and $v = $floor($v) };
      $loaderPrefix := '${local.loader_task_def_prefix}';
      $allowedStages := ${jsonencode(local.loader_allowed_stages)};
      $steps := $lookup($inp, 'steps');
      $isStr($inp.runId) and $contains($inp.runId, /^[a-z0-9][a-z0-9-]{0,79}$/)
      and $isStr($inp.codeVersion) and $contains($inp.codeVersion, /^[0-9a-f]{40}$/)
      and $type($steps) = 'array'
      and $count($steps) >= 1 and $count($steps) <= 10
      and $count($filter($steps, function($s) {
        (
          $args := $type($s) = 'object' ? $lookup($s, 'args');
          $not(
            $type($s) = 'object'
            and $isStr($s.name) and $contains($s.name, /^[A-Za-z0-9 ._-]{1,100}$/)
            and ($s.kind = 'spark' or $s.kind = 'hadoop')
            and $isStr($s.job) and $contains($s.job, /^[a-z0-9][a-z0-9-]{0,40}$/)
            and (
              $not($exists($args))
              or ($type($args) = 'array' and $count($filter($args, function($a) { $not($isStr($a)) })) = 0)
            )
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
              and (
                (
                  $isStr($inp.loader.graphRun) and $contains($inp.loader.graphRun, /^run-[0-9a-f]{64}$/)
                  and $not($exists($inp.loader.manifestPrefix))
                )
                or (
                  $isStr($inp.loader.manifestPrefix)
                  and $contains($inp.loader.manifestPrefix, /^[A-Za-z0-9][A-Za-z0-9._=\/-]{0,1000}\/$/)
                  and $not($contains($inp.loader.manifestPrefix, '..'))
                  and $not($contains($inp.loader.manifestPrefix, '//'))
                  and $not($exists($inp.loader.graphRun))
                )
              )
              and (
                $stagesIn := $lookup($lookup($inp, 'loader'), 'stages');
                $not($exists($stagesIn))
                or (
                  $type($stagesIn) = 'array'
                  and $count($stagesIn) >= 1 and $count($stagesIn) <= ${length(local.loader_allowed_stages)}
                  and $count($filter($stagesIn, function($g) { $not($g in $allowedStages) })) = 0
                  and $count($distinct($stagesIn)) = $count($stagesIn)
                )
              )
              and (
                $not($exists($inp.loader.neptuneConfirmPolls))
                or ($isInt($inp.loader.neptuneConfirmPolls) and $inp.loader.neptuneConfirmPolls >= 1 and $inp.loader.neptuneConfirmPolls <= 1000)
              )
              and (
                $not($exists($inp.loader.neptunePollIntervalMs))
                or ($isInt($inp.loader.neptunePollIntervalMs) and $inp.loader.neptunePollIntervalMs >= 1 and $inp.loader.neptunePollIntervalMs <= 600000)
              )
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
          Applications          = local.emr_applications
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
      # JSONata state (the loader command is a variable-length argument list). The cluster is
      # already terminated here, so no Catch path needs the input; failures go to PipelineFailed.
      LoadStores = {
        Type           = "Task"
        QueryLanguage  = "JSONata"
        Resource       = "arn:${var.partition}:states:::ecs:runTask.sync"
        TimeoutSeconds = var.loader_timeout_seconds
        Arguments = {
          Cluster = var.ecs_cluster_arn
          # The exact revision validated in ValidateInput (never "latest ACTIVE").
          TaskDefinition = "{% $states.input.loader.taskDefinitionArn %}"
          LaunchType     = "FARGATE"
          NetworkConfiguration = {
            AwsvpcConfiguration = {
              Subnets        = var.subnet_ids
              SecurityGroups = [var.security_group_ids.loader]
              AssignPublicIp = "DISABLED"
            }
          }
          # Command replaces the image's CMD and is passed to its ENTRYPOINT as argv (exec form,
          # no shell). The run ID stays an environment variable (LoaderMain.PipelineRunEnvVar).
          Overrides = {
            ContainerOverrides = [{
              Name        = "loader"
              Command     = "{% ${trimspace(local.loader_command)} %}"
              Environment = [{ Name = "SCHOLARCHAIN_RUN_ID", Value = "{% $states.input.runId %}" }]
            }]
          }
        }
        Output = "{% $states.input %}"
        Next   = "Succeeded"
        Catch  = [{ ErrorEquals = ["States.ALL"], Next = "PipelineFailed" }]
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
    # Repeats the root allowlist where the cluster is defined (the root variable is the gate).
    precondition {
      condition     = contains(["emr-spark-8.1.0"], coalesce(var.release_label, "-"))
      error_message = "The pipeline runs Spark 4.1 / Scala 2.13 jobs: release_label must be emr-spark-8.1.0 (EMR 7.x ships Scala 2.12 / Spark 3.5)."
    }
  }
}
