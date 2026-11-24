output "bucket_names" { value = { for k, b in aws_s3_bucket.this : k => b.bucket } }
output "bucket_arns" { value = { for k, b in aws_s3_bucket.this : k => b.arn } }
# Consumers (flow logs, ALB, EMR) must not start writing before the log bucket policy exists.
output "log_bucket_arn" {
  value      = aws_s3_bucket.this["logs"].arn
  depends_on = [aws_s3_bucket_policy.logs, aws_s3_bucket_server_side_encryption_configuration.logs]
}
output "log_bucket_name" { value = aws_s3_bucket.this["logs"].bucket }
