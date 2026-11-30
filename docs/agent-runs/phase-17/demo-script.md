# Live demo script (about 8 minutes, terminal plus AWS console)

Honest framing: the graph load did NOT succeed (see `live-evidence.md`). This demo shows what is live and the failure with its cause. Do not claim Graph-RAG answers or Neptune data.

Setup: Git Bash at the repo root, AWS session active, region us-east-2.
```
export AWS_REGION=us-east-2 AWS_DEFAULT_REGION=us-east-2 MSYS_NO_PATHCONV=1
```

| Min | Command or screen | Say |
|---|---|---|
| 0:00 | `git log --oneline -3` | "Everything here is built from commit c72988e. The agents wrote it under a constitution; I applied the Terraform myself." |
| 0:45 | `terraform -chdir=infra/terraform state list \| wc -l` | "About 160 resources, all from Terraform, applied from reviewed plans: 130 base, then 6 added and 2 changed for the services." |
| 1:30 | `aws ecs describe-services --cluster scholarchain-dev --services query-api --query 'services[0].[status,desiredCount,runningCount,deployments[0].rolloutState]' --output text` | "The query-api service is running one task, rollout COMPLETED." |
| 2:15 | `aws logs get-log-events --log-group-name /scholarchain/dev/ecs/query-api --log-stream-name $(aws logs describe-log-streams --log-group-name /scholarchain/dev/ecs/query-api --order-by LastEventTime --descending --max-items 1 --query 'logStreams[0].logStreamName' --output text) --limit 6 --query 'events[].message' --output text` | "The health checks return 200. Ingress is off by design, so I do not probe it from outside." |
| 3:15 | `aws neptune describe-db-clusters --db-cluster-identifier scholarchain-dev --query 'DBClusters[0].[Status,EngineVersion,StorageEncrypted]' --output text` | "Neptune is up and encrypted." |
| 3:45 | `aws s3 ls --recursive s3://<data bucket>/graph/runs/ \| wc -l` | "The staged graph run, 129 files, is in S3." |
| 4:30 | `aws ecr describe-image-scan-findings --repository-name scholarchain-dev/query-api --image-id imageTag=c72988ef829e2e3cf692aa3f2eb378aa93e2dbf3 --query imageScanFindings.findingSeverityCounts` | "The image scan shows no CRITICAL findings." |
| 5:15 | Open `docs/agent-runs/phase-17/live-evidence.md`, loader attempts table | "I ran the loader three times. It fails on two packaging gaps: required storage settings are missing from the Terraform environment, and the snappy native library cannot load in the locked-down container. I recorded both, I did not hide them." |
| 6:30 | Open `docs/agent-runs/phase-17/needs-human.md` | "What is not done is written down: EMR blocked by an organization policy, Bedrock denied (five Support cases), experiments not run." |
| 7:30 | Close | "The stack is torn down right after this recording; the evidence files stay in the repository." |

Replace `<data bucket>` with the data bucket name from `terraform -chdir=infra/terraform output -json bucket_names`. Do not show tfvars, token files or the AWS account page.
