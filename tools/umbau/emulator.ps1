# emulator.ps1 - sorgt dafuer, dass der Umbau-Emulator WIRKLICH antwortet, und startet ihn sonst kalt neu.
#
# Direkt:      powershell -ExecutionPolicy Bypass -File tools\umbau\emulator.ps1    (Exit 0 = bereit)
# Im Runner:   per Dot-Source, dann EmulatorBereit.
#
# HERGANG: Am 26.12. und am 30.12.2026 hing der Emulator nach `adb reboot`. `adb devices` meldete ihn
# weiter als "device", jeder `adb shell` blieb aber stehen. Der Runner pruefte nur `adb devices` bzw.
# wartete einmal 5 min und gab dann auf - vier Tage Stillstand. Deshalb: Antwort MIT Zeitgrenze pruefen,
# einen haengenden Emulator beenden und OHNE Snapshot starten (bis zu 3 Versuche).
#
# Beendet wird nur ein Prozess, der genau dieses AVD faehrt. Bewusst nur ASCII (PowerShell 5.1).

$Emu = 'emulator-5554'
$Avd = 'CFAlarm_Umbau'
$Sdk = Join-Path $env:LOCALAPPDATA 'Android\Sdk'
$Adb = Join-Path $Sdk 'platform-tools\adb.exe'

if (-not (Get-Command Log -ErrorAction SilentlyContinue)) {
    function Log([string]$t) { Write-Host "$(Get-Date -Format 'HH:mm:ss')  $t" }
}

function AdbKurz([string]$argumente, [int]$sekunden = 15) {
    # Ausgabe von adb oder $null, wenn es nicht rechtzeitig antwortet.
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $Adb; $psi.Arguments = "-s $Emu $argumente"
    $psi.UseShellExecute = $false; $psi.RedirectStandardOutput = $true; $psi.CreateNoWindow = $true
    $p = [System.Diagnostics.Process]::Start($psi)
    $lesen = $p.StandardOutput.ReadToEndAsync()
    if (-not $p.WaitForExit($sekunden * 1000)) { try { $p.Kill() } catch {}; return $null }
    return $lesen.Result
}

function EmulatorAntwortet() { return "$(AdbKurz 'shell getprop sys.boot_completed')".Trim() -eq '1' }

function EmulatorEntsperren() {
    # Test-PIN 1234 (Emulator braucht eine Sperre fuer Direct-Boot-Tests, Memory env_emulator_needs_pin_for_directboot)
    # Android 17 (CFAlarm_Umbau) oeffnet die PIN-Eingabe erst nach Aus/An und Wischen, und `input text`
    # kommt dort nicht an - die Ziffern als Tastencodes (KEYCODE_1..4 = 8..11). Gemessen 22.11.2026.
    for ($v = 0; $v -lt 5; $v++) {
        if ("$(AdbKurz 'shell dumpsys trust')" -match 'deviceLocked=0') { return $true }
        foreach ($k in @(26, 26, 82)) { AdbKurz "shell input keyevent $k" | Out-Null; Start-Sleep -Milliseconds 800 }
        AdbKurz 'shell input swipe 540 2000 540 600 300' | Out-Null
        foreach ($k in @(8, 9, 10, 11, 66)) { AdbKurz "shell input keyevent $k" | Out-Null }
        Start-Sleep -Seconds 3
    }
    return "$(AdbKurz 'shell dumpsys trust')" -match 'deviceLocked=0'
}

function EmulatorBeenden() {
    $prozesse = @(Get-CimInstance Win32_Process -ErrorAction SilentlyContinue | Where-Object {
        $_.Name -match '^(emulator|qemu-system-.*)\.exe$' -and $_.CommandLine -match "-avd\s+$Avd(\s|$)" })
    foreach ($p in $prozesse) { Stop-Process -Id $p.ProcessId -Force -ErrorAction SilentlyContinue }
    if ($prozesse.Count -gt 0) { Start-Sleep -Seconds 5 }
}

function EmulatorBereit() {
    if ($DryRun) { Log 'DRYRUN: Emulator wuerde geprueft und bei Bedarf gestartet'; return $true }
    # Zwei Proben im Abstand: ein gerade normal bootendes Geraet nicht gleich abschiessen.
    if (EmulatorAntwortet) { return (EmulatorEntsperren) }
    if ("$(& $Adb devices)" -match $Emu) { Start-Sleep -Seconds 45; if (EmulatorAntwortet) { return (EmulatorEntsperren) } }

    $emuExe = Join-Path $Sdk 'emulator\emulator.exe'
    $avds = @(& $emuExe -list-avds 2>$null | ForEach-Object { "$_".Trim() })
    if ($avds -notcontains $Avd) {
        Log "Emulator-Geraet $Avd gibt es nicht (vorhanden: $($avds -join ', ')) - braucht den Eigentuemer"
        return $false
    }
    for ($versuch = 1; $versuch -le 3; $versuch++) {
        Log "Emulator antwortet nicht - Kaltstart, Versuch $versuch"
        EmulatorBeenden
        Start-Process -FilePath $emuExe -ArgumentList @('-avd', $Avd, '-timezone', 'Europe/Berlin', '-no-snapshot-load', '-no-snapshot-save') -WindowStyle Minimized
        $ende = (Get-Date).AddMinutes(5)
        while ((Get-Date) -lt $ende) {
            Start-Sleep -Seconds 5
            if (EmulatorAntwortet) {
                Start-Sleep -Seconds 10
                if (EmulatorEntsperren) { Log 'Emulator bereit'; return $true }
                Log 'Emulator laeuft, laesst sich aber nicht entsperren'
                break
            }
        }
    }
    Log "Emulator $Avd nach 3 Kaltstarts nicht bereit - braucht den Eigentuemer"
    return $false
}

if ($MyInvocation.InvocationName -ne '.') { if (EmulatorBereit) { exit 0 } else { exit 1 } }
