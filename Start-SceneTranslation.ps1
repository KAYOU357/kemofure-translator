param(
    [string]$RuntimeDirectory = $PSScriptRoot,
    [string]$ModelPath,
    [string]$AdbPath,
    [switch]$Stop
)

$ErrorActionPreference = 'Stop'
$runtime = (Resolve-Path -LiteralPath $RuntimeDirectory).Path
$adb = $AdbPath
if (-not $adb) {
    $candidates = @(Join-Path $runtime 'platform-tools\adb.exe')
    if ($env:ANDROID_HOME) {
        $candidates += Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
    }
    $adb = $candidates | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
    if (-not $adb) {
        $adb = (Get-Command adb.exe -ErrorAction SilentlyContinue).Source
    }
}
$port = 18765
$alias = 'kemofure-dialogue'
$stateFile = Join-Path $runtime 'kemofure-server.pid'

if ($Stop) {
    if ($adb) {
        & $adb -d reverse --remove "tcp:$port" 2>$null
    }
    if (Test-Path -LiteralPath $stateFile) {
        $serverId = [int](Get-Content -LiteralPath $stateFile)
        $process = Get-CimInstance Win32_Process -Filter "ProcessId = $serverId"
        if ($process.Name -eq 'llama-server.exe' -and $process.CommandLine -match '--alias kemofure-dialogue') {
            Stop-Process -Id $serverId
        }
        Remove-Item -LiteralPath $stateFile
    }
    return
}

if (-not $adb) {
    throw 'Install Android SDK Platform-Tools or pass -AdbPath with the location of adb.exe.'
}
& $adb -d get-state | Out-Null
if ($LASTEXITCODE -ne 0) {
    throw 'Connect one Android phone and authorize USB debugging.'
}
$server = Get-Item -LiteralPath (Join-Path $runtime 'llama\llama-server.exe')
$model = (Resolve-Path -LiteralPath $(if ($ModelPath) { $ModelPath } else {
    Join-Path $runtime 'Hy-MT3-1.8B-Q4_K_M.gguf'
})).Path

$serverUrl = "http://127.0.0.1:$port"
function Get-SceneModel {
    try {
        $response = Invoke-RestMethod "$serverUrl/v1/models" -TimeoutSec 2
        return $response.data.id
    } catch {
        return $null
    }
}

$existing = Get-SceneModel
if ($existing -and $existing -ne $alias) {
    throw "Loopback port $port is already used by a different model."
}
if ($existing -ne $alias) {
    $serverArguments = @('-m', ('"{0}"' -f $model), '--alias', $alias, '--host', '127.0.0.1',
        '--port', $port, '--ctx-size', '1536', '--parallel', '1', '--n-gpu-layers', '99',
        '--log-disable', '--no-webui')
    $serverProcess = Start-Process -FilePath $server.FullName -WorkingDirectory $server.DirectoryName -ArgumentList $serverArguments -WindowStyle Hidden -PassThru
    $serverProcess.Id | Set-Content -LiteralPath $stateFile
    $deadline = (Get-Date).AddSeconds(45)
    do {
        if ($serverProcess.HasExited) {
            throw "Local model process exited with code $($serverProcess.ExitCode)."
        }
        Start-Sleep -Milliseconds 750
    } while ((Get-SceneModel) -ne $alias -and (Get-Date) -lt $deadline)
    if ((Get-SceneModel) -ne $alias) {
        Stop-Process -Id $serverProcess.Id
        Remove-Item -LiteralPath $stateFile
        throw 'Local model did not become ready in time.'
    }
}

& $adb -d reverse "tcp:$port" "tcp:$port"
if ($LASTEXITCODE -ne 0) {
    throw 'Reconnect the authorized Android phone, then rerun this script.'
}
Write-Host 'The local translation model is ready. Enable the USB mode in the phone app.'
