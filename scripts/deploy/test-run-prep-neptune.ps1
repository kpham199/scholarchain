#Requires -Version 5.1
<#
.SYNOPSIS
  Offline self-test of the Neptune engine selection in scripts/deploy/run-prep.ps1. Dot-sources that file
  (guarded: defines functions only). No aws, terraform or network call; writes nothing.
  Run: powershell -NoProfile -File scripts\deploy\test-run-prep-neptune.ps1
#>
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'run-prep.ps1')
$script:DryRun = $false

$pass = 0
$fail = 0
function Check {
  param([string]$Name, [bool]$Ok)
  if ($Ok) { $script:pass++; Write-Host ('PASS: ' + $Name) } else { $script:fail++; Write-Host ('FAIL: ' + $Name) }
}
function Expect-Throw {
  param([string]$Name, [scriptblock]$Body, [string]$Pattern)
  $msg = ''
  try { & $Body | Out-Null } catch { $msg = $_.Exception.Message }
  Check $Name ($msg -ne '' -and $msg -match $Pattern)
}
function New-Entry {
  param([string]$V, $F)
  $fam = 'null'
  if ($null -ne $F) { $fam = '"' + $F + '"' }
  return ('{{ "Engine": "neptune", "EngineVersion": "{0}", "DBParameterGroupFamily": {1}, "SupportsLogExportsToCloudwatchLogs": true }}' -f $V, $fam)
}
function New-Json {
  param([string[]]$Entries)
  return ("{`n  `"DBEngineVersions`": [`n    " + ($Entries -join ",`n    ") + "`n  ]`n}")
}

# 32-style list: older lines, the newest five from the real run, a null family, a malformed version
$old = @()
foreach ($v in '1.0.1.0', '1.0.1.1', '1.0.1.2', '1.0.2.1', '1.0.2.2', '1.0.3.0', '1.0.4.0', '1.0.4.1', '1.0.5.0', '1.0.5.1', '1.1.0.0', '1.1.1.0') { $old += (New-Entry $v 'neptune1') }
foreach ($v in '1.2.0.0', '1.2.0.1', '1.2.0.2', '1.2.1.0', '1.2.1.1', '1.2.1.2') { $old += (New-Entry $v 'neptune1.2') }
foreach ($v in '1.3.0.0', '1.3.1.0', '1.3.2.0', '1.3.2.1') { $old += (New-Entry $v 'neptune1.3') }
foreach ($v in '1.2.2.0', '1.3.0.1') { $old += (New-Entry $v 'neptune1.3') }
$old += (New-Entry '1.4.0.0' 'neptune1.4')
$old += (New-Entry '1.4.1.0' $null)
$old += (New-Entry '1.4.x.1' 'neptune1.4')
$newest = @((New-Entry '1.4.7.1' 'neptune1.4'), (New-Entry '1.4.8.0' 'neptune1.4'), (New-Entry '1.4.8.1' 'neptune1.4'), (New-Entry '1.5.0.0' 'neptune1.5'), (New-Entry '1.5.0.1' 'neptune1.5'))
$all = $old + $newest
Check ('list has 32 entries (got ' + $all.Count + ')') ($all.Count -eq 32)

$text = New-Json $all
$items = @(ConvertFrom-NeptuneVersionJson $text)
Check 'pretty-printed multi-line aws object parses to 32 items' ($items.Count -eq 32)
Check 'first item exposes EngineVersion (not a nested array)' ((Get-Prop $items[0] 'EngineVersion') -ceq '1.0.1.0')
$compact = @(ConvertFrom-NeptuneVersionJson (($text -replace "`r?`n", ' ')))
Check 'single-line aws object parses to 32 items' ($compact.Count -eq 32)
$one = @(ConvertFrom-NeptuneVersionJson (New-Json @((New-Entry '1.4.8.1' 'neptune1.4'))))
Check 'a one-element array stays one item' ($one.Count -eq 1)
Expect-Throw 'JSON without DBEngineVersions fails' { ConvertFrom-NeptuneVersionJson '{"Other": []}' } 'no DBEngineVersions'

$s = Select-NeptuneEngineVersion -Items $items
Check 'default picks 1.4.8.1' ($s.Version -ceq '1.4.8.1')
Check 'default family neptune1.4' ($s.Family -ceq 'neptune1.4')
Check 'malformed version and empty family are skipped and counted (2)' ($s.Skipped -eq 2)

$s = Select-NeptuneEngineVersion -Items $items -Requested '1.5.0.1'
Check 'requested 1.5.0.1 picks 1.5.0.1' ($s.Version -ceq '1.5.0.1')
Check 'requested 1.5.0.1 uses neptune1.5' ($s.Family -ceq 'neptune1.5')

Expect-Throw 'missing requested version fails' { Select-NeptuneEngineVersion -Items $items -Requested '1.4.9.9' } 'not in the returned list'
$msg = ''
try { Select-NeptuneEngineVersion -Items $items -Requested '1.4.9.9' | Out-Null } catch { $msg = $_.Exception.Message }
Check 'missing-version message lists the five newest' (($msg -match '1\.5\.0\.1 neptune1\.5') -and ($msg -match '1\.5\.0\.0 neptune1\.5') -and ($msg -match '1\.4\.8\.1 neptune1\.4') -and ($msg -match '1\.4\.8\.0 neptune1\.4') -and ($msg -match '1\.4\.7\.1 neptune1\.4') -and ($msg -notmatch '1\.4\.0\.0'))
Expect-Throw 'requested version with a null family (skipped entry) fails' { Select-NeptuneEngineVersion -Items $items -Requested '1.4.1.0' } 'not in the returned list'

$no14 = @(ConvertFrom-NeptuneVersionJson (New-Json @((New-Entry '1.3.2.1' 'neptune1.3'), (New-Entry '1.5.0.0' 'neptune1.5'), (New-Entry '1.5.0.1' 'neptune1.5'))))
Expect-Throw 'no 1.4.x fails clearly and never picks 1.5.x' { Select-NeptuneEngineVersion -Items $no14 } 'no Neptune engine version on the 1\.4\.x line'

$trap = @(ConvertFrom-NeptuneVersionJson (New-Json @((New-Entry '1.4.8.1' 'neptune1.4'), (New-Entry '1.4.10.0' 'neptune1.4'), (New-Entry '1.4.9.0' 'neptune1.4'), (New-Entry '1.5.0.1' 'neptune1.5'))))
$s = Select-NeptuneEngineVersion -Items $trap
Check 'numeric order: 1.4.10.0 beats 1.4.8.1 (string order trap)' ($s.Version -ceq '1.4.10.0')

Expect-Throw 'empty list fails clearly' { Select-NeptuneEngineVersion -Items @() } 'returned no usable Neptune engine versions \(0 skipped as malformed\)'

# dry run: no aws call, canned list goes through the real parse-and-select code
$script:DryRun = $true
Select-NeptuneEngine '' | Out-Null
Check 'dry run selects 1.4.8.1 / neptune1.4 from the canned list' (($script:NeptuneVersion -ceq '1.4.8.1') -and ($script:NeptuneFamily -ceq 'neptune1.4'))
Select-NeptuneEngine '1.5.0.1' | Out-Null
Check 'dry run honors a requested version' ($script:NeptuneVersion -ceq '1.5.0.1')
Select-NeptuneEngine '1.4.9.9' | Out-Null
Check 'dry run accepts a well-formed requested version outside the canned list' (($script:NeptuneVersion -ceq '1.4.9.9') -and ($script:NeptuneFamily -ceq 'neptune1.4'))
Expect-Throw 'dry run still rejects a malformed requested version' { Select-NeptuneEngine '1.4' } 'not four numeric parts'
$script:DryRun = $false

# PowerShell 5.1 pitfall: a top-level JSON array piped through ConvertFrom-Json arrives as ONE Object[] item
$arrText = '[ {"EngineVersion":"1.4.8.1"}, {"EngineVersion":"1.4.8.0"} ]'
if ($PSVersionTable.PSVersion.Major -ge 6) {
  Write-Host 'SKIP: legacy pipe collapse case (the pitfall does not occur on PowerShell 7)'
} else {
  $legacy = @($arrText | ConvertFrom-Json)
  Check 'legacy "$text | ConvertFrom-Json" collapses a top-level array into one item (5.1)' ($legacy.Count -eq 1)
  $real = @(ConvertFrom-NeptuneVersionJson ('{"DBEngineVersions": ' + $arrText + '}'))
  Check 'real parse function does not collapse the array' ($real.Count -eq 2)
}

Write-Host ('RESULT: {0} passed, {1} failed' -f $pass, $fail)
if ($fail -gt 0) { exit 1 }
exit 0
