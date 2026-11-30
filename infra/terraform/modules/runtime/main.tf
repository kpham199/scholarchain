# Runtime compute: ECR repositories, the ECS cluster, Fargate task definitions and services,
# Cloud Map service discovery and the optional HTTPS load balancer.
#
# Images are addressed by Git SHA (image_tag). Repositories are IMMUTABLE (a SHA tag can never
# be repointed) and scan on push. Task definitions and services exist only when image_tag is set,
# so an empty repository is never referenced. The only service is query-api (Phase 10 layout).
# Its task count is bounded by the root variables query_api_min_capacity / query_api_max_capacity
# (both 1 by default and in dev): jobs, query records and idempotency records live in memory per
# process, so a second replica would split them.
#
# Health probes (paths fixed by modules/services Application.scala):
#   readiness  GET /readyz   load balancer target group health check (only with ingress_enabled)
#   liveness   GET /healthz  ECS container health check (always, for every service with a port)
#
# /readyz returns 200 only when its three checks (auth, queryEngine, graphStore; modules/services
# Application.scala) pass, and 503 otherwise. The production adapters exist in code, but /readyz
# has not yet run on dev. A 503 is handled deliberately, not accommodated:
#   - ingress off (dev default): nothing probes /readyz. The task runs, the container health
#     check (/healthz) keeps it HEALTHY, and the deployment completes.
#   - ingress on: the target stays unhealthy (matcher is exactly 200; 503 is NOT accepted).
#     After health_check_grace_period_seconds ECS stops the task as unhealthy and starts a
#     replacement; after repeated failures the deployment circuit breaker marks the deployment
#     FAILED and rolls back to the last COMPLETED deployment, if any. Terraform does not wait
#     for that (wait_for_steady_state = false), so apply succeeds and deploy.sh verify reports
#     the failure. The root check block query_api_not_ready_behind_alb warns at plan time.
#   No switch widens the matcher or skips the ELB health check: a not-ready service is not
#   put behind the public load balancer.

terraform {
  required_providers {
    aws = { source = "hashicorp/aws" }
  }
}

locals {
  deploy   = var.image_tag != null
  services = local.deploy ? var.services : {}

  role_sg = {
    runtime = var.security_group_ids.runtime
  }

  ingress_services = { for k, s in local.services : k => s if var.ingress_enabled && s.ingress && s.port != null }
  discovered       = { for k, s in local.services : k => s if s.port != null }

  env_list = [for k in sort(keys(var.environment)) : { name = k, value = var.environment[k] }]

  readiness_path = "/readyz"
  liveness_path  = "/healthz"

  # Seconds ECS ignores failing load balancer health checks after a task starts (JVM start plus
  # healthy_threshold x interval of the target group). Only set when a load balancer is attached.
  health_check_grace_period_seconds = 120
}

# --- ECR -------------------------------------------------------------------------------------

resource "aws_ecr_repository" "this" {
  for_each             = toset(var.image_names)
  name                 = "${var.name_prefix}/${each.key}"
  image_tag_mutability = "IMMUTABLE"
  force_delete         = var.cleanup_mode

  image_scanning_configuration {
    scan_on_push = true
  }

  encryption_configuration {
    encryption_type = "AES256"
  }
}

resource "aws_ecr_lifecycle_policy" "this" {
  for_each   = aws_ecr_repository.this
  repository = each.value.name
  policy = jsonencode({
    rules = [
      {
        rulePriority = 1
        description  = "Expire untagged images after 7 days"
        selection    = { tagStatus = "untagged", countType = "sinceImagePushed", countUnit = "days", countNumber = 7 }
        action       = { type = "expire" }
      },
      {
        rulePriority = 2
        description  = "Keep the newest ${var.images_to_keep} images (rollback window)"
        selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = var.images_to_keep }
        action       = { type = "expire" }
      },
    ]
  })
}

# --- cluster and logs ------------------------------------------------------------------------

# Container Insights performance log group, created by Terraform BEFORE the cluster so it gets
# retention and the ops key instead of an AWS-created group without either. Name from
# https://docs.aws.amazon.com/AmazonCloudWatch/latest/monitoring/Container-Insights-reference-performance-logs-ECS.html
# (/aws/ecs/containerinsights/<cluster>/performance). That ECS writes into a pre-created,
# KMS-encrypted group is INFERRED (not stated in the docs read); the human should confirm after
# the first apply that no second group appeared.
resource "aws_cloudwatch_log_group" "container_insights" {
  name              = "/aws/ecs/containerinsights/${var.cluster_name}/performance"
  retention_in_days = var.log_retention_days
  kms_key_id        = var.ops_key_arn
}

resource "aws_ecs_cluster" "this" {
  name = var.cluster_name

  setting {
    name  = "containerInsights"
    value = "enabled"
  }

  depends_on = [aws_cloudwatch_log_group.container_insights]
}

resource "aws_ecs_cluster_capacity_providers" "this" {
  cluster_name       = aws_ecs_cluster.this.name
  capacity_providers = ["FARGATE", "FARGATE_SPOT"]

  default_capacity_provider_strategy {
    capacity_provider = "FARGATE"
    weight            = 1
  }
}

resource "aws_cloudwatch_log_group" "this" {
  for_each          = toset(var.image_names)
  name              = var.log_group_names[each.key]
  retention_in_days = var.log_retention_days
  kms_key_id        = var.ops_key_arn
}

# --- task definitions ------------------------------------------------------------------------

locals {
  task_specs = merge(
    { for k, s in local.services : k => { cpu = s.cpu, memory = s.memory, port = s.port, role = s.role } },
    local.deploy ? { loader = { cpu = var.loader_cpu, memory = var.loader_memory, port = null, role = "loader" } } : {}
  )

  # Container liveness check (GET /healthz) for every container that listens on a port (the
  # one-off loader has none). The probe uses ONLY bash built-ins (/dev/tcp redirection, printf,
  # read, [[ ]]): no curl or wget, because the base image (eclipse-temurin:17.0.21_9-jre,
  # project/Dependencies.scala) is not verified to ship either. ASSUMPTIONS (UNVERIFIED, no
  # image was pulled or built): /bin/bash exists in the image and is built with /dev/tcp
  # support. INFERRED: the services image is built by sbt-native-packager (JavaAppPackaging +
  # DockerPlugin, no AshScriptPlugin), whose start script is itself a bash script, and the
  # Ubuntu-based temurin images ship Debian's bash, which has /dev/tcp. The JDK HttpServer
  # always answers with an "HTTP/1.1 <code>" status line. Exec form ("CMD"), not CMD-SHELL:
  # /bin/sh on Ubuntu is dash, which has no /dev/tcp.
  container_health_checks = {
    for k, s in local.task_specs : k => {
      command = [
        "CMD", "/bin/bash", "-c",
        "exec 3<>/dev/tcp/127.0.0.1/${s.port} && printf 'GET ${local.liveness_path} HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3 && IFS= read -r -t 4 line <&3 && [[ $line == 'HTTP/1.'?' 200'* ]]",
      ]
      interval    = 30
      timeout     = 5
      retries     = 3
      startPeriod = 60
    } if s.port != null
  }

  # Container environment per task: the shared settings, the service name, the code version, the
  # listen port (containers with a port) and the settings of the task's role only.
  # SCHOLARCHAIN_CODE_VERSION is image_tag, which the root variable validates as a full
  # 40-character lowercase commit SHA (the images are tagged with the commit they were built
  # from), so it always satisfies the services' [0-9a-f]{7,40} rule.
  task_environment = {
    for k, s in local.task_specs : k => concat(
      local.env_list,
      [
        { name = "SCHOLARCHAIN_SERVICE_NAME", value = k },
        { name = "SCHOLARCHAIN_CODE_VERSION", value = var.image_tag },
      ],
      # ServiceSettings reads its listen port from SCHOLARCHAIN_SERVICES_PORT (default 8080);
      # set it explicitly so the container, port mapping and probes cannot drift apart.
      s.port == null ? [] : [{ name = "SCHOLARCHAIN_SERVICES_PORT", value = tostring(s.port) }],
      [for name in sort(keys(lookup(var.role_environment, s.role, {}))) : { name = name, value = var.role_environment[s.role][name] }],
    )
  }

  # Container "secrets" per task: ARNs only (full secret string, AWSCURRENT), resolved by ECS at
  # task start with the execution role. Selected by task role: query-api VOYAGE_API_KEY,
  # ANTHROPIC_API_KEY and SCHOLARCHAIN_API_TOKEN; loader VOYAGE_API_KEY only.
  container_secrets = {
    for k, s in local.task_specs : k => [
      for name in sort(keys(lookup(var.container_secrets, s.role, {}))) :
      { name = name, valueFrom = var.container_secrets[s.role][name] }
    ]
  }
}

resource "aws_ecs_task_definition" "this" {
  for_each = local.task_specs

  lifecycle {
    # Defense in depth for the root variable validations: never render a secret without an ARN.
    precondition {
      condition     = alltrue([for s in local.container_secrets[each.key] : s.valueFrom != null])
      error_message = "A container secret has no Secrets Manager ARN; set voyage_api_key_secret_arn, anthropic_api_key_secret_arn and api_token_secret_arn whenever image_tag is set."
    }
  }

  family                   = var.task_families[each.key]
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = tostring(each.value.cpu)
  memory                   = tostring(each.value.memory)
  execution_role_arn       = var.execution_role_arn
  task_role_arn            = var.task_role_arns[each.value.role]

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "X86_64"
  }

  volume {
    name = "tmp"
  }

  container_definitions = jsonencode([
    merge(
      {
        name                   = each.key
        image                  = "${aws_ecr_repository.this[each.key].repository_url}:${var.image_tag}"
        essential              = true
        readonlyRootFilesystem = true
        environment            = local.task_environment[each.key]
        secrets                = local.container_secrets[each.key]
        mountPoints            = [{ sourceVolume = "tmp", containerPath = "/tmp", readOnly = false }]
        portMappings           = each.value.port == null ? [] : [{ containerPort = each.value.port, protocol = "tcp" }]
        logConfiguration = {
          logDriver = "awslogs"
          options = {
            awslogs-group         = aws_cloudwatch_log_group.this[each.key].name
            awslogs-region        = var.region
            awslogs-stream-prefix = each.key
          }
        }
      },
      # Zero or one entry: healthCheck is added only to containers that listen on a port.
      { for k, hc in local.container_health_checks : "healthCheck" => hc if k == each.key },
    )
  ])
}

# --- service discovery -----------------------------------------------------------------------

resource "aws_service_discovery_private_dns_namespace" "this" {
  name        = "${var.name_prefix}.internal"
  description = "Internal service discovery for ${var.name_prefix}"
  vpc         = var.vpc_id
}

resource "aws_service_discovery_service" "this" {
  for_each = local.discovered
  name     = each.key

  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.this.id
    routing_policy = "MULTIVALUE"
    dns_records {
      type = "A"
      ttl  = 10
    }
  }

  # ECS reports task health to Cloud Map (the failure threshold is fixed at 1 by AWS).
  health_check_custom_config {}

  # The AWS provider reads the empty health_check_custom_config block back as absent, so every
  # later plan wants a replacement (provider drift, seen 2026-11-30). Ignore it to avoid that.
  lifecycle {
    ignore_changes = [health_check_custom_config]
  }
}

# --- services --------------------------------------------------------------------------------

resource "aws_ecs_service" "this" {
  for_each = local.services

  name                   = each.key
  cluster                = aws_ecs_cluster.this.id
  task_definition        = aws_ecs_task_definition.this[each.key].arn
  desired_count          = each.value.desired_count
  propagate_tags         = "SERVICE"
  enable_execute_command = false

  capacity_provider_strategy {
    capacity_provider = each.value.use_spot ? "FARGATE_SPOT" : "FARGATE"
    weight            = 1
  }

  network_configuration {
    subnets          = var.app_subnet_ids
    security_groups  = [local.role_sg[each.value.role]]
    assign_public_ip = false
  }

  # No overlap DURING a deployment: old tasks are stopped before new ones start (minimum 0 %,
  # maximum 100 %), so an old and a new task never hold separate in-memory job and idempotency
  # state at the same time. Cost of this choice: a short outage on every deployment (no rolling
  # overlap). This does not cover query_api_max_capacity > 1, where several tasks of the same
  # revision run side by side and split that state.
  deployment_minimum_healthy_percent = 0
  deployment_maximum_percent         = 100

  # A deployment whose tasks never become healthy (container /healthz, and the target group
  # /readyz when ingress is on) is marked FAILED and rolled back to the last COMPLETED
  # deployment. With ingress on, that is the EXPECTED outcome whenever /readyz returns 503 (see
  # the header of this file).
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  # Only meaningful with a load balancer; null otherwise (the provider documents it as valid
  # only for services that use load balancers).
  health_check_grace_period_seconds = contains(keys(local.ingress_services), each.key) ? local.health_check_grace_period_seconds : null

  # Deliberately false: apply returns once ECS accepted the service and never blocks on (or
  # fails because of) task health. Health is judged after apply by scripts/deploy/deploy.sh
  # verify, which reports a not-ready service explicitly.
  wait_for_steady_state = false

  dynamic "service_registries" {
    for_each = contains(keys(local.discovered), each.key) ? [1] : []
    content {
      registry_arn = aws_service_discovery_service.this[each.key].arn
    }
  }

  dynamic "load_balancer" {
    for_each = contains(keys(local.ingress_services), each.key) ? [1] : []
    content {
      target_group_arn = aws_lb_target_group.this[each.key].arn
      container_name   = each.key
      container_port   = each.value.port
    }
  }

  # Application Auto Scaling owns the running count after creation: desired_count is used only
  # when the service is created, and later tfvars edits of it are IGNORED. The lever for the
  # running count is the scalable target below: [query_api_min_capacity, query_api_max_capacity]
  # while the service is on, [0, 0] while it is off (the root variables validate min >= 1,
  # because request-count target tracking cannot scale out from 0 tasks).
  lifecycle {
    ignore_changes = [desired_count]
  }

  # The target group is associated with the load balancer only through the listener rule, and
  # CreateService fails ("target group ... does not have an associated load balancer") if the
  # rule does not exist yet. Both resources are count/for_each and empty when ingress is off;
  # a depends_on on an empty resource is valid and orders nothing.
  # deny_graph is listed so that /v1/graph is refused before the service can receive traffic.
  depends_on = [aws_lb_listener.https, aws_lb_listener_rule.deny_graph, aws_lb_listener_rule.this]
}

# EXPENSIVE SCALE CHANGE: the bounds are the root variables query_api_min_capacity and
# query_api_max_capacity (human approval for every edit). A service that is on (ecs_services
# max_count 1) is held inside [min, max]; a service that is off (max_count 0) is held at [0, 0].
resource "aws_appautoscaling_target" "this" {
  for_each           = local.services
  service_namespace  = "ecs"
  scalable_dimension = "ecs:service:DesiredCount"
  resource_id        = "service/${aws_ecs_cluster.this.name}/${aws_ecs_service.this[each.key].name}"
  min_capacity       = each.value.max_count > 0 ? var.query_api_min_capacity : 0
  max_capacity       = each.value.max_count > 0 ? var.query_api_max_capacity : 0
}

# Request-count target tracking (replaces the earlier CPU policy). The metric is the load
# balancer's RequestCountPerTarget for this service's target group, so the policy exists ONLY for
# a service that is on and behind the load balancer (local.ingress_services is empty while
# ingress_enabled is false). With ingress off there is no policy at all: the scalable target alone
# holds the count at query_api_min_capacity, and the root check
# query_api_autoscaling_without_ingress warns when max > min would then be unused. That was chosen
# over a validation failure so that dev (ingress off) stays plannable.
#
# resource_label: "<ALB arn_suffix>/<target group arn_suffix>", i.e.
# app/<lb-name>/<lb-id>/targetgroup/<tg-name>/<tg-id> (Application Auto Scaling
# PredefinedMetricSpecification; from memory of the API reference, INFERRED: the docs could not
# be fetched this session).
#
# Cooldowns: scale-out 60 s, scale-in 120 s (short, human decision D2, 2026-11-28). Target
# tracking also has its own alarm windows (INFERRED from memory: about 3 one-minute datapoints
# to scale out and 15 to scale in), so a scale-in still follows roughly 15-17 minutes after the
# load drops; the alarm window, not the cooldown, dominates.
# A scale-in stops a task and loses its in-memory jobs, query records and idempotency records.
resource "aws_appautoscaling_policy" "requests" {
  for_each           = { for k, s in local.ingress_services : k => s if s.max_count > 0 }
  name               = "${each.key}-alb-requests"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = aws_appautoscaling_target.this[each.key].service_namespace
  scalable_dimension = aws_appautoscaling_target.this[each.key].scalable_dimension
  resource_id        = aws_appautoscaling_target.this[each.key].resource_id

  target_tracking_scaling_policy_configuration {
    target_value       = var.query_api_requests_per_target
    scale_in_cooldown  = 120
    scale_out_cooldown = 60
    predefined_metric_specification {
      predefined_metric_type = "ALBRequestCountPerTarget"
      resource_label         = "${aws_lb.this[0].arn_suffix}/${aws_lb_target_group.this[each.key].arn_suffix}"
    }
  }

  # The target group must be attached to the load balancer (through the forward rule) before
  # the metric has data; ordering only.
  depends_on = [aws_lb_listener_rule.this]
}
