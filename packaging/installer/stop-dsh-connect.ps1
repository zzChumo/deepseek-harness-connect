# Stop any running DSH Connect instances before installing or upgrading files.
# Invoked silently by the Windows NSIS installer (DSH-Connect.nsi) with
# DSH_INSTDIR and optional DSH_PREV_INSTDIR set in the environment.
$ErrorActionPreference = 'SilentlyContinue'

$installDirs = @(
    $env:DSH_INSTDIR,
    $env:DSH_PREV_INSTDIR
) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) } | ForEach-Object {
    ($_.TrimEnd('\', '/') + '\app\').ToLowerInvariant()
} | Select-Object -Unique

$excludeIds = New-Object 'System.Collections.Generic.HashSet[int]'
$null = $excludeIds.Add([int]$PID)
try {
    $selfProc = Get-CimInstance -ClassName Win32_Process -Filter "ProcessId = $PID" -ErrorAction SilentlyContinue
    if ($selfProc -and $selfProc.ParentProcessId) {
        $null = $excludeIds.Add([int]$selfProc.ParentProcessId)
    }
} catch {}

$targetIds = New-Object 'System.Collections.Generic.HashSet[int]'

# Primary scan via CIM (inspects both ExecutablePath and CommandLine).
try {
    $cimProcs = Get-CimInstance -ClassName Win32_Process -ErrorAction Stop
    foreach ($proc in $cimProcs) {
        $procId = [int]$proc.ProcessId
        if ($excludeIds.Contains($procId)) { continue }

        $exe = if ($proc.ExecutablePath) { $proc.ExecutablePath.ToLowerInvariant() } else { '' }
        $cmd = if ($proc.CommandLine) { $proc.CommandLine } else { '' }
        $name = if ($proc.Name) { $proc.Name } else { '' }

        $matched = $false
        if ($exe) {
            foreach ($dir in $installDirs) {
                if ($exe.StartsWith($dir)) {
                    $matched = $true
                    break
                }
            }
        }
        if (-not $matched -and $name -match '^javaw?\.exe$') {
            if ($cmd -match 'com\.labteto\.dshmobile\.desktop\.MainKt' -or
                $cmd -match 'DSH Connect[\\/]app[\\/]app\.jar') {
                $matched = $true
            }
        }
        if ($matched) {
            $null = $targetIds.Add($procId)
        }
    }
} catch {}

# Fallback scan without WMI/CIM: match any process whose executable lives under <InstallDir>\app\.
try {
    foreach ($p in (Get-Process -ErrorAction SilentlyContinue)) {
        $procId = [int]$p.Id
        if ($excludeIds.Contains($procId) -or $targetIds.Contains($procId)) { continue }
        $path = $null
        try { $path = $p.Path } catch {}
        if (-not $path) { continue }
        $lower = $path.ToLowerInvariant()
        foreach ($dir in $installDirs) {
            if ($lower.StartsWith($dir)) {
                $null = $targetIds.Add($procId)
                break
            }
        }
    }
} catch {}

if ($targetIds.Count -eq 0) {
    exit 0
}

$ids = @($targetIds)

# Ask GUI windows to close gracefully first (lets Compose save state and remove tray icons).
$gracefulSent = $false
foreach ($id in $ids) {
    try {
        $pObj = Get-Process -Id $id -ErrorAction SilentlyContinue
        if ($pObj -and $pObj.MainWindowHandle -ne [IntPtr]::Zero) {
            if ($pObj.CloseMainWindow()) {
                $gracefulSent = $true
            }
        }
    } catch {}
}

if ($gracefulSent) {
    $deadline = (Get-Date).AddSeconds(3)
    while ((Get-Date) -lt $deadline) {
        $alive = @()
        foreach ($id in $ids) {
            if (Get-Process -Id $id -ErrorAction SilentlyContinue) {
                $alive += $id
            }
        }
        if ($alive.Count -eq 0) {
            Start-Sleep -Milliseconds 200
            exit 0
        }
        Start-Sleep -Milliseconds 150
    }
}

# Force-terminate any remaining processes and wait for file handles to release.
$forceKilled = @()
foreach ($id in $ids) {
    if (Get-Process -Id $id -ErrorAction SilentlyContinue) {
        Stop-Process -Id $id -Force -ErrorAction SilentlyContinue
        $forceKilled += $id
    }
}

if ($forceKilled.Count -gt 0) {
    Wait-Process -Id $forceKilled -Timeout 5 -ErrorAction SilentlyContinue
    Start-Sleep -Milliseconds 300
}

exit 0
