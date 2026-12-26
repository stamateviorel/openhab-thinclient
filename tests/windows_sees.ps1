# Runs on the Windows desktop (inside the RDP session) and writes down what Windows gets from the thin client.
#   android-app/scripts/testrig.sh push docker/openhab-thinclient/tests/windows_sees.ps1
#   android-app/scripts/testrig.sh run 'powershell -NoProfile -ExecutionPolicy Bypass -File C:\test\windows_sees.ps1'   ->  C:\test\windows_sees.txt
Add-Type -AssemblyName System.Windows.Forms
Add-Type -Namespace N -Name W -MemberDefinition '[DllImport("winmm.dll")] public static extern int waveInGetNumDevs(); [DllImport("winmm.dll")] public static extern int waveOutGetNumDevs(); [DllImport("user32.dll")] public static extern IntPtr GetKeyboardLayout(uint t);'
$o = 'C:\test\windows_sees.tmp'
"client      $((Get-ItemProperty "HKCU:\Volatile Environment\$((Get-Process -Id $PID).SessionId)" -ea 0).CLIENTNAME) $((Get-ItemProperty "HKCU:\Volatile Environment\$((Get-Process -Id $PID).SessionId)" -ea 0).SESSIONNAME)" | Out-File $o -Encoding utf8
"screens     " + (([System.Windows.Forms.Screen]::AllScreens | % { "$($_.Bounds.Width)x$($_.Bounds.Height)+$($_.Bounds.X)+$($_.Bounds.Y)$(if ($_.Primary) {'*'})" }) -join ' ') | Out-File $o -Append -Encoding utf8
"keyboard    " + ('{0:x8}' -f ([N.W]::GetKeyboardLayout(0).ToInt64() -band 0xffffffff)) | Out-File $o -Append -Encoding utf8
"sound       out $([N.W]::waveOutGetNumDevs()) in $([N.W]::waveInGetNumDevs())" | Out-File $o -Append -Encoding utf8
"camera      " + ((Get-PnpDevice -Class RDCamera,Camera -PresentOnly -ea 0 | % { "$($_.FriendlyName) ($($_.Status))" }) -join '; ') | Out-File $o -Append -Encoding utf8
"drives      " + ((net view \\tsclient 2>&1 | Select-String 'Disk|Schijf' | % { ($_ -split '\s+')[0] }) -join ' ') | Out-File $o -Append -Encoding utf8
"stick       " + ((Get-ChildItem \\tsclient\*\test.txt -ea 0 | % { "$($_.FullName): $(Get-Content $_)" }) -join '; ') + $(if (Test-Path \\tsclient\WERFSTICK\test.txt) { Get-Content \\tsclient\WERFSTICK\test.txt; "door Windows geschreven" | Out-File \\tsclient\WERFSTICK\windows.txt -Encoding ascii }) | Out-File $o -Append -Encoding utf8
$job = Start-Job { certutil -scinfo -silent }; $null = Wait-Job $job -Timeout 25; $s = Receive-Job $job
"cardreader  " + (($s | Select-String 'Reader|Lezer|Status|Card:|Kaart|ATR|^\s+3b' | select -First 10 | % { $_.Line.Trim() }) -join ' | ') | Out-File $o -Append -Encoding utf8
(New-Object System.Media.SoundPlayer 'C:\Windows\Media\tada.wav').PlaySync()
"clipboard" | Set-Clipboard; Set-Clipboard "van Windows é€"
"done" | Out-File $o -Append -Encoding utf8
Move-Item $o C:\test\windows_sees.txt -Force
