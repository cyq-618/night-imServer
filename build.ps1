<#
.SYNOPSIS
    Build night-imServer and auto-clean the protobuf temp dir on Windows.

.DESCRIPTION
    On Windows the protoc temp dir (common/target/protoc-dependencies) sometimes can't be
    cleaned due to file locks, which breaks the build with
    "Unable to clean up temporary proto file directory" / "Proto path element is not a directory".
    This script removes that dir before each build and retries once on failure.

.EXAMPLE
    .\build.ps1                    # build all modules, skip tests
    .\build.ps1 -Tests             # build and run tests
    .\build.ps1 -Module message    # build only message and its dependencies
#>
param(
    [switch]$Tests,
    [string]$Module
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

function Clear-ProtocTemp {
    $dir = Join-Path $root 'common/target/protoc-dependencies'
    if (Test-Path -LiteralPath $dir) {
        Remove-Item -LiteralPath $dir -Recurse -Force -ErrorAction SilentlyContinue
        Write-Host 'Cleaned protoc temp dir'
    }
}

$mvnArgs = @()
if ($Module) { $mvnArgs += @('-pl', $Module, '-am') }
if ($Tests) { $mvnArgs += 'test' } else { $mvnArgs += @('-DskipTests', 'package') }

for ($attempt = 1; $attempt -le 2; $attempt++) {
    Clear-ProtocTemp
    Write-Host ("Build attempt {0}: mvnw {1}" -f $attempt, ($mvnArgs -join ' '))
    & "$root/mvnw.cmd" @mvnArgs
    if ($LASTEXITCODE -eq 0) {
        Write-Host 'Build succeeded'
        exit 0
    }
    Write-Warning ("Build failed (exit {0}), cleaning protoc temp dir and retrying..." -f $LASTEXITCODE)
}

throw "Build failed after 2 attempts."
