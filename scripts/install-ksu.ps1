# Installs dist\hush-ksu-<version>.zip on the prepared phone and activates it without a reboot.
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
function Invoke-Phone([string[]]$Arguments) {
    $result = @(& adb.exe @Arguments 2>&1)
    if ($LASTEXITCODE -ne 0) {throw ($result -join "`n")}
    return ($result -join "`n").Trim()
}
$expected = (Get-Content -LiteralPath (Join-Path $project 'backup\device-id.txt') -Raw).Trim()
if ((Invoke-Phone @('get-serialno')) -ne $expected) {throw 'This installation is prepared for another phone.'}
$version = (Select-String -LiteralPath (Join-Path $project 'ksu-module\module.prop') -Pattern '^version=([0-9.]+)$').Matches.Groups[1].Value
$package = "/data/local/tmp/hush-ksu-$version.zip"
$activate = '/data/local/tmp/hush-activate.sh'
try {
    $null = Invoke-Phone @('push',(Join-Path $project "dist\hush-ksu-$version.zip"),$package)
    $null = Invoke-Phone @('push',(Join-Path $PSScriptRoot 'activate-ksu-now.sh'),$activate)
    Write-Output (Invoke-Phone @('shell','su','-c',"/data/adb/ksud module install $package"))
    Write-Output (Invoke-Phone @('shell','su','-c',"sh $activate"))
} finally {
    $null = & adb.exe shell su -c "rm -f $package $activate /data/local/tmp/hush-ksu-*.zip /data/local/tmp/regionguard-activate-now.sh" 2>&1
}
