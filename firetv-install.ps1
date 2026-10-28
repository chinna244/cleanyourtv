# Fire TV: build the launcher, install it, and switch on the Home redirect (HomeKeyService).
# Fire OS ignores set-home-activity, so launcher\build-and-install.ps1 does not apply there.
# Android switches accessibility services off on every reinstall, so this turns it back on each time.
# Usage: .\firetv-install.ps1 [-TvHost 192.168.1.147]
param([string]$TvHost = '192.168.1.147')
$ErrorActionPreference = 'Stop'
$OutputEncoding = New-Object System.Text.UTF8Encoding $false
if (-not $env:JAVA_HOME) { $env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-17.0.20.101-hotspot' }
$env:TV_HOST = $TvHost
$py = "$PSScriptRoot\tools\venv\Scripts\python.exe"; $tv = "$PSScriptRoot\tools\tv.py"

Push-Location "$PSScriptRoot\launcher"
try {
    $ErrorActionPreference = 'Continue'
    # The R8 step sometimes fails when started from PowerShell and passes on a rerun.
    foreach ($try in 1..3) {
        .\gradlew.bat assembleRelease -q --console=plain 2>&1 | Out-Null
        if ($LASTEXITCODE -eq 0) { break }
        Start-Sleep 3
    }
    if ($LASTEXITCODE -ne 0) { throw 'Gradle build failed (run .\gradlew.bat assembleRelease in launcher\ to see why)' }
} finally { Pop-Location; $ErrorActionPreference = 'Stop' }

& $py -I "$PSScriptRoot\tools\b64push.py" "$PSScriptRoot\launcher\app\build\outputs\apk\release\app-release.apk" /data/local/tmp/tvhome.apk | Select-String 'MATCH'
@(
    'pm install -r /data/local/tmp/tvhome.apk',
    'rm -f /data/local/tmp/tvhome.apk',
    'pm grant com.gathin.tvhome android.permission.ACCESS_FINE_LOCATION 2>/dev/null; echo location-granted',
    # Home from the system log. The grant survives reinstalls; the log group comes with a process started
    # after it, so on the very first install the log watch starts only from the next install (or reboot).
    # Do not force-stop to get there sooner: Fire OS then leaves the accessibility service stuck "binding".
    'pm grant com.gathin.tvhome android.permission.READ_LOGS 2>/dev/null; echo logs-granted',
    'settings put secure enabled_accessibility_services com.gathin.tvhome/.HomeKeyService',
    'settings put secure accessibility_enabled 1',
    'settings get secure enabled_accessibility_services',
    # Started the way HomeKeyService's Home does (by package, not component): with -n Android files it as an
    # ordinary task, and the next Home press starts a second MainActivity next to it.
    "am start -W -a android.intent.action.MAIN -c android.intent.category.HOME -f 0x10200000 com.gathin.tvhome | grep -E '^(Status|Error)'",
    'sleep 2; dumpsys accessibility | grep -E "Bound services"',
    'grep Groups /proc/$(pidof com.gathin.tvhome)/status'
) | & $py -I $tv --batch
