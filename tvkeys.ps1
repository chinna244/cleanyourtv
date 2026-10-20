# Send remote keys to the TV, then print the focused window and save a screenshot.
# Usage: .\tvkeys.ps1 -Name step1 HOME DPAD_UP DPAD_CENTER
param([Parameter(Position = 0)][string]$Name = 'snap', [Parameter(ValueFromRemainingArguments = $true)][string[]]$Keys, [int]$Wait = 3)
$env:TV_HOST = '192.168.1.147'
$py = "$PSScriptRoot\tools\venv\Scripts\python.exe"; $tv = "$PSScriptRoot\tools\tv.py"
$cmds = @($Keys | ForEach-Object { "input keyevent KEYCODE_$_; sleep 1" }) +
    "sleep $Wait" + 'dumpsys window | grep mCurrentFocus' + 'screencap -p /sdcard/s.png'
$cmds | & $py -I $tv --batch | Select-String 'mCurrentFocus'
& $py -I $tv --pull /sdcard/s.png "$PSScriptRoot\backup\$Name.png" | Out-Null
