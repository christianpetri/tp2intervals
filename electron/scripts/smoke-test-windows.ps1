$ErrorActionPreference = 'Stop'

if (-not $env:RUNNER_TEMP) {
    throw 'RUNNER_TEMP must point to an isolated temporary directory'
}
if (Get-NetTCPConnection -LocalPort 44864 -State Listen -ErrorAction SilentlyContinue) {
    throw 'The packaged application port 44864 is already in use'
}

$exe = Join-Path $PSScriptRoot '..\dist\win-unpacked\tp2intervals.exe'
$data = Join-Path $env:RUNNER_TEMP "tp2intervals-smoke-$([guid]::NewGuid())"
New-Item -ItemType Directory -Path $data | Out-Null
$listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, 0)
$listener.Start()
$debugPort = $listener.LocalEndpoint.Port
$listener.Stop()

$process = Start-Process -FilePath $exe -ArgumentList @(
    "--user-data-dir=`"$data`"",
    "--remote-debugging-port=$debugPort"
) -PassThru

try {
    $log = Join-Path $data 'logs\main.log'
    $ready = $false
    for ($i = 0; $i -lt 150; $i++) {
        Start-Sleep -Seconds 1
        $process.Refresh()
        if ($process.HasExited) {
            throw "Packaged application exited early with code $($process.ExitCode)"
        }
        if (Test-Path $log) {
            $text = Get-Content $log -Raw
            if ($text -match 'boot db location' -and -not $text.Contains($data)) {
                throw 'Packaged application is not using the isolated database'
            }
            if ($text.Contains($data) -and $text -match 'Creating main window \(boot ready event\)') {
                $ready = $true
                break
            }
        }
    }
    if (-not $ready) {
        throw 'Packaged application did not become ready in time'
    }

    $health = Invoke-RestMethod -Uri 'http://localhost:44864/actuator/health' -TimeoutSec 15
    if ($health.status -ne 'UP') {
        throw 'Packaged backend health check failed'
    }

    $pageReady = $false
    for ($i = 0; $i -lt 30; $i++) {
        if (Get-NetTCPConnection -LocalPort $debugPort -State Listen -ErrorAction SilentlyContinue) {
            $pages = Invoke-RestMethod -Uri "http://127.0.0.1:$debugPort/json" -TimeoutSec 5
            if ($pages | Where-Object { $_.type -eq 'page' -and $_.url -match '/browser/(?:index\.html)?#/config(?:[/?].*)?$' -and $_.title -eq 'tp2intervals' }) {
                $pageReady = $true
                break
            }
        }
        Start-Sleep -Seconds 1
    }
    if (-not $pageReady) {
        throw 'Packaged application page did not load'
    }
    Write-Output 'Packaged application started with an isolated database, healthy backend, and loaded UI.'
}
catch {
    if (Test-Path $log) {
        Get-Content $log | Select-Object -Last 40 | Write-Output
    }
    throw
}
finally {
    $processes = Get-CimInstance Win32_Process
    $ids = @($process.Id)
    for ($i = 0; $i -lt $ids.Count; $i++) {
        $parent = $ids[$i]
        $ids += @($processes | Where-Object { $_.ParentProcessId -eq $parent -and $_.ProcessId -notin $ids } | ForEach-Object { [int]$_.ProcessId })
    }
    [array]::Reverse($ids)
    foreach ($id in $ids) {
        if (Get-Process -Id $id -ErrorAction SilentlyContinue) {
            Stop-Process -Id $id -ErrorAction Stop
        }
    }
}
