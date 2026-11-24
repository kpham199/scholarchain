output "cluster_identifier" { value = aws_neptune_cluster.this.cluster_identifier }
output "cluster_resource_id" { value = aws_neptune_cluster.this.cluster_resource_id }
output "writer_endpoint" { value = aws_neptune_cluster.this.endpoint }
output "reader_endpoint" { value = aws_neptune_cluster.this.reader_endpoint }
output "port" { value = aws_neptune_cluster.this.port }
