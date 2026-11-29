#Requires -Version 5.1
<#
.SYNOPSIS
  Offline self-test of the "resources that cost money" counting in the plan step of scripts/deploy/run-prep.ps1.
  Dot-sources that file (guarded: defines functions only). Synthetic fixtures only; no cloud or network call.
  Run: powershell -NoProfile -File scripts\deploy\test-run-prep-cost-count.ps1
#>
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'run-prep.ps1')

$pass = 0
$fail = 0
function Check {
  param([string]$Name, [bool]$Ok)
  if ($Ok) { $script:pass++; Write-Host ('PASS: ' + $Name) } else { $script:fail++; Write-Host ('FAIL: ' + $Name) }
}

# Same header match the plan step uses on each transcript line.
function Get-Created {
  param([string[]]$Lines)
  $out = New-Object System.Collections.ArrayList
  foreach ($l in $Lines) { if ($l -match '^\s*# (\S+) will be created') { [void]$out.Add($Matches[1]) } }
  return , @($out)
}
# The previous logic (counts every occurrence), kept to prove the fixture catches the bug.
function Get-CostlyCountsOld {
  param([string[]]$Addresses)
  $costly = @{}
  foreach ($a in $Addresses) {
    $cm = [regex]::Match([string]$a, '(aws_(?:nat_gateway|neptune_cluster_instance|neptune_cluster|lb|ecs_service|emr[a-z_]*|vpc_endpoint|eip|kms_key))\.[^.]+$')
    if ($cm.Success) { $k2 = $cm.Groups[1].Value; if ($costly.ContainsKey($k2)) { $costly[$k2]++ } else { $costly[$k2] = 1 } }
  }
  return $costly
}

$block = @(
  '  # aws_nat_gateway.main will be created',
  '  + resource "aws_nat_gateway" "main" {',
  '      + id = (known later)',
  '    }',
  '  # aws_vpc_endpoint.svc["s3"] will be created',
  '  + resource "aws_vpc_endpoint" "svc" {',
  '    }',
  '  # aws_vpc_endpoint.svc["dynamodb"] will be created',
  '  + resource "aws_vpc_endpoint" "svc" {',
  '    }',
  '  # module.net.aws_eip.nat[0] will be created',
  '  + resource "aws_eip" "nat" {',
  '    }',
  '  # aws_s3_bucket.data will be created',
  '  + resource "aws_s3_bucket" "data" {',
  '    }'
)
$summaryRepeat = @(
  'Plan: 5 to add, 0 to change, 0 removed.',
  '  # aws_nat_gateway.main will be created'
)
$dotKeys = @(
  '  # aws_vpc_endpoint.interface["ecr.api"] will be created',
  '  + resource "aws_vpc_endpoint" "interface" {',
  '    }',
  '  # aws_vpc_endpoint.interface["ecr.dkr"] will be created',
  '  + resource "aws_vpc_endpoint" "interface" {',
  '    }'
)
$once = @($block + $summaryRepeat)
$twice = @($once + $once)

$c1 = Get-CostlyCounts (Get-Created $once)
Check 'header and body line of one address count once (nat gateway x1)' ($c1['aws_nat_gateway'] -eq 1)
Check 'two distinct for_each instances of one type count twice (vpc endpoint x2)' ($c1['aws_vpc_endpoint'] -eq 2)
Check 'module path address is matched and counted once (eip x1)' ($c1['aws_eip'] -eq 1)
Check 'a type that is not costly is not listed' (-not $c1.ContainsKey('aws_s3_bucket'))
Check 'address repeated in a summary section is not counted again' ($c1.Count -eq 3)

$c2 = Get-CostlyCounts (Get-Created $twice)
Check 'whole transcript concatenated twice: nat gateway still x1' ($c2['aws_nat_gateway'] -eq 1)
Check 'whole transcript concatenated twice: vpc endpoint still x2' ($c2['aws_vpc_endpoint'] -eq 2)
Check 'whole transcript concatenated twice: eip still x1, same key set' (($c2['aws_eip'] -eq 1) -and ($c2.Count -eq 3))

$o1 = Get-CostlyCountsOld (Get-Created $once)
$o2 = Get-CostlyCountsOld (Get-Created $twice)
Check 'old logic on the single transcript over-counts nat gateway (2, fixture has one) so the fixture catches the bug' ($o1['aws_nat_gateway'] -eq 2)
Check 'old logic on the doubled transcript over-counts nat gateway again (4)' ($o2['aws_nat_gateway'] -eq 4)

$dk = Get-CostlyCounts (Get-Created @($dotKeys + $dotKeys))
Check 'for_each keys containing dots (ecr.api, ecr.dkr) count as 2 vpc endpoints, doubled input too' ($dk['aws_vpc_endpoint'] -eq 2)
$dkOld = Get-CostlyCountsOld (Get-Created $dotKeys)
Check 'old logic misses dotted-key addresses entirely' (-not $dkOld.ContainsKey('aws_vpc_endpoint'))
Check 'empty input gives no entries' ((Get-CostlyCounts @()).Count -eq 0)

Write-Host ('RESULT: {0} passed, {1} failed' -f $pass, $fail)
if ($fail -gt 0) { exit 1 }
exit 0
