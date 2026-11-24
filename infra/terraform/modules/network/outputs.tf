output "vpc_id" { value = aws_vpc.this.id }
output "public_subnet_ids" { value = [for s in aws_subnet.public : s.id] }
output "app_subnet_ids" { value = [for s in aws_subnet.app : s.id] }
output "data_subnet_ids" { value = [for s in aws_subnet.data : s.id] }
output "nat_gateway_count" { value = length(aws_nat_gateway.this) }

output "security_group_ids" {
  value = {
    alb         = aws_security_group.alb.id
    runtime     = aws_security_group.runtime.id
    loader      = aws_security_group.loader.id
    neptune     = aws_security_group.neptune.id
    endpoints   = aws_security_group.endpoints.id
    emr_primary = aws_security_group.emr_primary.id
    emr_core    = aws_security_group.emr_core.id
    emr_service = aws_security_group.emr_service.id
  }
}
