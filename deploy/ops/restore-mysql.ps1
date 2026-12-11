<#
.SYNOPSIS
    从 backup-mysql.ps1 生成的 .sql 文件恢复 night-im MySQL 业务库。

.DESCRIPTION
    恢复会执行备份中的 DROP TABLE / CREATE TABLE / INSERT，覆盖目标库同名表的数据；
    备份中不存在的表不会被自动删除。必须显式加 -Force，建议先用 -WhatIf 预演。

    若备份旁存在 .sha256 文件，默认先校验，校验失败不导入。
    密码只从环境变量 NIGHT_IM_MYSQL_PASSWORD 读取，不放进命令行参数。

.PARAMETER BackupFile
    mysqldump 生成的 .sql 文件路径。

.PARAMETER Server
    MySQL 地址，默认取 NIGHT_IM_MYSQL_HOST，否则 127.0.0.1。

.PARAMETER Port
    MySQL 端口，默认取 NIGHT_IM_MYSQL_PORT，否则 3306。

.PARAMETER User
    MySQL 用户，默认取 NIGHT_IM_MYSQL_USERNAME，否则 nightim。

.PARAMETER Database
    目标库，默认取 NIGHT_IM_MYSQL_DATABASE，否则 night_im；库不存在时加 -CreateDatabase。

.PARAMETER MysqlPath
    mysql 命令或完整路径，默认从 PATH 查找。

.PARAMETER CreateDatabase
    目标库不存在时先创建（utf8mb4）；只创建，不删除。

.PARAMETER SkipChecksum
    跳过 .sha256 校验，仅在明确知道备份被手工修改时使用。

.EXAMPLE
    $env:NIGHT_IM_MYSQL_PASSWORD = 'nightim_dev'
    .\deploy\ops\restore-mysql.ps1 -BackupFile .\backups\night_im-20261201-030000.sql -Force

.EXAMPLE
    .\deploy\ops\restore-mysql.ps1 -BackupFile .\backups\night_im-20261201-030000.sql -WhatIf
#>
[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [Parameter(Mandatory = $true)]
    [string]$BackupFile,

    [string]$Server = $(if ($env:NIGHT_IM_MYSQL_HOST) { $env:NIGHT_IM_MYSQL_HOST } else { '127.0.0.1' }),
    [int]$Port = $(if ($env:NIGHT_IM_MYSQL_PORT) { [int]$env:NIGHT_IM_MYSQL_PORT } else { 3306 }),
    [string]$User = $(if ($env:NIGHT_IM_MYSQL_USERNAME) { $env:NIGHT_IM_MYSQL_USERNAME } else { 'nightim' }),
    [string]$Database = $(if ($env:NIGHT_IM_MYSQL_DATABASE) { $env:NIGHT_IM_MYSQL_DATABASE } else { 'night_im' }),
    [string]$MysqlPath = 'mysql',
    [switch]$CreateDatabase,
    [switch]$SkipChecksum,
    [switch]$Force
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($Database -notmatch '^[A-Za-z0-9_]+$') {
    throw "库名只允许字母、数字和下划线: $Database"
}
if (-not (Test-Path -LiteralPath $BackupFile -PathType Leaf)) {
    throw "备份文件不存在: $BackupFile"
}
$BackupFile = (Resolve-Path -LiteralPath $BackupFile).ProviderPath

if (-not $Force -and -not $WhatIfPreference) {
    throw "恢复会覆盖 $Database 中同名表的数据。确认后请加 -Force；只预演可加 -WhatIf。"
}

if (-not $SkipChecksum) {
    $checksumPath = "$BackupFile.sha256"
    if (Test-Path -LiteralPath $checksumPath) {
        $expected = ((Get-Content -LiteralPath $checksumPath -TotalCount 1) -split '\s+')[0]
        $actual = (Get-FileHash -Algorithm SHA256 -LiteralPath $BackupFile).Hash
        if ($expected -ne $actual) {
            throw "SHA256 校验失败: 期望 $expected，实际 $actual"
        }
        Write-Host 'SHA256 校验通过'
    } else {
        Write-Warning "未找到 $checksumPath，跳过完整性校验。"
    }
}

if (-not $PSCmdlet.ShouldProcess("$Server`:$Port/$Database", "导入 $BackupFile")) {
    return
}

$mysqlCommand = Get-Command $MysqlPath -ErrorAction SilentlyContinue
if (-not $mysqlCommand) {
    throw "找不到 mysql: $MysqlPath。请安装 MySQL 客户端，或用 -MysqlPath 指定完整路径。"
}

$password = $env:NIGHT_IM_MYSQL_PASSWORD
$previousPassword = $env:MYSQL_PWD
try {
    if ($password) {
        $env:MYSQL_PWD = $password
    }

    if ($CreateDatabase) {
        $createSql = 'CREATE DATABASE IF NOT EXISTS `{0}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci' -f $Database
        $createArgs = @(
            "--host=$Server"
            "--port=$Port"
            "--user=$User"
            "--default-character-set=utf8mb4"
            "--execute=$createSql"
        )
        & $mysqlCommand.Source @createArgs
        if ($LASTEXITCODE -ne 0) {
            throw "创建目标库失败，退出码 $LASTEXITCODE"
        }
    }

    Write-Host "开始恢复: $BackupFile -> $Server`:$Port/$Database"
    $importArgs = @(
        "--host=$Server"
        "--port=$Port"
        "--user=$User"
        "--default-character-set=utf8mb4"
        "--database=$Database"
    )
    $process = Start-Process -FilePath $mysqlCommand.Source -ArgumentList $importArgs `
        -NoNewWindow -Wait -PassThru -RedirectStandardInput $BackupFile
    if ($process.ExitCode -ne 0) {
        throw "mysql 导入失败，退出码 $($process.ExitCode)"
    }
} finally {
    if ($null -eq $previousPassword) {
        Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
    } else {
        $env:MYSQL_PWD = $previousPassword
    }
}

Write-Host "恢复完成: $Database"
