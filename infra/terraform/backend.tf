# Remote state design
# -------------------
# State lives in an S3 bucket that the HUMAN creates once, outside this configuration (a
# configuration cannot safely hold the bucket that stores its own state). Requirements for that
# bucket:
#   - versioning enabled (state history and recovery),
#   - default encryption (SSE-KMS or SSE-S3) and `encrypt = true` below,
#   - all public access blocked, TLS-only bucket policy,
#   - access limited to the human operators who run plan and apply.
#
# Locking uses S3-native lock files (`use_lockfile = true`, Terraform >= 1.10). This replaces
# the older DynamoDB lock table, which the S3 backend has deprecated. No lock table is needed.
#
# The block is deliberately partial: every value comes from a per-environment backend config
# file, so `terraform init -backend=false` (validation only) needs no AWS access.
#
# Where the backend config lives: OUTSIDE the repository working tree. The human copies
# environments/dev.backend.hcl.example to a private directory as dev.backend.hcl (the file name
# must start with the environment), fills it in and exports its absolute path:
#
#   export SCHOLARCHAIN_BACKEND_CONFIG=/path/outside/the/repo/dev.backend.hcl
#   terraform -chdir=infra/terraform init -backend-config="$SCHOLARCHAIN_BACKEND_CONFIG"
#
# It holds no secrets (bucket name, key, region), but the bucket name usually identifies the
# account, so it is not committed. Keeping it outside the repository means neither .gitignore
# nor the scripts' clean-tree check is involved. (If the human prefers in-repo local files
# instead, build-engineer adds .gitignore entries and the scripts' path check is relaxed; that
# is a separate, routed change.)
#
# The human-local variable values (account ID and other account-specific values, alert emails,
# operator principals) follow the same pattern: SCHOLARCHAIN_LOCAL_TFVARS, template
# environments/dev.local.tfvars.example.
terraform {
  backend "s3" {}
}
