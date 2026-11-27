output "table_names" { value = { for k, t in aws_dynamodb_table.this : k => t.name } }
output "table_arns" { value = { for k, t in aws_dynamodb_table.this : k => t.arn } }

# Key schema, TTL and PITR per table as planned (configured values). Used by tests/root.tftest.hcl.
output "table_settings" {
  value = { for k, t in aws_dynamodb_table.this : k => {
    hash_key  = t.hash_key
    range_key = t.range_key
    ttl       = try(one([for x in t.ttl : x.attribute_name if x.enabled]), null)
    pitr      = try(t.point_in_time_recovery[0].enabled, null)
    billing   = t.billing_mode
  } }
}
