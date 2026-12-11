<#
.SYNOPSIS
    night-imServer 后端部署：构建、可选数据库迁移、上传 jar、重启 systemd 服务并健康检查。

.DESCRIPTION
    当前开发集群布局：
      core     .103 / .104 / .115          nightim-core(8083)
      message  .108 / .109 / .116          nightim-message(8084 / gRPC 9090)
      dispatch .110 / .111                 nightim-dispatch(metrics 9102)
      connect  .107 / .112 / .113 / .114   nightim-connect(WS 8085 / metrics 9101)
      gateway  .105 / .106                 nightim-gateway(8081)
      /opt/nightim/<service>/<service>.jar

    运行中的 JVM 不会因为覆盖 jar 自动加载新代码，脚本按节点滚动执行：
      上传 <service>.jar.new -> 备份旧 jar -> mv 原子替换 -> systemctl restart -> 健康检查。
    先上传到 .new 再 mv，避免直接覆盖正在运行的 jar 导致后续类加载失败；
    同一服务一台节点健康检查通过后才处理下一台，降低 LB 后的整体中断时间。

    数据库迁移默认不执行。本次撤回功能需要一次性执行 V7，可用 -ApplyMigrations；
    脚本先查 information_schema，列已存在则跳过，重复执行安全。

    节点列表可用环境变量覆盖（逗号分隔）：
      NIGHT_IM_CORE_HOSTS / NIGHT_IM_MESSAGE_HOSTS / NIGHT_IM_DISPATCH_HOSTS /
      NIGHT_IM_CONNECT_HOSTS / NIGHT_IM_GATEWAY_HOSTS

.PARAMETER Services
    要部署的服务，默认全部。执行顺序固定为 core -> message -> dispatch -> connect -> gateway。

.PARAMETER SshUser
    SSH 用户，默认 root。非 root 且已配置免密 sudo 时加 -Sudo。

.PARAMETER NonInteractive
    禁用 SSH 密码交互，只使用密钥，适合无人值守；未配置密钥时会立即失败。

.PARAMETER SkipBuild
    跳过 Maven 构建，直接上传各模块 target 下最新的可执行 jar。

.PARAMETER ApplyMigrations
    执行 -MigrationFile 指定的 SQL；按 -MigrationCheckTable / -MigrationCheckColumn 判断是否已应用。

.PARAMETER MigrationFile
    迁移 SQL，默认 deploy/migration/V7__im_message_recall.sql。

.PARAMETER MysqlClient
    DB 主机上的 mysql 客户端路径。默认 /usr/local/mysql/bin/mysql，
    不存在时自动回退到 PATH 中的 mysql。

.EXAMPLE
    $env:NIGHT_IM_MYSQL_PASSWORD = 'nightim_dev'
    .\deploy\ops\deploy-nightim.ps1 -ApplyMigrations

.EXAMPLE
    .\deploy\ops\deploy-nightim.ps1 -Services gateway,message -SkipBuild -NonInteractive

.EXAMPLE
    .\deploy\ops\deploy-nightim.ps1 -WhatIf   # 只打印部署计划，不构建、不上传、不重启
#>
[CmdletBinding(SupportsShouldProcess = $true)]
param(
    [ValidateSet('core', 'message', 'dispatch', 'connect', 'gateway')]
    [string[]]$Services = @('core', 'message', 'dispatch', 'connect', 'gateway'),

    [string]$SshUser = 'root',
    [int]$SshPort = 22,
    [switch]$NonInteractive,
    [switch]$Sudo,
    [switch]$SkipBuild,

    [switch]$ApplyMigrations,
    [string]$MigrationFile = (Join-Path $PSScriptRoot '..\migration\V7__im_message_recall.sql'),
    [string]$DbHost = '192.168.10.101',
    [string]$DbSshUser = 'root',
    [string]$DbUser = 'nightim',
    [string]$Database = 'night_im',
    [int]$DbPort = 3306,
    [string]$MysqlClient = '/usr/local/mysql/bin/mysql',
    [string]$MigrationCheckTable = 'im_message',
    [string]$MigrationCheckColumn = 'recalled_at',

    [int]$HealthTimeoutSeconds = 60
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

# 远程脚本通过 stdin 传入，固定 UTF-8，避免 Windows PowerShell 默认 ASCII 编码破坏非 ASCII 字符。
$OutputEncoding = New-Object System.Text.UTF8Encoding($false)

$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$deployOrder = @('core', 'message', 'dispatch', 'connect', 'gateway')
$selectedServices = @($deployOrder | Where-Object { $Services -contains $_ })
if ($selectedServices.Count -eq 0) {
    throw '没有选择任何服务。'
}

function Resolve-HostList {
    param([string]$Value, [string[]]$Default)
    if ([string]::IsNullOrWhiteSpace($Value)) {
        return $Default
    }
    return @($Value -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
}

$serviceMap = @{
    core = [pscustomobject]@{
        Hosts = (Resolve-HostList -Value $env:NIGHT_IM_CORE_HOSTS -Default @('192.168.10.103', '192.168.10.104', '192.168.10.115'))
        Unit = 'nightim-core'
        HealthUrl = 'http://127.0.0.1:8083/actuator/health'
    }
    message = [pscustomobject]@{
        Hosts = (Resolve-HostList -Value $env:NIGHT_IM_MESSAGE_HOSTS -Default @('192.168.10.108', '192.168.10.109', '192.168.10.116'))
        Unit = 'nightim-message'
        HealthUrl = 'http://127.0.0.1:8084/actuator/health'
    }
    dispatch = [pscustomobject]@{
        Hosts = (Resolve-HostList -Value $env:NIGHT_IM_DISPATCH_HOSTS -Default @('192.168.10.110', '192.168.10.111'))
        Unit = 'nightim-dispatch'
        HealthUrl = 'http://127.0.0.1:9102/health'
    }
    connect = [pscustomobject]@{
        Hosts = (Resolve-HostList -Value $env:NIGHT_IM_CONNECT_HOSTS -Default @('192.168.10.107', '192.168.10.112', '192.168.10.113', '192.168.10.114'))
        Unit = 'nightim-connect'
        HealthUrl = 'http://127.0.0.1:9101/health'
    }
    gateway = [pscustomobject]@{
        Hosts = (Resolve-HostList -Value $env:NIGHT_IM_GATEWAY_HOSTS -Default @('192.168.10.105', '192.168.10.106'))
        Unit = 'nightim-gateway'
        HealthUrl = 'http://127.0.0.1:8081/api/v1/ping'
    }
}

if ($WhatIfPreference) {
    Write-Host '部署计划（-WhatIf，不执行任何操作）：'
    foreach ($service in $selectedServices) {
        $entry = $serviceMap[$service]
        foreach ($targetHost in $entry.Hosts) {
            Write-Host ("  {0,-10} -> {1}  /opt/nightim/{0}/{0}.jar  重启 {2}" -f $service, $targetHost, $entry.Unit)
        }
    }
    if ($ApplyMigrations) {
        Write-Host ("  数据库迁移 -> {0}  {1}" -f $DbHost, $MigrationFile)
    }
    return
}

$sshOptions = @(
    '-o', 'ConnectTimeout=10',
    '-o', 'StrictHostKeyChecking=accept-new',
    '-p', "$SshPort"
)
if ($NonInteractive) {
    $sshOptions += @('-o', 'BatchMode=yes')
}

$scpOptions = @(
    '-o', 'ConnectTimeout=10',
    '-o', 'StrictHostKeyChecking=accept-new',
    '-P', "$SshPort"
)
if ($NonInteractive) {
    $scpOptions += @('-o', 'BatchMode=yes')
}

$sudoPrefix = if ($Sudo) { 'sudo -n ' } else { '' }

function Invoke-RemoteScript {
    param(
        [Parameter(Mandatory = $true)][string]$ComputerName,
        [Parameter(Mandatory = $true)][string]$Script,
        [string]$RemoteUser = $SshUser
    )
    # 远程脚本走 stdin（bash -s），避免多行参数在 Windows OpenSSH 下被拆散。
    # Windows 换行必须转成 LF，否则 CR 会被 bash 当成参数的一部分（如 nightim-core\r）。
    # PowerShell 管道还会把最后一个换行写成 CRLF，用一行注释吸收掉这个 CR。
    $normalized = $Script -replace "`r`n", "`n" -replace "`r", "`n"
    # 结尾不加换行，让 PowerShell 追加的 CRLF 落在注释行内，避免产生 \r 空行。
    $normalized = $normalized.TrimEnd("`n") + "`n# remote-script-end"
    $normalized | & ssh @sshOptions "$RemoteUser@$ComputerName" 'bash -s'
    if ($LASTEXITCODE -ne 0) {
        throw "远程命令失败: $RemoteUser@$ComputerName（退出码 $LASTEXITCODE）"
    }
}

function Copy-ToRemote {
    param(
        [Parameter(Mandatory = $true)][string]$ComputerName,
        [Parameter(Mandatory = $true)][string]$LocalPath,
        [Parameter(Mandatory = $true)][string]$RemotePath,
        [string]$RemoteUser = $SshUser
    )
    & scp @scpOptions $LocalPath "$RemoteUser@${ComputerName}:$RemotePath"
    if ($LASTEXITCODE -ne 0) {
        throw "上传失败: $LocalPath -> $RemoteUser@${ComputerName}:$RemotePath"
    }
}

function Get-ServiceJar {
    param([Parameter(Mandatory = $true)][string]$Service)
    $targetDir = Join-Path $repoRoot "$Service\target"
    if (-not (Test-Path -LiteralPath $targetDir)) {
        throw "找不到构建目录: $targetDir，请先执行不带 -SkipBuild 的部署。"
    }
    $jar = Get-ChildItem -LiteralPath $targetDir -Filter "$Service-*.jar" -File |
        Where-Object { $_.Name -notlike '*.original' } |
        Sort-Object LastWriteTime -Descending |
        Select-Object -First 1
    if (-not $jar) {
        throw "找不到 $Service 的可执行 jar，请先执行 Maven package。"
    }
    return $jar.FullName
}

function Assert-SqlIdentifier {
    param([string]$Value, [string]$Name)
    if ($Value -notmatch '^[A-Za-z0-9_]+$') {
        throw "$Name 只允许字母、数字和下划线: $Value"
    }
}

function Invoke-Migration {
    if (-not (Test-Path -LiteralPath $MigrationFile)) {
        throw "找不到迁移文件: $MigrationFile"
    }
    $password = $env:NIGHT_IM_MYSQL_PASSWORD
    if (-not $password) {
        throw '未设置 NIGHT_IM_MYSQL_PASSWORD，无法执行数据库迁移。'
    }

    Assert-SqlIdentifier -Value $Database -Name 'Database'
    Assert-SqlIdentifier -Value $DbUser -Name 'DbUser'
    Assert-SqlIdentifier -Value $MigrationCheckTable -Name 'MigrationCheckTable'
    Assert-SqlIdentifier -Value $MigrationCheckColumn -Name 'MigrationCheckColumn'

    $remoteSql = "/tmp/nightim-migration-$([guid]::NewGuid().ToString('N')).sql"
    Write-Host "上传迁移 SQL: $MigrationFile -> ${DbHost}:$remoteSql"
    Copy-ToRemote -ComputerName $DbHost -LocalPath $MigrationFile -RemotePath $remoteSql -RemoteUser $DbSshUser

    # 密码通过 stdin 里的 export 传给 mysql，不进入命令行和进程列表。
    $escapedPassword = $password.Replace("'", "'\''")
    $script = @'
set -e
export MYSQL_PWD='__PASSWORD__'
MYSQL_BIN='__MYSQLCLIENT__'
if [ ! -x "$MYSQL_BIN" ]; then
  MYSQL_BIN=$(command -v mysql || true)
fi
if [ -z "$MYSQL_BIN" ]; then
  echo "找不到 mysql 客户端，请用 -MysqlClient 指定路径" >&2
  rm -f __SQLFILE__
  exit 1
fi
mysql_base="$MYSQL_BIN -h 127.0.0.1 -P __DBPORT__ -u '__DBUSER__'"
exists=$($mysql_base -N -B -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='__DBNAME__' AND table_name='__TABLE__' AND column_name='__COLUMN__'")
if [ "$exists" != "0" ]; then
  echo "迁移已应用，跳过: __DBNAME__.__TABLE__.__COLUMN__"
  rm -f __SQLFILE__
  exit 0
fi
$mysql_base '__DBNAME__' < __SQLFILE__
rm -f __SQLFILE__
applied=$($mysql_base -N -B -e "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema='__DBNAME__' AND table_name='__TABLE__' AND column_name='__COLUMN__'")
if [ "$applied" != "1" ]; then
  echo "迁移执行后未找到目标列: __DBNAME__.__TABLE__.__COLUMN__" >&2
  exit 1
fi
echo "迁移完成: __DBNAME__.__TABLE__.__COLUMN__"
'@

    $script = $script.
        Replace('__PASSWORD__', $escapedPassword).
        Replace('__DBPORT__', "$DbPort").
        Replace('__MYSQLCLIENT__', $MysqlClient).
        Replace('__DBUSER__', $DbUser).
        Replace('__DBNAME__', $Database).
        Replace('__TABLE__', $MigrationCheckTable).
        Replace('__COLUMN__', $MigrationCheckColumn).
        Replace('__SQLFILE__', $remoteSql)

    Write-Host "执行数据库迁移: $DbHost / $Database"
    Invoke-RemoteScript -ComputerName $DbHost -Script $script -RemoteUser $DbSshUser
}

function Deploy-ServiceHost {
    param(
        [Parameter(Mandatory = $true)][string]$Service,
        [Parameter(Mandatory = $true)][string]$TargetHost
    )

    $entry = $serviceMap[$Service]
    $localJar = Get-ServiceJar -Service $Service
    $remoteJar = "/opt/nightim/$Service/$Service.jar"
    $tempJar = "$remoteJar.new"
    $backupJar = "$remoteJar.bak-$(Get-Date -Format 'yyyyMMdd-HHmmss')"

    if (-not $PSCmdlet.ShouldProcess("$TargetHost / $($entry.Unit)", "上传并重启")) {
        return
    }

    Write-Host ("[{0}] {1} 上传 {2} -> {3}:{4}" -f $Service, $TargetHost, (Split-Path -Leaf $localJar), $TargetHost, $tempJar)
    Copy-ToRemote -ComputerName $TargetHost -LocalPath $localJar -RemotePath $tempJar

    $restartScript = @'
set -e
if [ -f "__REMOTE_JAR__" ]; then cp -p "__REMOTE_JAR__" "__BACKUP_JAR__"; fi
mv -f "__TEMP_JAR__" "__REMOTE_JAR__"
__SUDO__systemctl restart __UNIT__
'@
    $restartScript = $restartScript.
        Replace('__REMOTE_JAR__', $remoteJar).
        Replace('__BACKUP_JAR__', $backupJar).
        Replace('__TEMP_JAR__', $tempJar).
        Replace('__UNIT__', $entry.Unit).
        Replace('__SUDO__', $sudoPrefix)

    Write-Host ("[{0}] {1} 备份旧 jar 并重启 {2}" -f $Service, $TargetHost, $entry.Unit)
    Invoke-RemoteScript -ComputerName $TargetHost -Script $restartScript

    $attempts = [Math]::Max(1, [int][Math]::Ceiling($HealthTimeoutSeconds / 2))
    $healthScript = @'
for i in $(seq 1 __ATTEMPTS__); do
  if __SUDO__systemctl is-active --quiet __UNIT__ && curl -fsS --max-time 3 __HEALTH_URL__ >/dev/null 2>&1; then
    echo "健康检查通过: __UNIT__"
    exit 0
  fi
  sleep 2
done
echo "健康检查失败: __UNIT__" >&2
__SUDO__systemctl status __UNIT__ --no-pager || true
__SUDO__journalctl -u __UNIT__ -n 80 --no-pager || true
exit 1
'@
    $healthScript = $healthScript.
        Replace('__ATTEMPTS__', "$attempts").
        Replace('__UNIT__', $entry.Unit).
        Replace('__HEALTH_URL__', $entry.HealthUrl).
        Replace('__SUDO__', $sudoPrefix)

    try {
        Invoke-RemoteScript -ComputerName $TargetHost -Script $healthScript
    } catch {
        throw "服务 $($entry.Unit) 在 $TargetHost 启动失败。旧 jar 备份: $backupJar。可回滚：cp -p $backupJar $remoteJar && $($sudoPrefix)systemctl restart $($entry.Unit)"
    }
    Write-Host ("[{0}] {1} 部署完成，健康检查通过" -f $Service, $TargetHost)
}

function Deploy-Service {
    param([Parameter(Mandatory = $true)][string]$Service)

    $entry = $serviceMap[$Service]
    foreach ($targetHost in $entry.Hosts) {
        Deploy-ServiceHost -Service $Service -TargetHost $targetHost
    }
}

if (-not $SkipBuild) {
    $mvn = Get-Command mvn -ErrorAction SilentlyContinue
    if (-not $mvn) {
        throw '找不到 mvn，请先安装 Maven 或把 bin 目录加入 PATH。'
    }
    Write-Host '开始构建：mvn -DskipTests package'
    Push-Location $repoRoot
    try {
        & $mvn.Source -q -DskipTests package
        if ($LASTEXITCODE -ne 0) {
            throw "Maven 构建失败，退出码 $LASTEXITCODE。"
        }
    } finally {
        Pop-Location
    }
    Write-Host '构建完成'
} else {
    Write-Host '跳过构建，使用现有 target 产物'
}

if ($ApplyMigrations) {
    if (-not $PSCmdlet.ShouldProcess("$DbHost / $Database", '执行数据库迁移')) {
        return
    }
    Invoke-Migration
} else {
    Write-Host '未指定 -ApplyMigrations，跳过数据库迁移'
}

foreach ($service in $selectedServices) {
    Deploy-Service -Service $service
}

Write-Host ''
Write-Host '全部服务部署完成：'
foreach ($service in $selectedServices) {
    $entry = $serviceMap[$service]
    Write-Host ("  {0,-10} {1}  {2}  {3}" -f $service, ($entry.Hosts -join ','), $entry.Unit, $entry.HealthUrl)
}
Write-Host '回滚：把 /opt/nightim/<service>/<service>.jar.bak-<时间> 复制回 <service>.jar，再 systemctl restart 对应服务。'
