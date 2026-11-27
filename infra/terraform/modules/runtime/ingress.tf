# Optional internet-facing HTTPS load balancer (ingress_enabled). NETWORK EXPOSURE: security
# change, human approval required. HTTPS only (TLS 1.2+ policy), no HTTP listener, invalid
# headers dropped, access logs to the log bucket, deletion protection unless cleanup_mode.

locals {
  # Refused before any forward rule (see aws_lb_listener_rule.deny_graph). "/v1/graph" itself is
  # listed because "/v1/graph/*" does not match the bare prefix.
  graph_block_paths    = ["/v1/graph", "/v1/graph/*"]
  graph_block_priority = 10
  forward_priority     = 100
}

resource "aws_lb" "this" {
  count                      = var.ingress_enabled ? 1 : 0
  name                       = substr("${var.name_prefix}-ingress", 0, 32)
  load_balancer_type         = "application"
  internal                   = false
  subnets                    = var.public_subnet_ids
  security_groups            = [var.security_group_ids.alb]
  drop_invalid_header_fields = true
  enable_deletion_protection = !var.cleanup_mode

  access_logs {
    bucket  = var.log_bucket_name
    prefix  = "alb"
    enabled = true
  }
}

resource "aws_lb_target_group" "this" {
  for_each    = local.ingress_services
  name        = substr("${var.name_prefix}-${each.key}", 0, 32)
  port        = each.value.port
  protocol    = "HTTP"
  target_type = "ip"
  vpc_id      = var.vpc_id

  # Readiness: GET /readyz must answer exactly 200. /readyz answers 503 until production adapters
  # exist, so the target is unhealthy until then; that is intended and is NOT masked by widening
  # the matcher (see the header of main.tf for what ECS and the scripts do about it).
  health_check {
    path                = local.readiness_path
    matcher             = "200"
    protocol            = "HTTP"
    port                = "traffic-port"
    healthy_threshold   = 2
    unhealthy_threshold = 3
    interval            = 30
    timeout             = 5
  }
}

resource "aws_lb_listener" "https" {
  count             = var.ingress_enabled ? 1 : 0
  load_balancer_arn = aws_lb.this[0].arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"
  certificate_arn   = var.ingress_certificate_arn

  default_action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      message_body = "not found"
      status_code  = "404"
    }
  }
}

# Graph API refused at the load balancer. The /v1/graph/* routes (GET /v1/graph/nodes/{nodeId}
# and .../neighbors, modules/services Application.scala) are not served through the ALB until the
# service-side switch exists and the human lifts this rule (Phase 11b N1: GraphService can serve
# stale data). Priority 10 is evaluated BEFORE the /* forward rules (100+): lower number first.
#
# 404, not 403: it is the same answer the listener default gives for any unrouted path ("not
# found"), so the ALB does not disclose that the route exists, and a 403 would read as an
# authorization failure that a different token could fix. No token unlocks this path.
#
# Limits. ALB docs (elasticloadbalancing/latest/application/rule-condition-types.html, Path
# conditions): a path pattern is case-sensitive, and "rule evaluation is performed only after URI
# normalization occurs", while the request is forwarded unaltered. So "/V1/graph/..." does not
# match and is forwarded (whether the service then answers 404 is the service's behavior,
# UNVERIFIED here). What that normalization covers (percent-encoding, "//", "/./") is not stated
# in the docs read: UNVERIFIED. Percent-encoded variants such as "/v1/gr%61ph/nodes/x" are
# LIKELY NOT matched by this rule (INFERRED: the docs do not say the normalization decodes
# percent-encoding) and would be forwarded; whether the service then decodes and serves them is
# the service's behavior.
#
# There is NO service-side switch yet: the switch that disables /v1/graph/* inside query-api
# (service-engineer, step 5) is pending ratification and does not exist at this commit. Until it
# exists, this ALB rule is the ONLY control in front of the graph API, and the variants above
# bypass it. It becomes defense in depth once the service-side switch lands.
resource "aws_lb_listener_rule" "deny_graph" {
  count        = var.ingress_enabled ? 1 : 0
  listener_arn = aws_lb_listener.https[0].arn
  priority     = local.graph_block_priority

  action {
    type = "fixed-response"
    fixed_response {
      content_type = "text/plain"
      message_body = "not found"
      status_code  = "404"
    }
  }

  condition {
    path_pattern {
      values = local.graph_block_paths
    }
  }
}

# One forward-everything rule. The root variable ecs_services allows exactly ONE service
# (query-api), so the /* rule is never shadowed by another; the precondition below repeats the
# check where the rule is built.
#
# Connection handling (Phase 10 asked for "a buffering load balancer with connection limits";
# NOT changed in this round): an ALB terminates TLS and HTTP and forwards complete requests to
# the target, so slow clients do not hold the JDK HttpServer's threads during header transfer
# (INFERRED from ALB being a layer-7 proxy; not measured). The ALB has no per-target or
# per-client connection limit setting here; the only limits are the service's own
# maxConnections and admission control. drop_invalid_header_fields is on; idle timeout and
# desync mitigation are provider defaults.
resource "aws_lb_listener_rule" "this" {
  for_each     = local.ingress_services
  listener_arn = aws_lb_listener.https[0].arn
  priority     = local.forward_priority + index(sort(keys(local.ingress_services)), each.key)

  action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.this[each.key].arn
  }

  condition {
    path_pattern {
      values = ["/*"]
    }
  }

  lifecycle {
    precondition {
      condition     = length(local.ingress_services) <= 1
      error_message = "Only one ingress service is supported: every listener rule matches /*, so only the lowest priority would be reachable."
    }
    precondition {
      condition     = local.graph_block_priority < local.forward_priority
      error_message = "The /v1/graph refusal rule must have a lower priority number (evaluated first) than the /* forward rule."
    }
  }
}
