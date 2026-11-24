output "alarm_topic_arn" { value = aws_sns_topic.alarms.arn }
output "dashboard_name" { value = aws_cloudwatch_dashboard.this.dashboard_name }

# Rendered dashboard JSON. Exposed for tests/root.tftest.hcl (the root module does not re-export
# it), which decodes it at plan time to check that no widget has an empty metrics list.
output "dashboard_body" { value = aws_cloudwatch_dashboard.this.dashboard_body }
