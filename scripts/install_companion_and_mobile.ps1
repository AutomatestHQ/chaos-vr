#Requires -Version 5.1
# SPDX-License-Identifier: MIT
<#
.SYNOPSIS
  Windows PowerShell wrapper for Chaos VR interactive ROG Companion Baker + Android APK / iOS IPA setup.
#>
$ErrorActionPreference = "Stop"
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$Target = Join-Path $ScriptDir "install_and_sign.py"

if (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $Target @args
  exit $LASTEXITCODE
}
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $Target @args
  exit $LASTEXITCODE
}
Write-Error "Python 3.10+ is required. Install from https://www.python.org/downloads/ and re-run."
exit 1
