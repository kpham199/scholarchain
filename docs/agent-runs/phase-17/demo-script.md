# Live demo script (about 8 minutes, terminal plus AWS console)

What is true now: the graph IS loaded into Neptune (ledger-verified), the query-api task runs and answers `/healthz`. What is NOT shown: any query answer, `/readyz`, or a direct Neptune count (no path into the VPC, ingress off). Do not claim Graph-RAG answers.

Setup: Git Bash at the repo root, AWS session active.
```
export AWS_REGION=us-east-2 AWS_DEFAULT_REGION=us-east-2 MSYS_NO_PATHCONV=1
```

| Min | Command or screen | Say |
|---|---|---|
| 0:00 | `git log --oneline -6` | "Agents built this under a constitution, with a human gate per phase. I applied every Terraform plan myself; agents may only plan." |
| 0:45 | `terraform -chdir=infra/terraform state list \| wc -l` | "About 160 resources, all from Terraform." |
| 1:15 | `aws ecs describe-services --cluster scholarchain-dev --services query-api --query 'services[0].[status,desiredCount,runningCount,deployments[0].rolloutState]' --output text` | "query-api is running, rollout complete." |
| 1:45 | CloudWatch console, log group `/scholarchain/dev/ecs/query-api`, newest stream | "At start-up it read the graph load manifest from S3. Health checks return 200." |
| 2:45 | `aws logs get-log-events --log-group-name /scholarchain/dev/ecs/loader --log-stream-name loader/loader/9ea482354c2f4bb3bcd048a454ff45b9 --query 'events[].message' --output text \| cut -c1-420` | "The loader task exited 0: 12 tables loaded, 12,153 rows written, 0 rejected." |
| 3:45 | `aws dynamodb scan --table-name scholarchain-dev-RunLedger --output json \| jq -r '.Items[] \| [.loadTable.S, .status.S, .written.N, .rejected.N] \| @tsv' \| cut -c1-20,1000-` (or show `live-evidence.md`) | "The run ledger has all 12 tables COMPLETED: 1,524 vertices, 7,653 edges, plus 2,976 property rows." Use `live-evidence.md` if the raw output is too long |
| 4:45 | `aws neptune describe-db-clusters --db-cluster-identifier scholarchain-dev --query 'DBClusters[0].[Status,EngineVersion,StorageEncrypted]' --output text` | "Neptune serverless, encrypted." |
| 5:15 | Open `docs/agent-runs/phase-17/live-evidence.md`, loader attempts table | "It took nine loader attempts. Each failure was a real packaging or network gap: missing settings, the snappy library, a Neptune timeout, a missing security group rule, an IAM read. I fixed each and recorded it." |
| 6:45 | Open `docs/agent-runs/phase-17/needs-human.md` | "What is not done is written down: no query answers yet, EMR blocked by an organization policy, Bedrock denied in five Support cases (four denials, one closed duplicate), experiments not run." |
| 7:45 | Close | "I tear the stack down right after this recording; the evidence stays in the repository." |

Do not show tfvars, token files or the AWS account page. The task id in the log command is the successful loader task.
