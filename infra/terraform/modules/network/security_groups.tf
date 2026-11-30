# Security groups by service role. Rules are separate resources so that rules EMR adds to its
# managed groups are not fought over by Terraform.

resource "aws_security_group" "alb" {
  name        = "${var.name_prefix}-alb"
  description = "Internet-facing ALB: HTTPS from approved client CIDRs only"
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name_prefix}-alb" }
}

resource "aws_security_group" "runtime" {
  name        = "${var.name_prefix}-runtime"
  description = "Runtime ECS services (query API)"
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name_prefix}-runtime" }
}

resource "aws_security_group" "loader" {
  name        = "${var.name_prefix}-loader"
  description = "One-off store loader task. No inbound traffic."
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name_prefix}-loader" }
}

resource "aws_security_group" "neptune" {
  name        = "${var.name_prefix}-neptune"
  description = "Neptune cluster: port ${var.neptune_port} from runtime and loader only"
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name_prefix}-neptune" }
}

resource "aws_security_group" "endpoints" {
  name        = "${var.name_prefix}-endpoints"
  description = "Interface VPC endpoints: HTTPS from workload security groups"
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name_prefix}-endpoints" }
}

# EMR-managed security groups. EMR adds and maintains their rules itself (outside Terraform).
resource "aws_security_group" "emr_primary" {
  name                   = "${var.name_prefix}-emr-primary"
  description            = "EMR managed: primary node"
  vpc_id                 = aws_vpc.this.id
  revoke_rules_on_delete = true
  tags                   = merge(local.emr_tag, { Name = "${var.name_prefix}-emr-primary" })
}

resource "aws_security_group" "emr_core" {
  name                   = "${var.name_prefix}-emr-core"
  description            = "EMR managed: core and task nodes"
  vpc_id                 = aws_vpc.this.id
  revoke_rules_on_delete = true
  tags                   = merge(local.emr_tag, { Name = "${var.name_prefix}-emr-core" })
}

resource "aws_security_group" "emr_service" {
  name                   = "${var.name_prefix}-emr-service"
  description            = "EMR managed: service access (private subnet clusters)"
  vpc_id                 = aws_vpc.this.id
  revoke_rules_on_delete = true
  tags                   = merge(local.emr_tag, { Name = "${var.name_prefix}-emr-service" })
}

locals {
  workload_sgs = {
    runtime = aws_security_group.runtime.id
    loader  = aws_security_group.loader.id
  }
  endpoint_clients = merge(local.workload_sgs, {
    emr_primary = aws_security_group.emr_primary.id
    emr_core    = aws_security_group.emr_core.id
  })
}

# --- ALB -------------------------------------------------------------------------------------

# Exactly one rule: HTTPS from the single approved client CIDR (root variable
# ingress_allowed_cidr, validated as one IPv4 CIDR, never 0.0.0.0/0).
resource "aws_vpc_security_group_ingress_rule" "alb_https" {
  count             = var.ingress_enabled ? 1 : 0
  security_group_id = aws_security_group.alb.id
  description       = "HTTPS from the approved client CIDR"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  cidr_ipv4         = var.ingress_allowed_cidr

  lifecycle {
    precondition {
      condition     = var.ingress_allowed_cidr != null
      error_message = "ingress_enabled needs ingress_allowed_cidr."
    }
  }
}

resource "aws_vpc_security_group_egress_rule" "alb_to_runtime" {
  for_each                     = var.ingress_enabled ? toset([for p in var.runtime_ingress_ports : tostring(p)]) : toset([])
  security_group_id            = aws_security_group.alb.id
  description                  = "ALB to runtime targets"
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.value)
  to_port                      = tonumber(each.value)
  referenced_security_group_id = aws_security_group.runtime.id
}

resource "aws_vpc_security_group_ingress_rule" "runtime_from_alb" {
  for_each                     = var.ingress_enabled ? toset([for p in var.runtime_ingress_ports : tostring(p)]) : toset([])
  security_group_id            = aws_security_group.runtime.id
  description                  = "From the ALB"
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.value)
  to_port                      = tonumber(each.value)
  referenced_security_group_id = aws_security_group.alb.id
}

# Runtime to runtime (internal service discovery calls between services of the runtime role).
resource "aws_vpc_security_group_ingress_rule" "runtime_internal" {
  for_each                     = toset([for p in var.runtime_internal_ports : tostring(p)])
  security_group_id            = aws_security_group.runtime.id
  description                  = "Internal calls between runtime services"
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.value)
  to_port                      = tonumber(each.value)
  referenced_security_group_id = aws_security_group.runtime.id
}

# --- workloads: HTTPS egress (AWS APIs and third-party model APIs) and Neptune access --------

# NETWORK EXPOSURE: this rule is not limited to AWS. Security groups cannot filter by host name,
# so 443 to 0.0.0.0/0 (through the NAT gateway) also carries the third-party model API calls:
# Voyage AI (embeddings; query-api and loader) and Anthropic (generation; query-api), with the
# API keys injected from Secrets Manager. The application allowlists the hosts (Config.scala:
# api.voyageai.com, api.anthropic.com), but the network does not. Restricting egress by domain
# would need a filtering proxy or AWS Network Firewall (not built; a human decision).
resource "aws_vpc_security_group_egress_rule" "workload_https" {
  for_each          = local.workload_sgs
  security_group_id = each.value
  description       = "HTTPS via NAT or endpoints: AWS APIs and third-party model APIs (Voyage AI, Anthropic)"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  cidr_ipv4         = "0.0.0.0/0"
}

resource "aws_vpc_security_group_egress_rule" "runtime_internal" {
  for_each                     = toset([for p in var.runtime_internal_ports : tostring(p)])
  security_group_id            = aws_security_group.runtime.id
  description                  = "Internal calls to other runtime services"
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.value)
  to_port                      = tonumber(each.value)
  referenced_security_group_id = aws_security_group.runtime.id
}

resource "aws_vpc_security_group_egress_rule" "workload_to_neptune" {
  for_each                     = local.workload_sgs
  security_group_id            = each.value
  description                  = "Neptune"
  ip_protocol                  = "tcp"
  from_port                    = var.neptune_port
  to_port                      = var.neptune_port
  referenced_security_group_id = aws_security_group.neptune.id
}

resource "aws_vpc_security_group_ingress_rule" "neptune_from_workloads" {
  for_each                     = local.workload_sgs
  security_group_id            = aws_security_group.neptune.id
  description                  = "From ${each.key}"
  ip_protocol                  = "tcp"
  from_port                    = var.neptune_port
  to_port                      = var.neptune_port
  referenced_security_group_id = each.value
}

# Neptune bulk loader reads staged files from S3 through the gateway endpoint. Without any
# egress rule the Neptune ENI cannot reach S3 ("Unable to connect to s3 endpoint").
resource "aws_vpc_security_group_egress_rule" "neptune_to_s3" {
  security_group_id = aws_security_group.neptune.id
  description       = "Neptune bulk loader reads staged files from S3 (gateway endpoint prefix list)"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  prefix_list_id    = aws_vpc_endpoint.gateway["s3"].prefix_list_id
}

resource "aws_vpc_security_group_ingress_rule" "endpoints_from_clients" {
  for_each                     = local.endpoint_clients
  security_group_id            = aws_security_group.endpoints.id
  description                  = "HTTPS from ${each.key}"
  ip_protocol                  = "tcp"
  from_port                    = 443
  to_port                      = 443
  referenced_security_group_id = each.value
}
