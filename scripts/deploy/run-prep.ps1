#Requires -Version 5.1
<#
.SYNOPSIS
  Phase 17 preparation, steps 1 to 7a of docs/agent-runs/phase-17/prep-commands.md, in order.
  HUMAN-RUN, Windows PowerShell 5.1, from your own terminal. No agent runs this script.

.DESCRIPTION
  PATH NOTE (ownership drift, docs/agents.md section 3 and 6): the human asked for
  scripts/prep/run-prep.ps1, but infra-engineer is bound only to scripts/deploy, smoke, reproduce,
  cleanup, experiment and evidence, and scripts/prep has no owner. This file therefore lives at
  scripts/deploy/run-prep.ps1. Move it, or have factory-engineer bind scripts/prep, as you decide.

  Steps (each is a function; the first FAIL stops the run unless the step is OPTIONAL):
    1  Preflight: tools, clean infra/terraform, key variables present, AWS identity, derived config
    2  Voyage probe (one request to api.voyageai.com; skip with -SkipProbe)    STOPS on any non-2xx
    3  Terraform state bucket (read first, create only what is missing), backend file, init
    4  dev.local.tfvars outside the repository
    5  Three Secrets Manager secrets, token file, secret ARNs appended once   (skip with -SkipSecrets)
    6  scripts/deploy/plan.sh dev, plan checksum, review list
    7a aws emr describe-release-label emr-spark-8.1.0 (OPTIONAL, failure is evidence)
  NOT in this script: 7b (stepfunctions test-state) and 8 (docker build and push).

  MODEL-PROVIDER CALL: step 2 sends one tiny embedding request, made by YOUR run with YOUR key, to the
  one host this repository allows (api.voyageai.com, Config.scala host allowlist). It is printed before
  it is made. Use -SkipProbe to avoid it.

  MUTATIONS (the only ones): s3api create-bucket, put-bucket-versioning, put-bucket-encryption,
  put-public-access-block, put-bucket-policy (each only if missing; an existing different bucket policy
  is never overwritten), and secretsmanager create-secret x3 (never overwrites a secret). Everything
  else is read-only or local. The script runs no Terraform command that changes infrastructure.

  SECRETS: the two provider keys are read only from your session environment; they never appear on a
  command line, in a repository file, or in output. They reach files only as temp files outside the
  repository that are deleted in a finally block. All console output and logs pass through a redaction
  filter first (account IDs, emails, user name, key patterns, exact key values).

.PARAMETER DryRun
  Prints every command it would run (redacted) and performs only local read-only checks (git, file and
  defaults reads, tool versions). No AWS call, no file write, no prompt.
.PARAMETER Force
  Allow replacing an existing dev.local.tfvars or dev.backend.hcl whose content differs.
.PARAMETER SkipProbe
  Skip step 2 (the Voyage request).
.PARAMETER SkipSecrets
  Skip step 5 (the plan without image_tag does not need the secret ARNs).
.PARAMETER ReuseExistingSecrets
  If a secret of the expected name already exists, use its ARN and leave its value untouched (the
  default is to FAIL). For the token secret this also needs the token file from an earlier run.
.PARAMETER EmbeddingModelId
  Only if modules/core/src/main/resources/scholarchain-defaults.json has no models.embeddingModelId.
.PARAMETER EmbeddingDimensions
  Only if the defaults file has no models.embeddingDimensions.
.PARAMETER GenerationModelId
  The Anthropic model ID for generation (generation_model_id). The defaults file has none and Config.scala
  gives it no default, so it is never guessed. If missing, steps 4 and the summary print a loud WARN: a
  deploying plan will need it (this plan passes without it).
.PARAMETER NeptuneEngineVersion
  Optional exact Neptune engine version, four parts, for example 1.4.8.1. It must be in the list that
  aws returns; its parameter group family is taken from that list. Default: the highest 1.4.x release
  (never 1.5.x). It wins over a version kept in an existing local tfvars, which then needs -Force to merge.
.PARAMETER StartAt
  Rerun from a step: 1 to 6, 7a, or a name (preflight, probe, bucket, tfvars, secrets, plan, emr). Step 1
  always runs (it derives the configuration); earlier steps print SKIP.
.PARAMETER Only
  Run step 1 plus exactly one other step (same values as -StartAt). Not with -StartAt.

README (Neptune engine). Step 4 reads the full aws neptune describe-db-engine-versions JSON (no --query) and picks
the highest 1.4.x release with its parameter group family (never 1.5.x automatically). Pass
-NeptuneEngineVersion 1.5.0.1 (any four-part version in the returned list) to choose another. A version already in
an existing dev.local.tfvars is kept on a rerun; an explicit -NeptuneEngineVersion that differs from it wins, with a
note, and the file then needs -Force (merge). Offline test: scripts/deploy/test-run-prep-neptune.ps1.

README (reruns). Steps 2 to 6 are idempotent. Step 3 only sets what is missing and never overwrites a
different bucket policy. Step 4 reports PASS when the file already holds the generated text (plus optional
ARN lines); with -Force it MERGES (replaces only the keys it generates, keeps every other key, for example a
hand-added services_graph_run_id). The notification address is asked only when step 4 runs, is reused from the
existing file when present, and is cached only in the global variable ScPrepNotifyMail for this PowerShell
session (never written to a file). Typical rerun after a failure: .\scripts\deploy\run-prep.ps1 -StartAt 5
-ReuseExistingSecrets. The .txt files written to docs/agent-runs/phase-17/logs are untracked and NOT
git-ignored: review them before committing. The plan transcript (.log) is git-ignored.
#>
[CmdletBinding()]
param(
  [switch]$DryRun,
  [switch]$Force,
  [switch]$SkipProbe,
  [switch]$SkipSecrets,
  [switch]$ReuseExistingSecrets,
  [string]$EmbeddingModelId = '',
  [int]$EmbeddingDimensions = 0,
  [string]$GenerationModelId = '',
  [ValidatePattern('^$|^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$')][string]$NeptuneEngineVersion = '',
  [string]$StartAt = '',
  [string]$Only = ''
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'

# ---------------------------------------------------------------------------------------------
# State (defined at script level so the functions can be dot-sourced for tests)
# ---------------------------------------------------------------------------------------------
$script:DryRun = $DryRun.IsPresent
$script:Force = $Force.IsPresent
$script:SkipProbe = $SkipProbe.IsPresent
$script:SkipSecrets = $SkipSecrets.IsPresent
$script:ReuseExisting = $ReuseExistingSecrets.IsPresent
$script:ParamModel = $EmbeddingModelId
$script:ParamDims = $EmbeddingDimensions
$script:ParamGen = $GenerationModelId
$script:ParamStartAt = $StartAt
$script:ParamOnly = $Only
$script:GenModel = ''
$script:RunIds = @('1', '2', '3', '4', '5', '6', '7a')
$script:ModelIdRegex = '^[A-Za-z0-9][A-Za-z0-9._:\-]{0,127}$'

$script:Region = 'us-east-2'
$script:EnvName = 'dev'
$script:Utf8NoBom = New-Object System.Text.UTF8Encoding $false
$script:SecretValues = New-Object System.Collections.ArrayList
$script:NameValues = New-Object System.Collections.ArrayList
$script:Results = New-Object System.Collections.ArrayList
$script:FilesWritten = New-Object System.Collections.ArrayList
$script:ToolPaths = @{}
$script:LogFile = $null
$script:RepoRoot = ''
$script:Priv = ''
$script:Tmp = ''
$script:LogDir = ''
$script:StepStatus = 'PASS'
$script:StepDetail = ''
$script:ExitCode = 0
$script:Acct = ''
$script:Mail = ''
$script:KeyVoyageVar = ''
$script:KeyAnthropicVar = ''
$script:EmbedEndpoint = ''
$script:Model = ''
$script:Dims = 0
$script:Metric = 'cosine'
$script:NeptuneVersion = ''
$script:NeptuneFamily = ''
$script:NeptuneSource = ''
$script:NeptunePreferredLine = '1.4'   # the most mature Neptune line; 1.5.x is never picked automatically
$script:ParamNeptune = $NeptuneEngineVersion
$script:Bucket = ''
$script:BackendPath = ''
$script:TfvarsPath = ''
$script:Head = ''
$script:StartedUtc = [DateTime]::UtcNow
$script:SinkReady = $false

$script:SecretNames = @{
  Voyage    = 'scholarchain/dev/voyage-api-key'
  Anthropic = 'scholarchain/dev/anthropic-api-key'
  Token     = 'scholarchain/dev/query-api-token'
}
$script:SecretArnRegex = '^arn:aws[a-z-]*:secretsmanager:[a-z0-9-]+:[0-9]{12}:secret:[A-Za-z0-9/_+=.@-]+-[A-Za-z0-9]{6}$'

# ---------------------------------------------------------------------------------------------
# Redaction and logging
# ---------------------------------------------------------------------------------------------
function Add-SecretValue {
  param([string]$Value)
  if ([string]::IsNullOrEmpty($Value) -or $Value.Length -lt 4) { return }
  if (-not $script:SecretValues.Contains($Value)) { [void]$script:SecretValues.Add($Value) }
}

function Add-NameValue {
  param([string]$Value)
  if ([string]::IsNullOrEmpty($Value) -or $Value.Length -lt 3) { return }
  if (-not $script:NameValues.Contains($Value)) { [void]$script:NameValues.Add($Value) }
}

function Protect-Text {
  param([AllowNull()][AllowEmptyString()][string]$Text)
  if ([string]::IsNullOrEmpty($Text)) { return '' }
  $t = $Text
  # 1. exact values of keys, tokens and the notification address
  foreach ($sv in @($script:SecretValues)) {
    $t = $t.Replace([string]$sv, '<redacted>')
  }
  # 2. the profile path, then any other user-profile path
  $pf = [string][Environment]::GetEnvironmentVariable('USERPROFILE')
  if ($pf) {
    $t = [regex]::Replace($t, [regex]::Escape($pf), '%USERPROFILE%', 'IgnoreCase')
    $t = [regex]::Replace($t, [regex]::Escape($pf.Replace('\', '/')), '%USERPROFILE%', 'IgnoreCase')
  }
  $t = [regex]::Replace($t, '(?i)(Users[\\/])[^\\/\s"'']+', '$1<user>')
  foreach ($nv in @($script:NameValues)) {
    $t = [regex]::Replace($t, [regex]::Escape([string]$nv), '<user>', 'IgnoreCase')
  }
  # 3. patterns
  $t = [regex]::Replace($t, '(?i)(Bearer\s+)[^\s"'']+', '$1<redacted>')
  $t = [regex]::Replace($t, 'sk-ant-[A-Za-z0-9_\-]{6,}', '<provider-key>')
  $t = [regex]::Replace($t, '\bsk-[A-Za-z0-9_\-]{16,}', '<provider-key>')
  $t = [regex]::Replace($t, '\bpa-[A-Za-z0-9_\-]{10,}', '<provider-key>')
  $t = [regex]::Replace($t, '\b(?:AKIA|ASIA|AIDA|AROA|AGPA|ANPA|ANVA|AIPA|ABIA|ACCA)[A-Z0-9]{16}\b', '<aws-key-id>')
  $t = [regex]::Replace($t, '[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}', '<email>')
  # not inside hex or word runs, so SHA-256 values and Git SHAs are never damaged
  $t = [regex]::Replace($t, '(?<![0-9A-Za-z])[0-9]{12}(?![0-9A-Za-z])', '<account-id>')
  # a 40-character base64-looking string with upper case, lower case and a digit (AWS secret key shape);
  # all-lower-case hex such as a Git SHA is left alone
  $ev = {
    param($m)
    $v = $m.Value
    if (($v -cmatch '[A-Z]') -and ($v -cmatch '[a-z]') -and ($v -match '[0-9]')) { return '<aws-secret-like>' }
    return $v
  }
  $t = [regex]::Replace($t, '(?<![A-Za-z0-9/+=])[A-Za-z0-9/+=]{40}(?![A-Za-z0-9/+=])', $ev)
  return $t
}

function Add-LogFileLine {
  param([string]$Text)
  if ($script:LogFile) {
    [IO.File]::AppendAllText($script:LogFile, $Text + "`n", $script:Utf8NoBom)
  }
}

function Write-Log {
  param([AllowEmptyString()][string]$Message = '', [string]$Level = 'INFO')
  $m = Protect-Text $Message
  foreach ($line in ($m -split "`r?`n")) {
    switch ($Level) {
      'FAIL' { Write-Host $line -ForegroundColor Red }
      'WARN' { Write-Host $line -ForegroundColor Yellow }
      'PASS' { Write-Host $line -ForegroundColor Green }
      default { Write-Host $line }
    }
    Add-LogFileLine ('[{0}] {1}' -f [DateTime]::UtcNow.ToString('HH:mm:ss'), $line)
  }
}

function Get-Prop {
  param($Object, [string]$Name)
  if ($null -eq $Object) { return $null }
  $p = $Object.PSObject.Properties[$Name]
  if ($null -eq $p) { return $null }
  return $p.Value
}

# ---------------------------------------------------------------------------------------------
# Files
# ---------------------------------------------------------------------------------------------
function ConvertTo-ForwardSlash { param([string]$Path) return ($Path -replace '\\', '/') }

function Test-InsideRepo {
  param([string]$Path)
  if (-not $script:RepoRoot) { return $false }
  $full = [IO.Path]::GetFullPath($Path).TrimEnd('\') + '\'
  $root = [IO.Path]::GetFullPath($script:RepoRoot).TrimEnd('\') + '\'
  return $full.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)
}

function Save-TextFile {
  param([string]$Path, [string]$Text, [bool]$Record = $true)
  $lf = $Text -replace "`r`n", "`n"
  if ($script:DryRun) {
    Write-Log ('DRYRUN would write {0} ({1} characters, UTF-8 no BOM, LF)' -f $Path, $lf.Length)
    return
  }
  [IO.File]::WriteAllText($Path, $lf, $script:Utf8NoBom)
  if ($Record) { [void]$script:FilesWritten.Add($Path) }
}

function Remove-Quietly {
  param([string[]]$Path)
  foreach ($p in $Path) {
    if ($p -and (Test-Path -LiteralPath $p)) {
      try { Remove-Item -LiteralPath $p -Force -ErrorAction Stop } catch { Write-Log ('WARN could not delete a temp file: ' + $p) 'WARN' }
    }
  }
}

function Initialize-PrivateDir {
  param([string]$Path)
  if ($script:DryRun) { Write-Log ('DRYRUN would create (if missing) and restrict to the current user: ' + $Path); return }
  if (Test-Path -LiteralPath $Path) {
    Write-Log ('  existing private directory: tightening its ACL to owner-only ' + $Path)
    Protect-PrivatePath $Path $true
    return
  }
  [void](New-Item -ItemType Directory -Path $Path)
  Protect-PrivatePath $Path $true
}

function Protect-PrivatePath {
  param([string]$Path, [bool]$IsDir)
  $id = [Security.Principal.WindowsIdentity]::GetCurrent().Name
  $grant = if ($IsDir) { $id + ':(OI)(CI)F' } else { $id + ':F' }
  $r = Invoke-Native -Exe 'icacls' -ArgList @($Path, '/inheritance:r', '/grant:r', $grant) -Echo None
  if ($r.ExitCode -ne 0) {
    Write-Log ('WARN LOUD: could not restrict the ACL of ' + $Path + ' to the owner. Other local accounts may be able to read files there. Fix it yourself:') 'WARN'
    Write-Log ('     icacls "' + $Path + '" /inheritance:r /grant:r "%USERNAME%:' + $(if ($IsDir) { '(OI)(CI)F' } else { 'F' }) + '"') 'WARN'
  }
}

# ---------------------------------------------------------------------------------------------
# Native commands (no PowerShell 2>&1 on natives: stdout and stderr are read separately)
# ---------------------------------------------------------------------------------------------
function Initialize-LineSink {
  if ($script:SinkReady) { return }
  if (-not ([System.Management.Automation.PSTypeName]'ScLineSink').Type) {
    Add-Type -TypeDefinition @'
using System;
using System.Collections.Concurrent;
using System.Diagnostics;
public class ScLineSink {
  public ConcurrentQueue<string> Lines = new ConcurrentQueue<string>();
  public void Attach(Process p) {
    p.OutputDataReceived += delegate(object s, DataReceivedEventArgs e) { if (e.Data != null) { Lines.Enqueue("O|" + e.Data); } };
    p.ErrorDataReceived += delegate(object s, DataReceivedEventArgs e) { if (e.Data != null) { Lines.Enqueue("E|" + e.Data); } };
  }
}
'@
  }
  $script:SinkReady = $true
}

function Resolve-Tool {
  param([string]$Name)
  if ($script:ToolPaths.ContainsKey($Name)) { return [string]$script:ToolPaths[$Name] }
  $found = $null
  if ($Name -eq 'bash') {
    # Prefer Git Bash (the repo scripts are written for it) over the WSL launcher in System32.
    $g = Get-Command git -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -ne $g) {
      $dir = Split-Path -Parent $g.Source
      for ($i = 0; $i -lt 4 -and $dir; $i++) {
        $cand = Join-Path $dir 'bin\bash.exe'
        if (Test-Path -LiteralPath $cand) { $found = $cand; break }
        $dir = Split-Path -Parent $dir
      }
    }
  }
  if (-not $found) {
    $c = Get-Command $Name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($null -ne $c) { $found = $c.Source }
  }
  if (-not $found) { throw ('required tool not found on PATH: ' + $Name) }
  $ext = [IO.Path]::GetExtension($found).ToLowerInvariant()
  if ($ext -ne '.exe' -and $ext -ne '.com') { throw ('tool ' + $Name + ' resolves to a ' + $ext + ' file, which this script does not launch directly') }
  $script:ToolPaths[$Name] = $found
  return $found
}

function Join-NativeArgs {
  param([string[]]$ArgList)
  $parts = @(foreach ($a in $ArgList) {
      if ($null -eq $a -or $a -eq '') { '""' }
      elseif ($a -match '[\s"]') { '"' + (($a -replace '(\\*)"', '$1$1\"') -replace '(\\+)$', '$1$1') + '"' }
      else { $a }
    })
  return ($parts -join ' ')
}

function Receive-Sink {
  param($Sink, $Out, $Err, $All, [string]$Echo, [string]$TeePath)
  $item = $null
  while ($Sink.Lines.TryDequeue([ref]$item)) {
    $kind = $item.Substring(0, 1)
    $line = $item.Substring(2)
    [void]$All.Add($line)
    if ($kind -eq 'O') { [void]$Out.Add($line) } else { [void]$Err.Add($line) }
    $red = Protect-Text $line
    if ($TeePath) { [IO.File]::AppendAllText($TeePath, $red + "`n", $script:Utf8NoBom) }
    if ($Echo -eq 'All') { Write-Log ('  | ' + $line) }
    elseif ($Echo -eq 'Markers' -and $line.StartsWith('==> ')) { Write-Log ('  | ' + $line) }
  }
}

function Invoke-Native {
  param(
    [Parameter(Mandatory = $true)][string]$Exe,
    [Parameter(Mandatory = $true)][string[]]$ArgList,
    [switch]$Local,
    [ValidateSet('All', 'Markers', 'None')][string]$Echo = 'All',
    [string]$TeePath = ''
  )
  $display = $Exe + ' ' + (Join-NativeArgs $ArgList)
  $res = [pscustomobject]@{ ExitCode = 0; Out = @(); Err = @(); All = @(); DryRun = $false; Display = $display }
  if ($script:DryRun -and -not $Local) {
    Write-Log ('DRYRUN would run: ' + $display)
    $res.DryRun = $true
    return $res
  }
  Write-Log ('RUN: ' + $display)
  Initialize-LineSink
  $exePath = Resolve-Tool $Exe
  $psi = New-Object System.Diagnostics.ProcessStartInfo
  $psi.FileName = $exePath
  $psi.Arguments = (Join-NativeArgs $ArgList)
  $psi.UseShellExecute = $false
  $psi.RedirectStandardOutput = $true
  $psi.RedirectStandardError = $true
  $psi.RedirectStandardInput = $true
  $psi.CreateNoWindow = $true
  $psi.StandardOutputEncoding = [Text.Encoding]::UTF8
  $psi.StandardErrorEncoding = [Text.Encoding]::UTF8
  $wd = (Get-Location).Path
  if ($script:RepoRoot) { $wd = $script:RepoRoot }
  $psi.WorkingDirectory = $wd
  $sink = New-Object ScLineSink
  $p = New-Object System.Diagnostics.Process
  $p.StartInfo = $psi
  $sink.Attach($p)
  $out = New-Object System.Collections.ArrayList
  $err = New-Object System.Collections.ArrayList
  $all = New-Object System.Collections.ArrayList
  try {
    [void]$p.Start()
    $p.StandardInput.Close()
    $p.BeginOutputReadLine()
    $p.BeginErrorReadLine()
    while (-not $p.HasExited) {
      Receive-Sink $sink $out $err $all $Echo $TeePath
      Start-Sleep -Milliseconds 150
    }
    $p.WaitForExit()
    Receive-Sink $sink $out $err $all $Echo $TeePath
    $res.ExitCode = $p.ExitCode
  } finally {
    $p.Dispose()
  }
  $res.Out = @($out.ToArray())
  $res.Err = @($err.ToArray())
  $res.All = @($all.ToArray())
  if ($Echo -ne 'All') { Write-Log ('  exit code {0}' -f $res.ExitCode) }
  return $res
}

function Invoke-Aws {
  param([string[]]$ArgList, [ValidateSet('All', 'None')][string]$Echo = 'All')
  return (Invoke-Native -Exe 'aws' -ArgList ($ArgList + @('--region', $script:Region)) -Echo $Echo)
}

function Get-AllText {
  param($Result)
  return (@($Result.All) -join "`n")
}

# ---------------------------------------------------------------------------------------------
# Step bookkeeping
# ---------------------------------------------------------------------------------------------
function Set-Outcome {
  param([string]$Status, [string]$Detail = '')
  $script:StepStatus = $Status
  $script:StepDetail = $Detail
}

function Add-Result {
  param([string]$Id, [string]$Name, [string]$Status, [string]$Detail)
  [void]$script:Results.Add([pscustomobject]@{ Id = $Id; Name = $Name; Status = $Status; Detail = $Detail })
}

function Invoke-Step {
  param([string]$Id, [string]$Name, [string]$Fn, [bool]$Optional)
  $script:StepStatus = 'PASS'
  $script:StepDetail = ''
  Write-Log ''
  Write-Log ('=== STEP {0}: {1} ===' -f $Id, $Name)
  try {
    $null = & $Fn
  } catch {
    $msg = $_.Exception.Message
    Write-Log ('FAIL: ' + $msg) 'FAIL'
    if ($Optional) {
      Add-Result $Id $Name 'FAIL (optional, continued)' $msg
      return $true
    }
    Add-Result $Id $Name 'FAIL' $msg
    return $false
  }
  $lvl = 'INFO'
  if ($script:StepStatus -like 'PASS*') { $lvl = 'PASS' } elseif ($script:StepStatus -like 'SKIP*') { $lvl = 'WARN' }
  Write-Log ('{0} step {1}: {2}' -f $script:StepStatus, $Id, $script:StepDetail) $lvl
  Add-Result $Id $Name $script:StepStatus $script:StepDetail
  return $true
}

# ---------------------------------------------------------------------------------------------
# Derived configuration (defaults file) and validation helpers
# ---------------------------------------------------------------------------------------------
function Get-DefaultsValues {
  $path = Join-Path $script:RepoRoot 'modules\core\src\main\resources\scholarchain-defaults.json'
  if (-not (Test-Path -LiteralPath $path)) { throw 'scholarchain-defaults.json not found under modules/core/src/main/resources' }
  $json = [IO.File]::ReadAllText($path, $script:Utf8NoBom) | ConvertFrom-Json
  $vals = Get-Prop $json 'values'
  if ($null -eq $vals) { throw 'scholarchain-defaults.json has no "values" object' }
  return $vals
}

function Test-EmailShape {
  param([string]$Value)
  return ($Value -cmatch '^[A-Za-z0-9._%+\-]{1,64}@[A-Za-z0-9\-]{1,63}(\.[A-Za-z0-9\-]{1,63})+$')
}

function Test-PlaceholderLine {
  # same rule as scripts/deploy/lib/common.sh:224
  param([string]$Text)
  foreach ($l in ($Text -split "`n")) {
    if ($l -match '^[^#]*<[^<>]+>') { return $true }
  }
  return $false
}

function Test-StepWillRun {
  param([string]$Id)
  return ($script:RunIds -contains $Id)
}

function Resolve-StepId {
  param([string]$Value)
  $v = $Value.Trim().ToLowerInvariant()
  switch ($v) {
    { $_ -in @('1', 'preflight') } { return '1' }
    { $_ -in @('2', 'probe', 'voyage') } { return '2' }
    { $_ -in @('3', 'bucket', 'state', 'backend') } { return '3' }
    { $_ -in @('4', 'tfvars') } { return '4' }
    { $_ -in @('5', 'secrets') } { return '5' }
    { $_ -in @('6', 'plan') } { return '6' }
    { $_ -in @('7a', '7', 'emr') } { return '7a' }
  }
  throw ('unknown step "' + $Value + '" (use 1 to 6, 7a, or preflight, probe, bucket, tfvars, secrets, plan, emr)')
}

function Read-NotifyEmail {
  # Order of sources: this process, the PowerShell session cache, the address already in the tfvars file, then one prompt.
  if ($script:Mail) { return }
  if ($script:DryRun) {
    $script:Mail = 'dry-run-address@example.invalid'
    Add-SecretValue $script:Mail
    Write-Log 'DRYRUN: the notification email prompt is skipped (a dummy address is used and never written)'
    return
  }
  $cached = Get-Variable -Name ScPrepNotifyMail -Scope Global -ValueOnly -ErrorAction SilentlyContinue
  if ($cached -and (Test-EmailShape ([string]$cached))) {
    $script:Mail = [string]$cached
    Add-SecretValue $script:Mail
    Write-Log '  notification address reused from this PowerShell session (not printed)'
    return
  }
  if (Test-Path -LiteralPath $script:TfvarsPath) {
    $mm = [regex]::Match([IO.File]::ReadAllText($script:TfvarsPath, $script:Utf8NoBom), '(?m)^[ \t]*budget_notification_emails[ \t]*=[ \t]*\["([^"]+)"\]')
    if ($mm.Success -and (Test-EmailShape $mm.Groups[1].Value)) {
      $script:Mail = $mm.Groups[1].Value
      Add-SecretValue $script:Mail
      $global:ScPrepNotifyMail = $script:Mail
      Write-Log '  notification address reused from the existing local tfvars (not printed)'
      return
    }
  }
  while ($true) {
    $sec = Read-Host -AsSecureString 'Email for budget and alarm notifications (input hidden, never printed)'
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($sec)
    try { $plain = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr) }
    finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr) }
    $plain = $plain.Trim()
    if (Test-EmailShape $plain) {
      $script:Mail = $plain
      Add-SecretValue $plain
      $global:ScPrepNotifyMail = $plain   # session memory only, never written to a file
      return
    }
    Write-Host 'That does not look like a plain ASCII email address. Try again (Ctrl+C to quit).' -ForegroundColor Yellow
  }
}

# ---------------------------------------------------------------------------------------------
# STEP 1: preflight
# ---------------------------------------------------------------------------------------------
function Step-Preflight {
  # 1a tools
  foreach ($t in 'git', 'terraform', 'jq', 'aws', 'bash') { [void](Resolve-Tool $t) }
  $probeRuns = (Test-StepWillRun '2') -and (-not $script:SkipProbe)
  if ($probeRuns) { [void](Resolve-Tool 'curl.exe') }
  $env:CHECKPOINT_DISABLE = '1'   # terraform version must not make an update-check call

  $r = Invoke-Native -Exe 'terraform' -ArgList @('version') -Local -Echo None
  $first = [string](@($r.Out) | Select-Object -First 1)
  $okv = ($r.ExitCode -eq 0) -and ($first -match 'v(\d+)\.(\d+)')
  if (-not $okv) { throw 'terraform version failed or was not understood' }
  if (([int]$Matches[1] -lt 1) -or ([int]$Matches[1] -eq 1 -and [int]$Matches[2] -lt 10)) {
    throw ('Terraform 1.10 or later is required (S3 lock files); found: ' + $first)
  }
  Write-Log ('  terraform: ' + $first)
  $r = Invoke-Native -Exe 'jq' -ArgList @('--version') -Local -Echo None
  if ($r.ExitCode -ne 0) { throw 'jq --version failed' }
  Write-Log ('  jq: ' + [string](@($r.Out) | Select-Object -First 1))
  $r = Invoke-Native -Exe 'bash' -ArgList @('--version') -Local -Echo None
  $first = [string](@($r.Out) | Select-Object -First 1)
  $okv = ($r.ExitCode -eq 0) -and ($first -match 'version (\d+)\.(\d+)')
  if (-not $okv) { throw 'bash --version failed or was not understood' }
  if (([int]$Matches[1] -lt 4) -or ([int]$Matches[1] -eq 4 -and [int]$Matches[2] -lt 4)) { throw ('bash 4.4 or later is required; found: ' + $first) }
  Write-Log ('  bash: ' + $first)
  $r = Invoke-Native -Exe 'aws' -ArgList @('--version') -Local -Echo None
  if ($r.ExitCode -ne 0) { throw 'aws --version failed' }
  Write-Log ('  aws: ' + (@($r.All) | Select-Object -First 1))
  if ($probeRuns) {
    $r = Invoke-Native -Exe 'curl.exe' -ArgList @('--version') -Local -Echo None
    $first = [string](@($r.Out) | Select-Object -First 1)
    $okv = ($r.ExitCode -eq 0) -and ($first -match 'curl (\d+)\.(\d+)')
    if (-not $okv) { throw 'curl.exe --version failed or was not understood' }
    if (([int]$Matches[1] -lt 7) -or ([int]$Matches[1] -eq 7 -and [int]$Matches[2] -lt 55)) { throw ('curl 7.55 or later is required for -H @file; found: ' + $first) }
    Write-Log ('  curl: ' + $first)
  }

  # 1b ambient Terraform settings that plan.sh refuses (names only)
  $bad = @(Get-ChildItem Env: | Where-Object { $_.Name -like 'TF_VAR_*' -or $_.Name -like 'TF_CLI_ARGS*' -or $_.Name -eq 'TF_WORKSPACE' } | ForEach-Object { $_.Name })
  if ($bad.Count -gt 0) { throw ('remove these environment variables first (Remove-Item Env:\<name>): ' + ($bad -join ', ')) }

  # 1c working tree under infra/terraform must be clean (plan.sh refuses otherwise)
  Assert-CleanTerraformTree 'before step 3'

  # 1d configuration from the defaults file
  $vals = Get-DefaultsValues
  $script:KeyVoyageVar = [string](Get-Prop $vals 'models.embeddingApiKeyEnvVar')
  $script:KeyAnthropicVar = [string](Get-Prop $vals 'models.generationApiKeyEnvVar')
  $script:EmbedEndpoint = [string](Get-Prop $vals 'models.embeddingEndpoint')
  if (-not $script:KeyVoyageVar -or -not $script:KeyAnthropicVar) { throw 'defaults file lacks models.embeddingApiKeyEnvVar or models.generationApiKeyEnvVar' }
  if ($script:KeyVoyageVar -ne 'VOYAGE_API_KEY' -or $script:KeyAnthropicVar -ne 'ANTHROPIC_API_KEY') {
    throw 'the defaults file names other key variables than VOYAGE_API_KEY and ANTHROPIC_API_KEY, which infra/terraform/main.tf injects; stop and ask the owners'
  }
  if (-not $script:EmbedEndpoint) { throw 'defaults file lacks models.embeddingEndpoint' }
  $fileModel = [string](Get-Prop $vals 'models.embeddingModelId')
  $fileDims = Get-Prop $vals 'models.embeddingDimensions'
  $model = $fileModel
  if (-not $model) { $model = $script:ParamModel }
  elseif ($script:ParamModel -and $script:ParamModel -ne $fileModel) { throw 'parameter -EmbeddingModelId differs from the defaults file; refusing to guess' }
  $dims = 0
  if ($null -ne $fileDims) { $dims = [int]$fileDims }
  if ($dims -eq 0) { $dims = $script:ParamDims }
  elseif ($script:ParamDims -ne 0 -and $script:ParamDims -ne $dims) { throw 'parameter -EmbeddingDimensions differs from the defaults file; refusing to guess' }
  $needCfg = $probeRuns -or (Test-StepWillRun '4')
  if ($needCfg -and (-not $model -or $dims -eq 0)) {
    throw ('scholarchain-defaults.json has no models.embeddingModelId and/or models.embeddingDimensions (modules/core Config.scala:622-623 deliberately gives them no default). ' +
      'Rerun with -EmbeddingModelId <model> -EmbeddingDimensions <n>: the Voyage model you intend to use and its output dimension (see the Voyage dashboard). The script will not guess them.')
  }
  if ($model -and $model -cnotmatch $script:ModelIdRegex) { throw 'embedding model ID has characters outside [A-Za-z0-9._:-]' }
  if ($dims -ne 0 -and ($dims -lt 1 -or $dims -gt 4096)) { throw 'embedding dimensions must be an integer 1..4096 (variables.tf)' }
  $script:Model = $model
  $script:Dims = $dims
  # generation model: never guessed; optional here, loudly warned about in step 4 and the summary
  $fileGen = [string](Get-Prop $vals 'models.generationModelId')
  $gen = $fileGen
  if (-not $gen) { $gen = $script:ParamGen }
  elseif ($script:ParamGen -and $script:ParamGen -ne $fileGen) { throw 'parameter -GenerationModelId differs from the defaults file; refusing to guess' }
  if ($gen -and $gen -cnotmatch $script:ModelIdRegex) { throw 'generation model ID has characters outside [A-Za-z0-9._:-]' }
  $script:GenModel = $gen
  Write-Log ('  embedding model: {0}; dimensions: {1}; distance metric: {2}; key variables: {3}, {4}' -f $model, $dims, $script:Metric, $script:KeyVoyageVar, $script:KeyAnthropicVar)
  if ($gen) { Write-Log ('  generation model: ' + $gen) } else { Write-Log '  generation model: not given (see the WARN in step 4)' 'WARN' }

  # 1e key variables present (lengths only) and registered for redaction
  $needVoyage = ($probeRuns) -or ((Test-StepWillRun '5') -and (-not $script:SkipSecrets))
  $needAnthropic = (Test-StepWillRun '5') -and (-not $script:SkipSecrets)
  foreach ($pair in @(@($script:KeyVoyageVar, $needVoyage), @($script:KeyAnthropicVar, $needAnthropic))) {
    $n = [string]$pair[0]
    $v = [Environment]::GetEnvironmentVariable($n)
    if ($v) {
      Add-SecretValue $v
      Write-Log ('  {0} set, length {1}' -f $n, $v.Length)
    } elseif ($pair[1]) {
      throw ($n + ' is MISSING in this PowerShell window (a new window does not inherit it). Set it in this window; never type it into a file.')
    } else {
      Write-Log ('  {0} not needed for the chosen switches' -f $n)
    }
  }
  foreach ($extra in 'SCHOLARCHAIN_API_TOKEN', 'AWS_SECRET_ACCESS_KEY', 'AWS_SESSION_TOKEN', 'AWS_ACCESS_KEY_ID', 'SCHOLARCHAIN_GITHUB_READONLY_PAT') {
    Add-SecretValue ([Environment]::GetEnvironmentVariable($extra))
  }

  # 1f session setup and identity
  $env:AWS_REGION = $script:Region
  $env:AWS_DEFAULT_REGION = $script:Region
  $env:AWS_PAGER = ''
  if ($script:DryRun) {
    $script:Acct = '123456789012'
    Write-Log 'DRYRUN would run: aws sts get-caller-identity --query Account --output text (a dummy account ID is used)'
  } else {
    $r = Invoke-Aws @('sts', 'get-caller-identity', '--query', 'Account', '--output', 'text') -Echo None
    $acct = ([string](@($r.Out) | Select-Object -First 1)).Trim()
    if ($r.ExitCode -ne 0 -or $acct -notmatch '^[0-9]{12}$') { throw 'aws sts get-caller-identity failed (credentials or profile?); stop and fix your AWS profile first' }
    $script:Acct = $acct
    Add-SecretValue $acct   # exact-value redaction of the account ID from now on
    Write-Log '  AWS identity resolved (account ID not printed)'
  }
  Set-Outcome 'PASS' 'tools, clean tree, key variables, identity and derived config are in place'
}

function Assert-CleanTerraformTree {
  param([string]$When)
  $r = Invoke-Native -Exe 'git' -ArgList @('status', '--porcelain', '--untracked-files=normal', '--', 'infra/terraform') -Local -Echo None
  if ($r.ExitCode -ne 0) { throw 'git status failed' }
  $dirty = @($r.Out | Where-Object { $_ })
  if ($dirty.Count -gt 0) {
    foreach ($d in $dirty) { Write-Log ('  dirty: ' + $d) 'WARN' }
    if (($dirty -join ' ') -match '\.terraform\.lock\.hcl') {
      Write-Log '  note: .terraform.lock.hcl changed. The human records the platforms once and commits the result:' 'WARN'
      Write-Log '    terraform -chdir=infra/terraform providers lock -platform=windows_amd64 -platform=linux_amd64 -platform=darwin_amd64 -platform=darwin_arm64' 'WARN'
    }
    throw ('uncommitted changes under infra/terraform ' + $When + ' (plan.sh would refuse); commit or revert them yourself')
  }
}

# ---------------------------------------------------------------------------------------------
# STEP 2: Voyage probe
# ---------------------------------------------------------------------------------------------
function Step-VoyageProbe {
  if ($script:SkipProbe) {
    Write-Log 'WARN: with -SkipProbe the embedding dimensions were NOT checked against the model. A wrong value forces all five S3 Vectors indexes to be replaced later.' 'WARN'
    Set-Outcome 'SKIP' 'requested with -SkipProbe; dimensions NOT verified against the model'
    return
  }
  $u = [Uri]$script:EmbedEndpoint
  if ($u.Scheme -ne 'https' -or $u.Host -ne 'api.voyageai.com') {
    throw 'the configured embedding endpoint is not https://api.voyageai.com; this repository allows only that host (Config.scala host allowlist)'
  }
  $bodyText = '{"input":["hello"],"model":"' + $script:Model + '"}'
  Write-Log ('  CALL: POST {0} with one input string and model {1} (model-provider call, made by your own run and your own key; the key goes in a header file, never on the command line)' -f $script:EmbedEndpoint, $script:Model)
  if ($script:DryRun) {
    Write-Log 'DRYRUN would write a header file and a body file in the private temp directory, run curl.exe with -H @headerfile and --data-binary @bodyfile, then delete both and the response file'
    Write-Log ('DRYRUN would run: curl.exe --silent --show-error --max-time 30 -o <response file> -w %{{http_code}} -X POST {0} -H @<header file> -H "Content-Type: application/json" --data-binary @<body file>' -f $script:EmbedEndpoint)
    Set-Outcome 'PASS' 'dry run: probe not made'
    return
  }
  Initialize-PrivateDir $script:Tmp
  $h = Join-Path $script:Tmp 'probe.hdr'
  $b = Join-Path $script:Tmp 'probe.json'
  $o = Join-Path $script:Tmp 'probe.out'
  try {
    [IO.File]::WriteAllText($h, 'Authorization: Bearer ' + [Environment]::GetEnvironmentVariable($script:KeyVoyageVar), $script:Utf8NoBom)
    [IO.File]::WriteAllText($b, $bodyText, $script:Utf8NoBom)
    $r = Invoke-Native -Exe 'curl.exe' -ArgList @('--silent', '--show-error', '--max-time', '30', '-o', $o, '-w', '%{http_code}', '-X', 'POST', $script:EmbedEndpoint,
      '-H', ('@' + $h), '-H', 'Content-Type: application/json', '--data-binary', ('@' + $b)) -Echo None
    $codeText = [string](@($r.Out) | Where-Object { $_ -match '^[0-9]{3}$' } | Select-Object -Last 1)
    if ($r.ExitCode -ne 0 -or -not $codeText) { throw ('the probe could not complete (curl exit ' + $r.ExitCode + '): a network or TLS problem on your side') }
    $code = [int]$codeText
    if ($code -eq 401 -or $code -eq 403) {
      throw ('HTTP ' + $code + ' from api.voyageai.com: the key is not valid at this host. It may need another host (for example ai.mongodb.com), which this repository does not support: ' +
        'Config.scala allows only api.voyageai.com (lines 651-652 and 1283-1288), so widening it is a code change by the owners, not a setting. STOPPING.')
    }
    if ($code -lt 200 -or $code -gt 299) { throw ('HTTP ' + $code + ' from api.voyageai.com (not 2xx); response body deliberately not printed. STOPPING.') }
    $json = [IO.File]::ReadAllText($o, $script:Utf8NoBom) | ConvertFrom-Json
    $data = Get-Prop $json 'data'
    if ($null -eq $data) { throw 'HTTP 2xx but the response has no data array' }
    $emb = Get-Prop (@($data)[0]) 'embedding'
    if ($null -eq $emb) { throw 'HTTP 2xx but data[0] has no embedding' }
    $len = @($emb).Count
    Write-Log ('  PROBE OK: HTTP {0}; embedding vector length {1}; model {2}' -f $code, $len, $script:Model)
    if ($len -ne $script:Dims) {
      throw ('the embedding vector length is ' + $len + ' but embedding_dimensions would be ' + $script:Dims + '; changing it after the first deployment replaces all five vector indexes. Rerun with the matching -EmbeddingDimensions. STOPPING.')
    }
    Set-Outcome 'PASS' ('HTTP {0}, vector length {1}, model {2}' -f $code, $len, $script:Model)
  } finally {
    Remove-Quietly @($h, $b, $o)
  }
}

# ---------------------------------------------------------------------------------------------
# STEP 3: state bucket, backend file, init
# ---------------------------------------------------------------------------------------------
function Test-TlsPolicyMatches {
  param([string]$PolicyText, [string]$Bucket)
  try { $p = $PolicyText | ConvertFrom-Json } catch { return $false }
  $st = @(Get-Prop $p 'Statement')
  if ($st.Count -ne 1) { return $false }
  $s = $st[0]
  if ([string](Get-Prop $s 'Effect') -ne 'Deny') { return $false }
  $princ = Get-Prop $s 'Principal'
  $okP = $false
  if ($princ -is [string]) { $okP = ($princ -eq '*') }
  elseif ($null -ne $princ) { $okP = (@(Get-Prop $princ 'AWS') -contains '*') }
  if (-not $okP) { return $false }
  $act = @(Get-Prop $s 'Action')
  if ($act.Count -ne 1 -or [string]$act[0] -ne 's3:*') { return $false }
  $res = @(Get-Prop $s 'Resource') | Sort-Object
  $want = @(('arn:aws:s3:::' + $Bucket), ('arn:aws:s3:::' + $Bucket + '/*')) | Sort-Object
  if (($res -join '|') -ne ($want -join '|')) { return $false }
  $cond = Get-Prop $s 'Condition'
  $cb = Get-Prop $cond 'Bool'
  $sec = Get-Prop $cb 'aws:SecureTransport'
  if ($null -eq $sec -or ([string]$sec).ToLowerInvariant() -ne 'false') { return $false }
  return $true
}

function Get-BucketVersioning {
  $r = Invoke-Aws @('s3api', 'get-bucket-versioning', '--bucket', $script:Bucket, '--query', 'Status', '--output', 'text')
  if ($r.DryRun) { return '' }
  if ($r.ExitCode -ne 0) { throw ('get-bucket-versioning failed: ' + (Get-AllText $r)) }
  return ([string](@($r.Out) | Select-Object -First 1)).Trim()
}

function Test-PublicAccessBlockComplete {
  # returns $true, $false (present but incomplete) or $null (none configured / dry run)
  $r = Invoke-Aws @('s3api', 'get-public-access-block', '--bucket', $script:Bucket, '--query', 'PublicAccessBlockConfiguration', '--output', 'json')
  if ($r.DryRun) { return $null }
  if ($r.ExitCode -ne 0) {
    if ((Get-AllText $r) -match 'NoSuchPublicAccessBlockConfiguration') { return $null }
    throw ('get-public-access-block failed: ' + (Get-AllText $r))
  }
  $c = (@($r.Out) -join "`n") | ConvertFrom-Json
  foreach ($k in 'BlockPublicAcls', 'IgnorePublicAcls', 'BlockPublicPolicy', 'RestrictPublicBuckets') {
    if ((Get-Prop $c $k) -ne $true) { return $false }
  }
  return $true
}

function Step-StateBucket {
  $script:Bucket = 'scholarchain-tfstate-' + $script:Acct + '-use2'
  $b = $script:Bucket
  Write-Log ('  state bucket: ' + $b)
  Initialize-PrivateDir $script:Priv
  Initialize-PrivateDir $script:Tmp

  # --- read first ---
  $exists = $false
  $r = Invoke-Aws @('s3api', 'head-bucket', '--bucket', $b)
  if ($r.DryRun) { $exists = $false }
  elseif ($r.ExitCode -eq 0) { $exists = $true }
  elseif ((Get-AllText $r) -match '404|Not Found|NoSuchBucket') { $exists = $false }
  else { throw ('head-bucket failed: ' + (Get-AllText $r) + ' (403 usually means the name belongs to another account or you lack S3 access; stop)') }
  $did = New-Object System.Collections.ArrayList

  if (-not $exists) {
    $r = Invoke-Aws @('s3api', 'create-bucket', '--bucket', $b, '--create-bucket-configuration', ('LocationConstraint=' + $script:Region))
    if (-not $r.DryRun -and $r.ExitCode -ne 0) { throw ('create-bucket failed: ' + (Get-AllText $r)) }
    [void]$did.Add('create-bucket')
  } else {
    Write-Log '  bucket exists: only the missing settings are set'
  }

  # versioning
  if ((Get-BucketVersioning) -ne 'Enabled') {
    $r = Invoke-Aws @('s3api', 'put-bucket-versioning', '--bucket', $b, '--versioning-configuration', 'Status=Enabled')
    if (-not $r.DryRun -and $r.ExitCode -ne 0) { throw ('put-bucket-versioning failed: ' + (Get-AllText $r)) }
    [void]$did.Add('versioning')
  }

  # default encryption
  $encOk = $false
  $r = Invoke-Aws @('s3api', 'get-bucket-encryption', '--bucket', $b, '--query', 'ServerSideEncryptionConfiguration.Rules[0].ApplyServerSideEncryptionByDefault.SSEAlgorithm', '--output', 'text')
  if ($r.DryRun) { $encOk = $false }
  elseif ($r.ExitCode -eq 0) { $encOk = ([string](@($r.Out) | Select-Object -First 1)).Trim() -in @('AES256', 'aws:kms', 'aws:kms:dsse') }
  elseif ((Get-AllText $r) -notmatch 'ServerSideEncryptionConfigurationNotFoundError') { throw ('get-bucket-encryption failed: ' + (Get-AllText $r)) }
  if (-not $encOk) {
    $r = Invoke-Aws @('s3api', 'put-bucket-encryption', '--bucket', $b, '--server-side-encryption-configuration', 'Rules=[{ApplyServerSideEncryptionByDefault={SSEAlgorithm=AES256}}]')
    if (-not $r.DryRun -and $r.ExitCode -ne 0) { throw ('put-bucket-encryption failed: ' + (Get-AllText $r)) }
    [void]$did.Add('encryption')
  }

  # public access block (only ever tightened to all four true)
  $pab = Test-PublicAccessBlockComplete
  if ($pab -ne $true) {
    $r = Invoke-Aws @('s3api', 'put-public-access-block', '--bucket', $b, '--public-access-block-configuration', 'BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true')
    if (-not $r.DryRun -and $r.ExitCode -ne 0) { throw ('put-public-access-block failed: ' + (Get-AllText $r)) }
    [void]$did.Add('public-access-block')
  }

  # TLS-only bucket policy: never overwrite an existing one
  $r = Invoke-Aws @('s3api', 'get-bucket-policy', '--bucket', $b, '--query', 'Policy', '--output', 'text')
  $needPolicy = $false
  if ($r.DryRun) { $needPolicy = $true }
  elseif ($r.ExitCode -eq 0) {
    $existing = (@($r.Out) -join "`n")
    if (Test-TlsPolicyMatches $existing $b) { Write-Log '  bucket policy already is the TLS-only policy: skipped' }
    else { throw 'the state bucket already has a bucket policy that differs from the TLS-only policy; it is NOT overwritten. Compare it yourself (aws s3api get-bucket-policy) and decide; nothing further was changed by this step after this point.' }
  }
  elseif ((Get-AllText $r) -match 'NoSuchBucketPolicy') { $needPolicy = $true }
  else { throw ('get-bucket-policy failed: ' + (Get-AllText $r)) }
  if ($needPolicy) {
    $pol = '{"Version":"2012-10-17","Statement":[{"Sid":"DenyInsecureTransport","Effect":"Deny","Principal":"*","Action":"s3:*","Resource":["arn:aws:s3:::' + $b + '","arn:aws:s3:::' + $b + '/*"],"Condition":{"Bool":{"aws:SecureTransport":"false"}}}]}'
    $pf = Join-Path $script:Tmp 'tls-policy.json'
    if ($script:DryRun) {
      Write-Log ('DRYRUN would write the TLS-only policy to a temp file and run: aws s3api put-bucket-policy --bucket {0} --policy file://<temp file> --region {1}' -f $b, $script:Region)
    } else {
      try {
        [IO.File]::WriteAllText($pf, $pol, $script:Utf8NoBom)
        $r = Invoke-Aws @('s3api', 'put-bucket-policy', '--bucket', $b, '--policy', ('file://' + (ConvertTo-ForwardSlash $pf)))
        if ($r.ExitCode -ne 0) { throw ('put-bucket-policy failed: ' + (Get-AllText $r)) }
      } finally { Remove-Quietly @($pf) }
    }
    [void]$did.Add('bucket-policy')
  }

  # verify (read-only)
  [void](Invoke-Aws @('s3api', 'head-bucket', '--bucket', $b))
  if (-not $script:DryRun) {
    if ((Get-BucketVersioning) -ne 'Enabled') { throw 'verification failed: versioning is not Enabled' }
    if ((Test-PublicAccessBlockComplete) -ne $true) { throw 'verification failed: public access block is not fully on' }
  }

  # backend file
  $be = 'bucket       = "' + $b + '"' + "`n" +
  'key          = "scholarchain/dev/terraform.tfstate"' + "`n" +
  'region       = "' + $script:Region + '"' + "`n" +
  'encrypt      = true' + "`n" +
  'use_lockfile = true' + "`n"
  $skipBackend = $false
  if ((-not $script:DryRun) -and (Test-Path -LiteralPath $script:BackendPath)) {
    $cur = [IO.File]::ReadAllText($script:BackendPath, $script:Utf8NoBom) -replace "`r`n", "`n"
    if ($cur -eq $be) { $skipBackend = $true; Write-Log '  backend file already has exactly this content: not rewritten' }
    elseif (-not $script:Force) { throw ('the backend file already exists with different content: ' + $script:BackendPath + '. Rerun with -Force to replace it, or move it aside.') }
  }
  if (-not $skipBackend) {
    Save-TextFile $script:BackendPath $be
    [void]$did.Add('backend-file')
  }
  $env:SCHOLARCHAIN_BACKEND_CONFIG = (ConvertTo-ForwardSlash $script:BackendPath)
  Write-Log '  SCHOLARCHAIN_BACKEND_CONFIG set for this session'

  # init through the repo's own helper (scripts/deploy/lib/common.sh sc_tf_init: init -reconfigure, default workspace)
  $r = Invoke-Native -Exe 'bash' -ArgList @('-c', 'set -euo pipefail; source scripts/deploy/lib/common.sh; sc_tf_init dev') -Echo All
  if (-not $r.DryRun -and $r.ExitCode -ne 0) { throw 'terraform init through scripts/deploy/lib/common.sh failed (output above)' }
  Assert-CleanTerraformTree 'after terraform init'
  $what = 'nothing missing; bucket and settings already in place'
  if ($did.Count -gt 0) { $what = 'set: ' + ($did -join ', ') }
  Set-Outcome 'PASS' ($what + '; init done; infra/terraform still clean')
}

# ---------------------------------------------------------------------------------------------
# STEP 4: dev.local.tfvars
# ---------------------------------------------------------------------------------------------
function ConvertFrom-NeptuneVersionJson {
  # Parses the full text of `aws neptune describe-db-engine-versions --output json` (an object with a
  # DBEngineVersions array, pretty-printed over many lines). The text is parsed as ONE string and the array is
  # read from the property, so Windows PowerShell 5.1 pipeline behavior cannot collapse the array into one item.
  param([string]$Text)
  $doc = ConvertFrom-Json -InputObject $Text
  $arr = Get-Prop $doc 'DBEngineVersions'
  if ($null -eq $arr) { throw 'the describe-db-engine-versions output has no DBEngineVersions property' }
  return @($arr)   # callers wrap the call in @() again; the function output is unrolled by design
}

function Select-NeptuneEngineVersion {
  # Pure. Items: objects with EngineVersion and DBParameterGroupFamily. Requested: '' for the latest
  # $script:NeptunePreferredLine release (never 1.5.x), or an exact version that must be in the list.
  param($Items, [string]$Requested = '')
  $cands = New-Object System.Collections.ArrayList
  $skipped = 0
  foreach ($it in @($Items)) {
    $v = [string](Get-Prop $it 'EngineVersion')
    $f = [string](Get-Prop $it 'DBParameterGroupFamily')
    if ($v -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$') { $skipped++; continue }
    if ($f -cnotmatch '^neptune[0-9]+(\.[0-9]+)*$') { $skipped++; continue }
    $ver = $null
    try { $ver = [Version]$v } catch { $skipped++; continue }
    if ($ver -lt [Version]'1.2.0.1') { continue }   # variables.tf validation: four parts, at least 1.2.0.1
    [void]$cands.Add([pscustomobject]@{ Version = $v; Ver = $ver; Family = $f })
  }
  $sorted = @($cands.ToArray() | Sort-Object -Property Ver -Descending)
  $newest = (@($sorted | Select-Object -First 5 | ForEach-Object { $_.Version + ' ' + $_.Family }) -join '; ')
  if (-not $newest) { $newest = '(none usable)' }
  if ($cands.Count -eq 0) { throw ('describe-db-engine-versions returned no usable Neptune engine versions (' + $skipped + ' skipped as malformed)') }
  $pick = $null
  if ($Requested) {
    $pick = @($sorted | Where-Object { $_.Version -ceq $Requested }) | Select-Object -First 1
    if ($null -eq $pick) { throw ('the requested Neptune engine version ' + $Requested + ' is not in the returned list. Five newest available (EngineVersion family): ' + $newest) }
  } else {
    $line = $script:NeptunePreferredLine
    $pick = @($sorted | Where-Object { ('{0}.{1}' -f $_.Ver.Major, $_.Ver.Minor) -ceq $line }) | Select-Object -First 1
    if ($null -eq $pick) { throw ('no Neptune engine version on the ' + $line + '.x line was returned (1.5.x is never picked automatically; pass -NeptuneEngineVersion to choose one). Five newest available (EngineVersion family): ' + $newest) }
  }
  return [pscustomobject]@{ Version = $pick.Version; Family = $pick.Family; Considered = $cands.Count; Skipped = $skipped }
}

function Get-DryRunNeptuneJson {
  # canned text in the shape aws prints, used only by -DryRun (no aws call is made)
  return @'
{
  "DBEngineVersions": [
    { "Engine": "neptune", "EngineVersion": "1.4.7.1", "DBParameterGroupFamily": "neptune1.4" },
    { "Engine": "neptune", "EngineVersion": "1.4.8.0", "DBParameterGroupFamily": "neptune1.4" },
    { "Engine": "neptune", "EngineVersion": "1.4.8.1", "DBParameterGroupFamily": "neptune1.4" },
    { "Engine": "neptune", "EngineVersion": "1.5.0.0", "DBParameterGroupFamily": "neptune1.5" },
    { "Engine": "neptune", "EngineVersion": "1.5.0.1", "DBParameterGroupFamily": "neptune1.5" }
  ]
}
'@
}

function Select-NeptuneEngine {
  param([string]$Requested = '')
  $r = Invoke-Aws @('neptune', 'describe-db-engine-versions', '--engine', 'neptune', '--output', 'json') -Echo None
  $note = ''
  if ($r.DryRun) {
    $text = Get-DryRunNeptuneJson
    $note = ' (DRYRUN: canned list, not from AWS; never written)'
  } else {
    if ($r.ExitCode -ne 0) { throw ('describe-db-engine-versions failed: ' + (Get-AllText $r)) }
    $text = (@($r.Out) -join "`n")
  }
  $items = @(ConvertFrom-NeptuneVersionJson $text)
  if ($r.DryRun -and $Requested -and -not (@($items | Where-Object { (Get-Prop $_ 'EngineVersion') -ceq $Requested }))) {
    # DRYRUN only: the canned list is not AWS's list, so a well-formed requested version is not checked for membership
    if ($Requested -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$' -or [Version]$Requested -lt [Version]'1.2.0.1') { throw ('the requested Neptune engine version ' + $Requested + ' is not four numeric parts of at least 1.2.0.1') }
    $mj = ([Version]$Requested)
    $sel = [pscustomobject]@{ Version = $Requested; Family = ('neptune{0}.{1}' -f $mj.Major, $mj.Minor); Considered = @($items).Count; Skipped = 0 }
    $note = ' (DRYRUN: requested version not checked against the canned list; family derived, not from AWS; never written)'
  } else {
    $sel = Select-NeptuneEngineVersion -Items $items -Requested $Requested
  }
  $script:NeptuneVersion = $sel.Version
  $script:NeptuneFamily = $sel.Family
  $how = ('latest {0}.x' -f $script:NeptunePreferredLine)
  if ($Requested) { $how = 'requested with -NeptuneEngineVersion' }
  $script:NeptuneSource = $how
  Write-Log ('  chose Neptune engine {0} with parameter group family {1} ({2}; {3} usable of {4} returned, {5} skipped as malformed, numeric compare){6}' -f $sel.Version, $sel.Family, $how, $sel.Considered, @($items).Count, $sel.Skipped, $note)
}

function Format-TfLine {
  param([string]$Key, [string]$Value)
  return ('{0,-30} = {1}' -f $Key, $Value)
}

function New-TfvarsPairs {
  $m = $script:Mail
  $p = [ordered]@{}
  $p['allowed_account_ids'] = '["' + $script:Acct + '"]'
  $p['neptune_engine_version'] = '"' + $script:NeptuneVersion + '"'
  $p['neptune_parameter_group_family'] = '"' + $script:NeptuneFamily + '"'
  $p['embedding_dimensions'] = [string]$script:Dims
  $p['vector_distance_metric'] = '"' + $script:Metric + '"'
  $p['embedding_model_id'] = '"' + $script:Model + '"'
  if ($script:GenModel) { $p['generation_model_id'] = '"' + $script:GenModel + '"' }
  $p['budget_notification_emails'] = '["' + $m + '"]'
  $p['alarm_emails'] = '["' + $m + '"]'
  return $p
}

function New-TfvarsText {
  $p = New-TfvarsPairs
  $lines = New-Object System.Collections.ArrayList
  [void]$lines.Add('# Human-local dev values written by scripts/deploy/run-prep.ps1. No secrets: account ID, engine and')
  [void]$lines.Add('# vector settings, notification addresses. Keep outside the repository.')
  foreach ($k in $p.Keys) {
    if ($k -eq 'neptune_engine_version' -or $k -eq 'budget_notification_emails') { [void]$lines.Add('') }
    [void]$lines.Add((Format-TfLine $k $p[$k]))
  }
  [void]$lines.Add('')
  [void]$lines.Add('# Left out on purpose (added later): image_tag (passed by the deploy scripts), services_graph_run_id,')
  [void]$lines.Add('# ingress_certificate_arn and ingress_allowed_cidr (the Experiment D overlay adds the last two).')
  [void]$lines.Add('')
  return ($lines.ToArray() -join "`n")
}

function Get-TfvarsString {
  param([string]$Text, [string]$Key)
  $mm = [regex]::Match($Text, '(?m)^[ \t]*' + [regex]::Escape($Key) + '[ \t]*=[ \t]*"([^"]*)"')
  if ($mm.Success) { return $mm.Groups[1].Value }
  return ''
}

function Get-TfvarsRaw {
  # the value text after "key =" (trimmed), or $null if the key is absent. Refuses duplicates and
  # multi-line array values for a key, instead of mangling them.
  param([string]$Text, [string]$Key)
  $ms = [regex]::Matches($Text, '(?m)^[ \t]*' + [regex]::Escape($Key) + '[ \t]*=[ \t]*(.*?)[ \t]*$')
  if ($ms.Count -eq 0) { return $null }
  if ($ms.Count -gt 1) { throw ('the local tfvars has ' + $ms.Count + ' lines for ' + $Key + '; fix it by hand (Terraform rejects duplicate keys)') }
  $v = $ms[0].Groups[1].Value
  if ($v.StartsWith('[') -and -not $v.Contains(']')) { throw ('the local tfvars has a multi-line value for ' + $Key + '; this script will not edit it. Edit the file by hand.') }
  return $v
}

function Merge-Tfvars {
  # Replaces only the generated keys; every other line (hand-added keys, comments, ARN lines) is kept.
  param([string]$Current, $Pairs)
  $out = $Current -replace "`r`n", "`n"
  $added = New-Object System.Collections.ArrayList
  foreach ($k in $Pairs.Keys) {
    $line = Format-TfLine $k $Pairs[$k]
    $rx = '(?m)^[ \t]*' + [regex]::Escape($k) + '[ \t]*=.*$'
    $n = [regex]::Matches($out, $rx).Count
    if ($n -gt 1) { throw ('the local tfvars has ' + $n + ' lines for ' + $k + '; fix it by hand (Terraform rejects duplicate keys)') }
    if ($n -eq 1 -and $k -eq 'alarm_emails') { [void](Get-TfvarsRaw $out $k); continue }   # keep a hand-set value; still refuses multi-line
    if ($n -eq 1) {
      [void](Get-TfvarsRaw $out $k)   # refuses a multi-line value

      $ev = [System.Text.RegularExpressions.MatchEvaluator] { param($mt) $line }
      $out = [regex]::Replace($out, $rx, $ev)
    } else {
      [void]$added.Add($line)
    }
  }
  if ($added.Count -gt 0) {
    if (-not $out.EndsWith("`n")) { $out += "`n" }
    $out += "`n# added by scripts/deploy/run-prep.ps1`n" + ($added.ToArray() -join "`n") + "`n"
  }
  return $out
}

function Step-LocalTfvars {
  Read-NotifyEmail   # asked here, just before the only step that writes it
  $exists = (-not $script:DryRun) -and (Test-Path -LiteralPath $script:TfvarsPath)
  $cur = ''
  if ($exists) { $cur = [IO.File]::ReadAllText($script:TfvarsPath, $script:Utf8NoBom) -replace "`r`n", "`n" }
  # keep the engine already chosen in an existing file, so a rerun never silently moves the Neptune version
  $keepV = Get-TfvarsString $cur 'neptune_engine_version'
  $keepF = Get-TfvarsString $cur 'neptune_parameter_group_family'
  if (($keepV -and -not $keepF) -or ($keepF -and -not $keepV)) {
    throw ('the existing local tfvars has only one of neptune_engine_version and neptune_parameter_group_family; set both (a matching pair) or remove both by hand: ' + $script:TfvarsPath)
  }
  if ($keepV -and $keepF) {
    $okV = ($keepV -cmatch '^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$')
    if ($okV) { try { $okV = ([Version]$keepV -ge [Version]'1.2.0.1') } catch { $okV = $false } }
    if (-not $okV) { throw ('the kept neptune_engine_version "' + $keepV + '" in the local tfvars is not four numeric parts of at least 1.2.0.1') }
    if ($keepF -cnotmatch '^neptune[0-9]+(\.[0-9]+)*$') { throw ('the kept neptune_parameter_group_family "' + $keepF + '" in the local tfvars does not match neptune<N>[.<M>]') }
  }
  if ($keepV -and $keepF -and (-not $script:ParamNeptune -or $script:ParamNeptune -ceq $keepV)) {
    $script:NeptuneVersion = $keepV
    $script:NeptuneFamily = $keepF
    $script:NeptuneSource = 'kept from the existing local tfvars'
    Write-Log '  keeping the Neptune engine version and family already in the local tfvars'
  } else {
    if ($keepV -and $script:ParamNeptune) {
      Write-Log ('  note: -NeptuneEngineVersion {0} wins over the {1} kept in the existing local tfvars; the file will differ, so this needs -Force (merge)' -f $script:ParamNeptune, $keepV) 'WARN'
    }
    Select-NeptuneEngine $script:ParamNeptune
  }
  if (-not $script:GenModel) {
    Write-Log '!!!! WARN: generation_model_id is NOT set (no -GenerationModelId, none in the defaults file; Config.scala has no default). !!!!' 'WARN'
    Write-Log '!!!! This plan passes without it, but a DEPLOYING plan (image_tag set) will need it. Add generation_model_id to the local tfvars or rerun with -GenerationModelId. !!!!' 'WARN'
  }
  $pairs = New-TfvarsPairs
  $text = New-TfvarsText
  if (Test-PlaceholderLine $text) { throw 'internal check: the generated tfvars would contain a template placeholder' }
  $state = 'written'
  $toWrite = $text
  if ($exists) {
    # compare only the keys this script generates; hand-added keys and ARN lines are ignored
    $same = $true
    foreach ($k in $pairs.Keys) {
      $raw = Get-TfvarsRaw $cur $k
      if ($null -eq $raw) { $same = $false; continue }
      if ($k -eq 'alarm_emails') { continue }   # a hand-set alarm_emails is kept as it is
      if ($raw -ne $pairs[$k]) { $same = $false }
    }
    if ($same) {
      $state = 'already written'
    } elseif (-not $script:Force) {
      throw ('the local tfvars file already exists and differs from the generated text: ' + $script:TfvarsPath + '. It is not overwritten. Rerun with -Force to MERGE (only the keys this script generates are replaced; hand-added keys such as services_graph_run_id and the secret ARN lines are kept), or move the file aside.')
    } else {
      $toWrite = Merge-Tfvars $cur $pairs
      $state = 'merged (generated keys replaced, other keys kept)'
      if ($toWrite -eq $cur) { $state = 'already written' }
      elseif (Test-PlaceholderLine $toWrite) { throw 'the merged tfvars would contain a template placeholder (an uncommented line with <...>); fix the file by hand' }
    }
  }
  if ($state -eq 'already written') {
    Write-Log '  the local tfvars already holds the generated values: not rewritten'
  } else {
    Save-TextFile $script:TfvarsPath $toWrite
  }
  $env:SCHOLARCHAIN_LOCAL_TFVARS = (ConvertTo-ForwardSlash $script:TfvarsPath)
  Write-Log '  SCHOLARCHAIN_LOCAL_TFVARS set for this session'
  # the repo's own validator: required keys, no placeholder (common.sh:224)
  $r = Invoke-Native -Exe 'bash' -ArgList @('-c', 'set -euo pipefail; source scripts/deploy/lib/common.sh; sc_local_tfvars dev >/dev/null; echo local-tfvars-ok') -Echo All
  if (-not $r.DryRun -and $r.ExitCode -ne 0) { throw 'common.sh sc_local_tfvars rejected the file (output above)' }
  $gw = ''
  if (-not $script:GenModel) { $gw = '; WARN generation_model_id not set (a deploying plan needs it)' }
  Set-Outcome 'PASS' (('{0}, validated by common.sh; Neptune {1} / {2} ({5}); dimensions {3}; metric {4}' -f $state, $script:NeptuneVersion, $script:NeptuneFamily, $script:Dims, $script:Metric, $script:NeptuneSource) + $gw)
}

# ---------------------------------------------------------------------------------------------
# STEP 5: secrets
# ---------------------------------------------------------------------------------------------
function Get-SecretState {
  # returns @{ Exists = bool; Arn = string }
  param([string]$Name)
  $r = Invoke-Aws @('secretsmanager', 'describe-secret', '--secret-id', $Name, '--output', 'json') -Echo None
  if ($r.DryRun) { return @{ Exists = $false; Arn = '' } }
  if ($r.ExitCode -eq 0) {
    $j = ConvertFrom-Json -InputObject (@($r.Out) -join "`n")
    if ($null -ne (Get-Prop $j 'DeletedDate')) { throw ('secret ' + $Name + ' is scheduled for deletion; it cannot be reused until restored or purged. Decide yourself; nothing was created.') }
    $arn = [string](Get-Prop $j 'ARN')
    if ($arn -cnotmatch $script:SecretArnRegex) { throw ('describe-secret returned an ARN of an unexpected shape for ' + $Name) }
    return @{ Exists = $true; Arn = $arn }
  }
  if ((Get-AllText $r) -match 'ResourceNotFoundException') { return @{ Exists = $false; Arn = '' } }
  throw ('describe-secret failed for ' + $Name + ': ' + (Get-AllText $r))
}

function New-SecretFromValue {
  param([string]$Name, [string]$Value)
  if ($script:DryRun) {
    Write-Log ('DRYRUN would write the value to a temp file (no trailing newline), run: aws secretsmanager create-secret --name {0} --secret-string file://<temp file> --region {1} --query ARN --output text, and the temp file is cleaned up in a finally block' -f $Name, $script:Region)
    return ''
  }
  $f = Join-Path $script:Tmp ('secret-' + ($Name -replace '/', '_') + '.tmp')
  try {
    [IO.File]::WriteAllText($f, $Value, $script:Utf8NoBom)
    $r = Invoke-Aws @('secretsmanager', 'create-secret', '--name', $Name, '--secret-string', ('file://' + (ConvertTo-ForwardSlash $f)), '--query', 'ARN', '--output', 'text') -Echo None
    if ($r.ExitCode -ne 0) { throw ('create-secret failed for ' + $Name + ': ' + (Get-AllText $r)) }
    $arn = ([string](@($r.Out) | Where-Object { $_ -match '^arn:' } | Select-Object -First 1)).Trim()
    if ($arn -cnotmatch $script:SecretArnRegex) { throw ('create-secret for ' + $Name + ' returned no full ARN') }
    return $arn
  } finally {
    Remove-Quietly @($f)
  }
}

function New-RandomToken {
  $bytes = New-Object byte[] 32
  $rng = New-Object System.Security.Cryptography.RNGCryptoServiceProvider
  try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
  return (-join ($bytes | ForEach-Object { $_.ToString('x2') }))   # 64 hex characters, URL-safe, above the 16-character smoke-test minimum
}

function Add-SecretArnsToTfvars {
  param([hashtable]$Arns)
  $map = [ordered]@{
    voyage_api_key_secret_arn    = $Arns.Voyage
    anthropic_api_key_secret_arn = $Arns.Anthropic
    api_token_secret_arn         = $Arns.Token
  }
  if ($script:DryRun) {
    Write-Log 'DRYRUN would append voyage_api_key_secret_arn, anthropic_api_key_secret_arn and api_token_secret_arn to the local tfvars once (after checking for existing keys)'
    return
  }
  $cur = [IO.File]::ReadAllText($script:TfvarsPath, $script:Utf8NoBom)
  $present = 0
  foreach ($k in $map.Keys) {
    $mm = [regex]::Match($cur, '(?m)^[ \t]*' + $k + '[ \t]*=[ \t]*"([^"]*)"')
    if ($mm.Success) {
      if ($mm.Groups[1].Value -ne $map[$k]) { throw ('the local tfvars already has a different value for ' + $k + '; fix it by hand') }
      $present++
    } elseif ($cur -match ('(?m)^[ \t]*' + $k + '[ \t]*=')) {
      throw ('the local tfvars already has a non-standard line for ' + $k + '; fix it by hand')
    }
  }
  if ($present -eq 3) { Write-Log '  the three secret ARN keys are already in the local tfvars: nothing appended'; return }
  if ($present -ne 0) { throw 'only some of the secret ARN keys are in the local tfvars; fix it by hand (appending would duplicate keys, which Terraform rejects)' }
  $block = "`n" + 'voyage_api_key_secret_arn    = "' + $Arns.Voyage + '"' + "`n" +
  'anthropic_api_key_secret_arn = "' + $Arns.Anthropic + '"' + "`n" +
  'api_token_secret_arn         = "' + $Arns.Token + '"' + "`n"
  [IO.File]::AppendAllText($script:TfvarsPath, $block, $script:Utf8NoBom)
  Write-Log '  appended the three secret ARNs to the local tfvars (once)'
}

function Step-Secrets {
  if ($script:SkipSecrets) { Set-Outcome 'SKIP' 'requested with -SkipSecrets (the plan without image_tag does not need them)'; return }
  if ((-not $script:DryRun) -and -not (Test-Path -LiteralPath $script:TfvarsPath)) {
    throw 'the local tfvars file does not exist yet, and step 5 appends the secret ARNs to it. Run step 4 first (for example -StartAt 4). Nothing was created.'
  }
  $tokenFile = Join-Path $script:Priv 'api-token.txt'
  Initialize-PrivateDir $script:Priv
  Initialize-PrivateDir $script:Tmp
  $names = $script:SecretNames

  # Phase A: look at everything before creating anything
  $st = @{}
  foreach ($k in 'Voyage', 'Anthropic', 'Token') {
    $st[$k] = Get-SecretState $names[$k]
    if ($st[$k].Exists -and -not $script:ReuseExisting) {
      throw ('secret ' + $names[$k] + ' already exists and is NOT overwritten. Rerun with -ReuseExistingSecrets to use its existing ARN and leave its value untouched, or deal with the secret yourself. Nothing was created by this step.')
    }
  }
  $tokenFileExists = (-not $script:DryRun) -and (Test-Path -LiteralPath $tokenFile)
  if ($st.Token.Exists) {
    if (-not $tokenFileExists) { throw 'the token secret exists but there is no token file from an earlier run, and a secret value cannot be read back here; nothing was created.' }
    Write-Log '  token secret exists: reusing its ARN. The script cannot verify the saved token file matches the secret value.' 'WARN'
  } elseif ($tokenFileExists) {
    throw ('a token file already exists (' + $tokenFile + ') but the token secret does not; the file is never overwritten, and a secret value cannot be read back to compare. Move the file aside and rerun. Nothing was created.')
  }

  # Phase B: create what is missing
  $arns = @{ Voyage = $st.Voyage.Arn; Anthropic = $st.Anthropic.Arn; Token = $st.Token.Arn }
  $created = New-Object System.Collections.ArrayList
  $token = $null
  try {
    if (-not $st.Voyage.Exists) {
      $arns.Voyage = New-SecretFromValue $names.Voyage ([Environment]::GetEnvironmentVariable($script:KeyVoyageVar))
      [void]$created.Add('voyage')
    }
    if (-not $st.Anthropic.Exists) {
      $arns.Anthropic = New-SecretFromValue $names.Anthropic ([Environment]::GetEnvironmentVariable($script:KeyAnthropicVar))
      [void]$created.Add('anthropic')
    }
    if (-not $st.Token.Exists) {
      if ($script:DryRun) {
        Write-Log ('DRYRUN would generate a 64-hex query-api token, save it to ' + $tokenFile + ' (new file, owner-only ACL, no trailing newline), then create the token secret')
        [void](New-SecretFromValue $names.Token 'dry-run')
      } else {
        $token = New-RandomToken
        Add-SecretValue $token
        $fs = New-Object System.IO.FileStream($tokenFile, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
        $fs.Dispose()
        Protect-PrivatePath $tokenFile $false
        [IO.File]::WriteAllText($tokenFile, $token, $script:Utf8NoBom)
        [void]$script:FilesWritten.Add($tokenFile)
        Write-Log ('  token saved to ' + $tokenFile + ' (not printed). Put it in your password manager; the secret value cannot be read back here.')
        try {
          $arns.Token = New-SecretFromValue $names.Token $token
        } catch {
          $chk = Get-SecretState $names.Token
          if (-not $chk.Exists) {
            Remove-Quietly @($tokenFile)
            [void]$script:FilesWritten.Remove($tokenFile)
            Write-Log '  the token secret was not created; the unused token file was removed' 'WARN'
          }
          throw
        }
      }
      [void]$created.Add('token')
    }
  } finally {
    $token = $null
    # This script never puts the token into any environment variable (it goes file to file), so it
    # removes none. A SCHOLARCHAIN_API_TOKEN you set yourself is left untouched.
    if ([Environment]::GetEnvironmentVariable('SCHOLARCHAIN_API_TOKEN')) {
      Write-Log '  note: SCHOLARCHAIN_API_TOKEN is set in this window by you, not by this script; it is left untouched (child processes inherit it)' 'WARN'
    }
  }

  # Phase C: ARNs into the local tfvars, once
  if (-not $script:DryRun) {
    foreach ($k in 'Voyage', 'Anthropic', 'Token') {
      if ([string]$arns[$k] -cnotmatch $script:SecretArnRegex) { throw ('no valid full ARN for the ' + $k + ' secret; tfvars not changed') }
    }
  }
  Add-SecretArnsToTfvars $arns

  # Phase D: existence check, names only (never get-secret-value)
  if (-not $script:DryRun) {
    foreach ($k in 'Voyage', 'Anthropic', 'Token') {
      $r = Invoke-Aws @('secretsmanager', 'describe-secret', '--secret-id', $arns[$k], '--query', 'Name', '--output', 'text')
      if ($r.ExitCode -ne 0) { throw ('describe-secret verification failed for the ' + $k + ' secret') }
    }
  }
  $sum = 'created: none (all reused)'
  if ($created.Count -gt 0) { $sum = 'created: ' + ($created -join ', ') }
  Set-Outcome 'PASS' ($sum + '; ARNs in the local tfvars; token file ' + $tokenFile)
}

# ---------------------------------------------------------------------------------------------
# STEP 6: plan
# ---------------------------------------------------------------------------------------------
# Counts costly resource types from a list of "will be created" addresses. plan.sh prints the full plan twice
# (terraform plan, then terraform show), so the same address arrives several times: count each ADDRESS once.
# Distinct instances (count/for_each indexes, module paths) have distinct addresses and are counted separately.
function Get-CostlyCounts {
  param([string[]]$Addresses)
  $seen = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
  $counts = @{}
  foreach ($a in @($Addresses)) {
    if (-not $seen.Add([string]$a)) { continue }
    $noIdx = ([string]$a) -replace '\[.*$', ''   # drop the count/for_each key (it may contain dots); dedup above used the full address
    $cm = [regex]::Match($noIdx, '(aws_(?:nat_gateway|neptune_cluster_instance|neptune_cluster|lb|ecs_service|emr[a-z_]*|vpc_endpoint|eip|kms_key))\.[^.]+$')
    if ($cm.Success) { $k2 = $cm.Groups[1].Value; if ($counts.ContainsKey($k2)) { $counts[$k2]++ } else { $counts[$k2] = 1 } }
  }
  return $counts
}

function Step-Plan {
  $planLog = Join-Path $script:LogDir 'plan-first-dev.log'
  $sumFile = Join-Path $script:LogDir 'plan-checksum.txt'
  if (-not $script:DryRun) {
    if (-not $env:SCHOLARCHAIN_BACKEND_CONFIG -or -not $env:SCHOLARCHAIN_LOCAL_TFVARS) { throw 'SCHOLARCHAIN_BACKEND_CONFIG and SCHOLARCHAIN_LOCAL_TFVARS must both be set (steps 3 and 4)' }
    Assert-CleanTerraformTree 'before the plan'
    [IO.File]::WriteAllText($planLog, '', $script:Utf8NoBom)   # fresh redacted transcript
  }
  # plan.sh runs fmt-check, its own init -reconfigure, validate and the plan; no pipe, so the exit code is plan.sh's own
  $r = Invoke-Native -Exe 'bash' -ArgList @('scripts/deploy/plan.sh', 'dev') -Echo Markers -TeePath $planLog
  if ($r.DryRun) {
    Write-Log ('DRYRUN would then record the SHA-256 of the plan file, HEAD and the date in ' + $sumFile)
    Set-Outcome 'PASS' 'dry run: plan not made'
    return
  }
  [void]$script:FilesWritten.Add($planLog)
  $lines = @($r.All)
  if ($r.ExitCode -ne 0) {
    $failLine = [string](@($lines | Where-Object { $_ -like '==> FAIL*' }) | Select-Object -First 1)
    throw ('plan.sh dev exited with ' + $r.ExitCode + '. ' + $failLine + ' (see the redacted transcript ' + $planLog + ')')
  }
  $planRel = ''
  $summary = ''
  $secAddr = New-Object System.Collections.ArrayList
  $created = New-Object System.Collections.ArrayList
  $destructive = 0
  $safety = 0
  foreach ($l in $lines) {
    if ($l -match '^==> PLAN FILE (.+)$') { $planRel = $Matches[1].Trim() }
    elseif ($l -match '^==> PLAN SUMMARY (.+)$') { $summary = $Matches[1].Trim() }
    elseif ($l -match '^==> DESTRUCTIVE ') { $destructive++ }
    elseif ($l -match '^==> SAFETY-REDUCING ') { $safety++ }
    elseif ($l -match '^==> SECURITY-CHANGE (\S+)') { [void]$secAddr.Add($Matches[1]) }
    elseif ($l -match '^\s*# (\S+) will be created') { [void]$created.Add($Matches[1]) }
  }
  $planFull = ''
  if ($planRel) { $planFull = Join-Path $script:RepoRoot ($planRel -replace '/', '\') }
  if (-not $planFull -or -not (Test-Path -LiteralPath $planFull)) {
    $newest = Get-ChildItem -LiteralPath (Join-Path $script:RepoRoot 'infra\terraform\plans') -Filter 'dev-*.tfplan' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime | Select-Object -Last 1
    if ($null -eq $newest) { throw 'plan.sh succeeded but no plan file was found' }
    $planFull = $newest.FullName
    $planRel = 'infra/terraform/plans/' + $newest.Name
  }
  $hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $planFull).Hash.ToLowerInvariant()
  $headR = Invoke-Native -Exe 'git' -ArgList @('rev-parse', 'HEAD') -Local -Echo None
  $script:Head = ([string](@($headR.Out) | Select-Object -First 1)).Trim()
  $txt = @(
    'plan_file: ' + $planRel,
    'sha256: ' + $hash,
    'head: ' + $script:Head,
    'date_utc: ' + [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'),
    'plan_summary: ' + $summary,
    'destructive_lines: ' + $destructive,
    'safety_reducing_lines: ' + $safety,
    'security_change_lines: ' + $secAddr.Count,
    'written_by: scripts/deploy/run-prep.ps1 (human-run)',
    ''
  ) -join "`n"
  Save-TextFile $sumFile (Protect-Text $txt)
  Write-Log ('  plan file: ' + $planRel)
  Write-Log ('  sha256: ' + $hash)
  Write-Log '  WHAT TO REVIEW (counts only; read the full plan in the transcript):'
  Write-Log ('    summary: ' + $summary)
  Write-Log ('    DESTRUCTIVE lines: {0} (expected 0 on a first plan); SAFETY-REDUCING lines: {1} (expected 0)' -f $destructive, $safety)
  $byType = @{}
  foreach ($a in $secAddr) {
    $tAddr = ([string]$a) -replace '\[.*$', ''
    $tm = [regex]::Match($tAddr, '(aws_[a-z0-9_]+)\.[^.]+$')
    $ty = 'other'
    if ($tm.Success) { $ty = $tm.Groups[1].Value }
    if ($byType.ContainsKey($ty)) { $byType[$ty]++ } else { $byType[$ty] = 1 }
  }
  Write-Log ('    security changes (IAM, KMS, security groups, policies; each needs your approval): {0}' -f $secAddr.Count)
  foreach ($k in ($byType.Keys | Sort-Object)) { Write-Log ('      {0} x {1}' -f $k, $byType[$k]) }
  $costly = Get-CostlyCounts @($created)
  Write-Log '    resources that cost money while they exist (expected: 1 NAT gateway, 1 Neptune cluster and instance, no load balancer, no ECS service, no EMR):'
  foreach ($k in ($costly.Keys | Sort-Object)) { Write-Log ('      {0} x {1}' -f $k, $costly[$k]) }
  if ($costly.Count -eq 0) { Write-Log '      (none matched)' }
  $note = 'plan file written, checksum recorded'
  if ($destructive -gt 0 -or $safety -gt 0) { $note = 'plan file written, BUT it has DESTRUCTIVE or SAFETY-REDUCING lines: do not approve it without reading them' }
  Set-Outcome 'PASS' ($note + '; ' + $summary)
}

# ---------------------------------------------------------------------------------------------
# STEP 7a: EMR release label (evidence, never a blocker)
# ---------------------------------------------------------------------------------------------
function Step-EmrLabel {
  $evid = Join-Path $script:LogDir 'emr-describe-release-label.txt'
  $r = Invoke-Aws @('emr', 'describe-release-label', '--release-label', 'emr-spark-8.1.0') -Echo None
  if ($r.DryRun) { Write-Log ('DRYRUN would save the redacted output or error to ' + $evid); Set-Outcome 'PASS' 'dry run'; return }
  $body = (@($r.All) -join "`n")
  $hadoop = 'UNVERIFIED (could not read the application list)'
  if ($r.ExitCode -eq 0) {
    try {
      $j = (@($r.Out) -join "`n") | ConvertFrom-Json
      $apps = @(Get-Prop $j 'Applications') | ForEach-Object { [string](Get-Prop $_ 'Name') }
      if ($apps -contains 'Hadoop') { $hadoop = 'Hadoop is in the Applications list' } else { $hadoop = 'Hadoop is NOT in the Applications list: MapReduce on this label is UNVERIFIED' }
    } catch { $hadoop = 'UNVERIFIED (output was not JSON)' }
  }
  $txt = ('# aws emr describe-release-label --release-label emr-spark-8.1.0 --region ' + $script:Region + "`n" +
    '# exit=' + $r.ExitCode + "`n" + '# recorded by scripts/deploy/run-prep.ps1, redacted' + "`n" + $body + "`n")
  Save-TextFile $evid (Protect-Text $txt)
  if ($r.ExitCode -eq 0) {
    Set-Outcome 'PASS-WITH-EVIDENCE' ('documented evidence, not a blocker; ' + $hadoop + '; file ' + $evid)
  } else {
    Set-Outcome 'FAIL-EVIDENCE' ('documented evidence, not a blocker; exit ' + $r.ExitCode + '; file ' + $evid)
  }
}

# ---------------------------------------------------------------------------------------------
# Summary
# ---------------------------------------------------------------------------------------------
function Write-Summary {
  Write-Log ''
  Write-Log '=================== SUMMARY (no secrets) ==================='
  foreach ($r in $script:Results) {
    Write-Log ('{0,-3} {1,-44} {2}' -f $r.Id, $r.Name, $r.Status)
    if ($r.Detail) { Write-Log ('      ' + $r.Detail) }
  }
  Write-Log ''
  Write-Log 'Files written (paths only):'
  if ($script:FilesWritten.Count -eq 0) { Write-Log '  (none)' }
  foreach ($f in $script:FilesWritten) { Write-Log ('  ' + $f) }
  $genKnown = [bool]$script:GenModel
  if (-not $genKnown -and (Test-Path -LiteralPath $script:TfvarsPath)) {
    $genKnown = ([IO.File]::ReadAllText($script:TfvarsPath, $script:Utf8NoBom) -match '(?m)^[ \t]*generation_model_id[ \t]*=')
  }
  if (-not $genKnown) {
    Write-Log ''
    Write-Log '!!!! WARN: generation_model_id is NOT set in the local tfvars. A deploying plan (image_tag set) will need it; add it or rerun with -StartAt 4 -GenerationModelId <model> -Force. !!!!' 'WARN'
  }
  Write-Log ''
  Write-Log 'Before you commit anything: the .txt files written to docs/agent-runs/phase-17/logs/ (plan-checksum.txt,'
  Write-Log '  emr-describe-release-label.txt, prep-run-summary.txt) are untracked and NOT git-ignored. Review them first.'
  Write-Log '  The .log files there (including the plan transcript) are git-ignored.'
  Write-Log ''
  Write-Log 'Next, in your own terminal:'
  Write-Log '  1. Read the redacted plan transcript and the checksum file in docs/agent-runs/phase-17/logs/.'
  Write-Log '  2. Review the plan file. Whether and when to roll it out is your decision, in your own terminal (this script never does).'
  Write-Log '  3. Still to do from prep-commands.md: step 7b (Pass or Choice test-state only) and step 8 (local docker build).'
  Write-Log '  4. This window still has SCHOLARCHAIN_BACKEND_CONFIG, SCHOLARCHAIN_LOCAL_TFVARS and the AWS region set.'
  if ($script:DryRun) { Write-Log 'This was a DRY RUN: nothing was written and no AWS call was made.' }
}

# ---------------------------------------------------------------------------------------------
# Main (guarded: dot-sourcing the file for tests defines the functions and runs nothing)
# ---------------------------------------------------------------------------------------------
function Invoke-Main {
  if ($env:CLAUDECODE -eq '1') {
    Write-Host 'REFUSED: CLAUDECODE=1. This script is human-run and refuses to run inside an agent session.' -ForegroundColor Red
    $script:ExitCode = 3
    return
  }
  $prevLoc = Get-Location
  try {
    # repository root from this file's own location (scripts/deploy/run-prep.ps1)
    $here = Split-Path -Parent $PSCommandPath
    $script:RepoRoot = (Resolve-Path (Join-Path $here '..\..')).Path
    Set-Location $script:RepoRoot
    $userProfile = [string][Environment]::GetEnvironmentVariable('USERPROFILE')
    Add-NameValue ([Environment]::UserName)
    Add-NameValue ([Security.Principal.WindowsIdentity]::GetCurrent().Name)
    Add-NameValue ([Environment]::MachineName)
    $gn = Invoke-Native -Exe 'git' -ArgList @('config', 'user.name') -Local -Echo None
    if ($gn.ExitCode -eq 0) { Add-NameValue ([string](@($gn.Out) | Select-Object -First 1)) }
    # which steps run (-StartAt / -Only); step 1 always runs because it derives the configuration
    if ($script:ParamStartAt -and $script:ParamOnly) { throw '-StartAt and -Only cannot be used together' }
    if ($script:ParamStartAt) {
      $from = Resolve-StepId $script:ParamStartAt
      $order = @('1', '2', '3', '4', '5', '6', '7a')
      $script:RunIds = @($order | Where-Object { $order.IndexOf($_) -ge $order.IndexOf($from) })
      if ($script:RunIds -notcontains '1') { $script:RunIds = @('1') + $script:RunIds }
    } elseif ($script:ParamOnly) {
      $one = Resolve-StepId $script:ParamOnly
      $script:RunIds = @(@('1', $one) | Select-Object -Unique)
    }
    $script:Priv = Join-Path $userProfile 'sc-private'
    $script:Tmp = Join-Path $userProfile 'sc-private-tmp'
    $script:BackendPath = Join-Path $script:Priv 'dev.backend.hcl'
    $script:TfvarsPath = Join-Path $script:Priv 'dev.local.tfvars'
    $script:LogDir = Join-Path $script:RepoRoot 'docs\agent-runs\phase-17\logs'
    if (Test-InsideRepo $script:Priv) { throw 'the private directory would be inside the repository' }

    # refusal: dirty infra/terraform (checked again in step 1 with the same rule)
    $g = Invoke-Native -Exe 'git' -ArgList @('status', '--porcelain', '--untracked-files=normal', '--', 'infra/terraform') -Local -Echo None
    if ($g.ExitCode -ne 0) { throw 'git status failed (is this the repository?)' }
    if (@($g.Out | Where-Object { $_ }).Count -gt 0) {
      Write-Host 'REFUSED: uncommitted changes under infra/terraform (plan.sh would refuse too). Commit or revert them yourself, then rerun.' -ForegroundColor Red
      $script:ExitCode = 3
      return
    }

    if (-not $script:DryRun) {
      if (-not (Test-Path -LiteralPath $script:LogDir)) { [void](New-Item -ItemType Directory -Path $script:LogDir) }
      $script:LogFile = Join-Path $script:LogDir ('prep-run-' + [DateTime]::UtcNow.ToString('yyyyMMddTHHmmssZ') + '.log')
      [IO.File]::WriteAllText($script:LogFile, '', $script:Utf8NoBom)
      [void]$script:FilesWritten.Add($script:LogFile)
    }

    Write-Log '=============================================================================='
    Write-Log ' ScholarChain Phase 17 prep (steps 1 to 7a). HUMAN-RUN. Ownership note: this file is at'
    Write-Log ' scripts/deploy/run-prep.ps1 because scripts/prep has no owner in docs/agents.md section 3.'
    Write-Log ' It will: read AWS (sts, neptune engine list, s3api and secretsmanager reads), CREATE only a'
    Write-Log ' missing Terraform state bucket and its settings, CREATE up to 3 secrets (small monthly cost),'
    Write-Log ' write human-local files outside the repository, run scripts/deploy/plan.sh dev (no resources),'
    Write-Log ' and make ONE model-provider call (Voyage, your own key) unless -SkipProbe.'
    Write-Log ' It runs no Terraform command that changes infrastructure. Output is redacted before display.'
    if ($script:DryRun) { Write-Log ' DRY RUN: commands are printed, not run; nothing is written.' }
    Write-Log '=============================================================================='

    # existing human-local files from an earlier run are picked up when their step is skipped
    if ((Test-Path -LiteralPath $script:BackendPath) -and -not (Test-StepWillRun '3')) { $env:SCHOLARCHAIN_BACKEND_CONFIG = (ConvertTo-ForwardSlash $script:BackendPath) }
    if ((Test-Path -LiteralPath $script:TfvarsPath) -and -not (Test-StepWillRun '4')) { $env:SCHOLARCHAIN_LOCAL_TFVARS = (ConvertTo-ForwardSlash $script:TfvarsPath) }
    if ($script:ParamStartAt -or $script:ParamOnly) { Write-Log ('  steps that will run: ' + ($script:RunIds -join ', ')) }

    $steps = @(
      @{ Id = '1'; Name = 'Preflight and derived config'; Fn = 'Step-Preflight'; Optional = $false },
      @{ Id = '2'; Name = 'Voyage probe (api.voyageai.com)'; Fn = 'Step-VoyageProbe'; Optional = $false },
      @{ Id = '3'; Name = 'State bucket, backend file, init'; Fn = 'Step-StateBucket'; Optional = $false },
      @{ Id = '4'; Name = 'dev.local.tfvars outside the repository'; Fn = 'Step-LocalTfvars'; Optional = $false },
      @{ Id = '5'; Name = 'Secrets Manager secrets and token file'; Fn = 'Step-Secrets'; Optional = $false },
      @{ Id = '6'; Name = 'plan.sh dev and plan checksum'; Fn = 'Step-Plan'; Optional = $false },
      @{ Id = '7a'; Name = 'EMR describe-release-label (OPTIONAL)'; Fn = 'Step-EmrLabel'; Optional = $true }
    )
    $stopped = $false
    foreach ($s in $steps) {
      if (-not (Test-StepWillRun $s.Id)) { Add-Result $s.Id $s.Name 'SKIP' 'not selected by -StartAt or -Only'; continue }
      if ($stopped) { Add-Result $s.Id $s.Name 'NOT RUN' 'an earlier required step failed'; continue }
      $ok = Invoke-Step $s.Id $s.Name $s.Fn $s.Optional
      if (-not $ok) { $stopped = $true; $script:ExitCode = 1 }
    }
    if (-not $script:DryRun -and $script:LogFile) {
      Write-Summary
      $sumPath = Join-Path $script:LogDir 'prep-run-summary.txt'
      $rows = @($script:Results | ForEach-Object { '{0,-3} {1,-44} {2}' -f $_.Id, $_.Name, $_.Status })
      Save-TextFile $sumPath (Protect-Text ((@('Phase 17 prep run summary (redacted, no secrets)', 'date_utc: ' + [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ'), '') + $rows + @('')) -join "`n"))
      Write-Log ('  summary file: ' + $sumPath)
    } else {
      Write-Summary
    }
  } catch {
    Write-Log ('FAIL (unexpected): ' + $_.Exception.Message) 'FAIL'
    $script:ExitCode = 1
  } finally {
    if ($script:Tmp -and (Test-Path -LiteralPath $script:Tmp)) {
      Get-ChildItem -LiteralPath $script:Tmp -Force -ErrorAction SilentlyContinue | Where-Object { $_.Name -like 'secret-*' -or $_.Name -like 'probe.*' -or $_.Name -like 'tls-policy*' } | ForEach-Object { Remove-Quietly @($_.FullName) }
    }
    Set-Location $prevLoc
  }
}

if ($MyInvocation.InvocationName -ne '.') {
  Invoke-Main
  exit $script:ExitCode
}
