# Start smart-home gateway locally.
# Loads gitignored .env first (HA_URL / HA_TOKEN / JWT_SECRET ...).
# Falls back to reading HA_TOKEN from the N1 gateway container when missing.
Set-Location 'D:\qoderWorkSpace\smart-home-gateway'
# Drop inherited DB/space env from stale shells so local runs always use the real DB unless .env says otherwise
Remove-Item Env:DATABASE_URL -ErrorAction SilentlyContinue
Remove-Item Env:FAMILY_SPACE_DIR -ErrorAction SilentlyContinue
$envFile = Join-Path (Get-Location) '.env'
if (Test-Path $envFile) {
  Get-Content $envFile | ForEach-Object {
    $line = $_.Trim()
    if ($line -and -not $line.StartsWith('#') -and $line -match '^([^=]+)=(.*)$') {
      Set-Item -Path "env:$($Matches[1])" -Value $Matches[2]
    }
  }
}
if (-not $env:HA_TOKEN) {
  $lines = ssh -o BatchMode=yes root@192.168.1.183 "docker inspect smart-home-gateway --format '{{range .Config.Env}}{{println .}}{{end}}'"
  $tokenLine = $lines | Where-Object { $_ -like 'HA_TOKEN=*' } | Select-Object -First 1
  if (-not $tokenLine) {
    Write-Output 'TOKEN_NOT_FOUND: set HA_TOKEN in .env or $env:HA_TOKEN before running this script'
    exit 1
  }
  $env:HA_TOKEN = $tokenLine.Substring(9)
}
if (-not $env:HA_URL) { $env:HA_URL = 'http://192.168.1.183:8123' }
if (-not $env:JWT_SECRET) {
  $bytes = New-Object byte[] 32
  [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
  $env:JWT_SECRET = [Convert]::ToBase64String($bytes)
}
if (-not $env:DATABASE_BACKUP_ENABLED) { $env:DATABASE_BACKUP_ENABLED = 'false' }
& 'D:\new\jdk\bin\java.exe' -jar 'target\smart-home-gateway-0.1.0-SNAPSHOT.jar'
