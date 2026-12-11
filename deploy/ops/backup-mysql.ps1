<#
.SYNOPSIS
    night-im MySQL 逻辑备份（mysqldump 一致性快照 + SHA256 + 过期清理）。

.DESCRIPTION
    只备份 MySQL 权威业务库。Redis 中的 Presence、离线副本、群成员缓存都是可重建缓存，
    不纳入备份。脚本不记录 binlog 位点，不支持时间点恢复，恢复后以备份时刻的数据为准。

    密码只从环境变量 NIGHT_IM_MYSQL_PASSWORD 读取，不放进命令行参数，
    避免出现在命令历史和进程列表里。

.PARAMETER Server
    MySQL 地址，默认取 NIGHT_IM_MYSQL_HOST，否则 127.0.0.1。

.PARAMETER Port
    MySQL 端口，默认取 NIGHT_IM_MYSQL_PORT，否则 3306。

.PARAMETER User
    MySQL 用户，默认取 NIGHT_IM_MYSQL_USERNAME，否则 nightim。

.PARAMETER Database
    业务库名，默认取 NIGHT_IM_MYSQL_DATABASE，否则 night_im。

.PARAMETER OutputDirectory
    备份目录，默认当前目录下的 backups。

.PARAMETER RetentionDays
    保留天数，默认 7；0 或负数表示不清理。

.PARAMETER MysqldumpPath
    mysqldump 命令或完整路径，默认从 PATH 查找。

.EXAMPLE
    $env:NIGHT_IM_MYSQL_PASSWORD = 'nightim_dev'
    .\deploy\ops\backup-mysql.ps1 -Server 192.168.10.101 -User nightim -Database night_im

.EXAMPLE
    .\deploy\ops\backup-mysql.ps1 -WhatIf   # 只打印目标路径，不创建目录、不执行备份
#>
[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [string]$Server = $(if ($env:NIGHT_IM_MYSQL_HOST) { $env:NIGHT_IM_MYSQL_HOST } else { '127.0.0.1' }),
    [int]$Port = $(if ($env:NIGHT_IM_MYSQL_PORT) { [int]$env:NIGHT_IM_MYSQL_PORT } else { 3306 }),
    [string]$User = $(if ($env:NIGHT_IM_MYSQL_USERNAME) { $env:NIGHT_IM_MYSQL_USERNAME } else { 'nightim' }),
    [string]$Database = $(if ($env:NIGHT_IM_MYSQL_DATABASE) { $env:NIGHT_IM_MYSQL_DATABASE } else { 'night_im' }),
    [string]$OutputDirectory = $(Join-Path (Get-Location) 'backups'),
    [int]$RetentionDays = 7,
    [string]$MysqldumpPath = 'mysqldump'
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($Database -notmatch '^[A-Za-z0-9_]+$') {
    throw "库名只允许字母、数字和下划线: $Database"
}

$timestamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$fileName = "$Database-$timestamp.sql"
$targetPath = Join-Path $OutputDirectory $fileName

if (-not $PSCmdlet.ShouldProcess($targetPath, "mysqldump $Database")) {
    return
}

if (-not (Test-Path -LiteralPath $OutputDirectory)) {
    New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
}

$dumpCommand = Get-Command $MysqldumpPath -ErrorAction SilentlyContinue
if (-not $dumpCommand) {
    throw "找不到 mysqldump: $MysqldumpPath。请安装 MySQL 客户端，或用 -MysqldumpPath 指定完整路径。"
}

$dumpArgs = @(
    "--host=$Server"
    "--port=$Port"
    "--user=$User"
    "--default-character-set=utf8mb4"
    "--single-transaction"
    "--quick"
    "--hex-blob"
    "--no-tablespaces"
    "--set-gtid-purged=OFF"
    "--result-file=$targetPath"
    $Database
)

$password = $env:NIGHT_IM_MYSQL_PASSWORD
$previousPassword = $env:MYSQL_PWD
try {
    if ($password) {
        $env:MYSQL_PWD = $password
    }
    Write-Host "开始备份: $Database -> $targetPath"
    & $dumpCommand.Source @dumpArgs
    $exitCode = $LASTEXITCODE
} finally {
    if ($null -eq $previousPassword) {
        Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    } else {
        $env:MYSQL_PWD = $previousPassword
    }
}

if ($exitCode -ne 0) {
    if (Test-Path -LiteralPath $targetPath) {
        Remove-Item -LiteralPath $targetPath -Force
    }
    throw "mysqldump 失败，退出码 $exitCode，未保留不完整备份。"
}

$file = Get-Item -LiteralPath $targetPath
if ($file.Length -le 0) {
    Remove-Item -LiteralPath $targetPath -Force
    throw "mysqldump 返回成功但备份文件为空，请检查账号权限与库名。"
}

$hash = (Get-FileHash -Algorithm SHA256 -LiteralPath $targetPath).Hash
$checksumPath = "$targetPath.sha256"
"$hash  $fileName" | Set-Content -LiteralPath $checksumPath -Encoding ASCII
Write-Host ("备份完成: {0}（{1:N0} 字节），SHA256={2}" -f $targetPath, $file.Length, $hash)

if ($RetentionDays -gt 0) {
    $cutoff = (Get-Date).AddDays(-$RetentionDays)
    Get-ChildItem -LiteralPath $OutputDirectory -Filter "$Database-*.sql" -File |
        Where-Object { $_.LastWriteTime -lt $cutoff } |
        ForEach-Object {
            $expiredPath = $_.FullName
            Remove-Item -LiteralPath $expiredPath -Force
            $expiredChecksum = "$expiredPath.sha256"
            if (Test-Path -LiteralPath $expiredChecksum) {
                Remove-Item -LiteralPath $expiredChecksum -Force
            }
            Write-Host "已清理过期备份: $($_.Name)"
        }
}
