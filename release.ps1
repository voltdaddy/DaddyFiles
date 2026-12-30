# Makes a release: both apps, and the signed list that they look at for updates.
#
#   .\release.ps1            builds and checks everything into dist\
#   .\release.ps1 -Publish   the same, then puts it on GitHub, where every app finds it
#   .\release.ps1 -Trial     the same, but marked as a trial, which the apps do not see
#
# Before: raise the version in Cargo.toml, write what is new into CHANGELOG.md, commit and push.
# Needs the folder keys\, which is not in git.
param([switch]$Publish, [switch]$Trial)
$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
function Stop-With([string]$why) { Write-Host $why -ForegroundColor Red; exit 1 }
# Windows PowerShell takes every word that a program says on its second channel for an error.
function Invoke-Tool([string]$line) { cmd /c "$line 2>&1" | ForEach-Object { $script:said += , "$_" }; if ($LASTEXITCODE) { $script:said | Select-Object -Last 25; Stop-With "This did not work: $line" }; $script:said = @() }
$said = @()

$version = [regex]::Match((Get-Content Cargo.toml -Raw), '(?m)^version = "([\d.]+)"').Groups[1].Value
$news = [regex]::Match((Get-Content CHANGELOG.md -Raw -Encoding UTF8), "(?ms)^## $([regex]::Escape($version))\s*(.+?)(?=^## |\z)").Groups[1].Value
$notes = @([regex]::Matches($news, '(?m)^- (.+?)\s*$') | ForEach-Object { $_.Groups[1].Value })
if (-not $notes) { Stop-With "CHANGELOG.md says nothing about $version" }
foreach ($k in 'daddyfiles.jks', 'keystore.properties', 'update.key') { if (-not (Test-Path "keys\$k")) { Stop-With "keys\$k is missing. Without the right keys nobody could install the update." } }
if ($Publish -or $Trial) {
    if (git status --porcelain) { Stop-With 'There are changes that are not committed.' }
    git fetch -q origin
    if ((git rev-parse HEAD) -ne (git rev-parse origin/main)) { Stop-With 'This is not what is on GitHub. Push first.' }
}
"DaddyFiles $version"
$began = Get-Date

'Tests'
Invoke-Tool 'cargo test'
'PC app'
Push-Location desktop; Invoke-Tool 'npm ci'; Invoke-Tool 'npm test'; Invoke-Tool 'npm run tauri build -- --no-bundle'; Pop-Location
# Without its helper in the background, which would hold on to the output and never let this script go on.
'Phone app'
Push-Location android; Invoke-Tool '.\gradlew.bat testDebugUnitTest -Pnorust --no-daemon --console=plain'; Invoke-Tool '.\gradlew.bat assembleRelease --no-daemon --console=plain'; Pop-Location

New-Item -ItemType Directory -Force dist | Out-Null
Remove-Item dist\* -Force
$apk = "dist\DaddyFiles-$version.apk"; $exe = 'dist\DaddyFiles.exe'
Copy-Item android\app\build\outputs\apk\release\app-release.apk $apk
Copy-Item target\release\DaddyFiles.exe $exe

# An app with another key could not take the place of the one that people have.
$tools = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools" | Sort-Object { [version]($_.Name -replace '[^\d.].*', '') } | Select-Object -Last 1
$who = cmd /c "`"$($tools.FullName)\apksigner.bat`" verify --print-certs $apk 2>&1"
if ("$who" -notmatch 'CN=VoltDaddy') { Stop-With 'The phone app is not signed with the key of DaddyFiles.' }
if ((Get-Item $exe).VersionInfo.ProductVersion -notlike "$version*") { Stop-With "The PC app is $((Get-Item $exe).VersionInfo.ProductVersion), not $version" }

# Each kind of phone has its own library inside, and all of them must be from this very build.
Get-ChildItem android\app\build\rust -Recurse -Filter *.so | ForEach-Object { if ($_.LastWriteTime -lt $began) { Stop-With "$($_.FullName) is left over from an earlier build." } }

function Get-Entry($path) { [ordered]@{ name = (Split-Path $path -Leaf); size = (Get-Item $path).Length; sha256 = (Get-FileHash $path -Algorithm SHA256).Hash.ToLower() } }
$list = [ordered]@{ version = $version; notes = $notes; android = (Get-Entry $apk); windows = (Get-Entry $exe) } | ConvertTo-Json -Depth 4
[IO.File]::WriteAllText("$PWD\dist\update.json", $list, (New-Object Text.UTF8Encoding $false))
Invoke-Tool 'cargo run -q -p dfiles -- update-sign keys\update.key dist\update.json dist\update.sig'
Invoke-Tool 'cargo run -q -p dfiles -- update-check dist\update.json dist\update.sig 0.0.0'
Get-ChildItem dist | ForEach-Object { "  $($_.Name)  $([math]::Round($_.Length / 1MB, 1)) MB" }

if ($Publish -or $Trial) {
    [IO.File]::WriteAllText("$PWD\dist\notes.md", "$($news.Trim())`n`n**Phone:** DaddyFiles-$version.apk. **PC:** DaddyFiles.exe, which needs no installing.`nWindows may warn that it does not know the program: More info, Run anyway.`n", (New-Object Text.UTF8Encoding $false))
    $how = if ($Trial) { '--prerelease' } else { '--latest' }
    gh release create "v$version" $apk $exe dist\update.json dist\update.sig --title "DaddyFiles $version" --notes-file dist\notes.md --target (git rev-parse HEAD) $how
    if ($LASTEXITCODE) { Stop-With 'GitHub did not take it.' }
} else { 'Nothing was published. -Publish does that.' }
