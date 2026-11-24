# Optional internet-facing HTTPS load balancer (ingress_enabled). NETWORK EXPOSURE: security
# change, human approval required. HTTPS only (TLS 1.2+ policy), no HTTP listener, invalid
# headers dropped, access logs to the log bucket, deletion protection unless cleanup_mode.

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
  priority     = 100 + index(sort(keys(local.ingress_services)), each.key)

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
  }
}
