# Standalone Windows PowerShell GUI helper. NOT an embedded dashboard feature.
# Stop endpoint, drain tasks, stop workers, then stop master BEFORE using it.
# No old files are deleted; starts only a fresh master server process.
param([string]$RepoRoot = 'D:\PDC Lab Project\Ransomware-Detection-App')
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing
[System.Windows.Forms.Application]::EnableVisualStyles()
$form = New-Object System.Windows.Forms.Form
$form.Text = 'RansomGuard | Safe session reset'
$form.ClientSize = New-Object System.Drawing.Size(540, 245)
$form.StartPosition = 'CenterScreen'
$form.BackColor = [System.Drawing.Color]::FromArgb(22, 29, 35)
$form.ForeColor = [System.Drawing.Color]::White
$label = New-Object System.Windows.Forms.Label
$label.Location = New-Object System.Drawing.Point(20, 20)
$label.Size = New-Object System.Drawing.Size(500, 75)
$label.Text = "Stop the endpoint, drain tasks, stop workers and stop the master first.`r`nStart a new database without deleting any earlier evidence.`r`nRestart worker and endpoint manually after the server starts."
$form.Controls.Add($label)
$button = New-Object System.Windows.Forms.Button
$button.Text = 'START FRESH SESSION'
$button.Location = New-Object System.Drawing.Point(20, 105)
$button.Size = New-Object System.Drawing.Size(500, 50)
$button.BackColor = [System.Drawing.Color]::FromArgb(163, 230, 53)
$button.ForeColor = [System.Drawing.Color]::Black
$button.FlatStyle = 'Flat'
$form.Controls.Add($button)
$status = New-Object System.Windows.Forms.Label
$status.Location = New-Object System.Drawing.Point(20, 170)
$status.Size = New-Object System.Drawing.Size(500, 62)
$status.Text = 'Ready. All application components must be stopped.'
$form.Controls.Add($status)
$button.Add_Click({
    try {
        $root = (Resolve-Path -LiteralPath $RepoRoot).Path
        $jar = Join-Path $root 'java-application\target\ransomguard-server-1.0.0.jar'
        if (-not (Test-Path -LiteralPath $jar -PathType Leaf)) { throw 'Server JAR missing. Build the project first.' }
        $null = Get-Command java.exe -ErrorAction Stop
        $listeners = Get-NetTCPConnection -State Listen -ErrorAction Stop | Where-Object { $_.LocalPort -in @(18080,15050) }
        if ($listeners) { throw 'Server/demo ports are occupied. Shut down the running components first.' }
        $choice = [System.Windows.Forms.MessageBox]::Show('Confirm that all endpoint agents and workers have stopped, and any queued analysis has completed. Existing databases will be preserved.', 'Confirm new session', 'OKCancel', 'Question')
        if ($choice -ne [System.Windows.Forms.DialogResult]::OK) { return }
        $db = Join-Path (Join-Path $root 'java-application\target') ('safe-cuda-demo-' + [guid]::NewGuid().ToString('N') + '.db')
        $quotedRoot = $root.Replace("'", "''")
        $quotedDb = $db.Replace("'", "''")
        $child = @"
Set-Location -LiteralPath '$quotedRoot'
`$env:RANSOMGUARD_HTTP_ADDRESS = '127.0.0.1'
`$env:RANSOMGUARD_HTTP_PORT = '18080'
`$env:RANSOMGUARD_TCP_PORT = '15050'
`$env:RANSOMGUARD_DB_PATH = '$quotedDb'
Write-Host 'New isolated database: $quotedDb'
java -jar java-application/target/ransomguard-server-1.0.0.jar
"@
        $encoded = [Convert]::ToBase64String([System.Text.Encoding]::Unicode.GetBytes($child))
        Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile','-NoExit','-EncodedCommand',$encoded) -WorkingDirectory $root
        $status.Text = 'Server launch requested. Check the new console and /api/v1/health. Restart workers and endpoint manually.'
        $button.Enabled = $false
    } catch {
        $status.Text = $_.Exception.Message
    }
})
[void]$form.ShowDialog()
