param(
    [switch]$Build,
    [switch]$Quiet
)

$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$Jdk = 'C:\Program Files\Java\jdk-25.0.2\bin'
$Javac = Join-Path $Jdk 'javac.exe'
$Jar = Join-Path $Jdk 'jar.exe'
$Java = Join-Path $Jdk 'java.exe'
$Tmp = 'C:\Users\oper6\AppData\Local\Temp\opencode'
$ServerJar = Join-Path $Tmp 'server\server-release.jar'
$Run = Join-Path $Tmp 'exo_harness_run'
$BootClasses = Join-Path $Tmp 'exo_boot_classes'
$HarnessClasses = Join-Path $Tmp 'exo_harness_classes'
$ModJar = Join-Path $Root 'build\exogenesis.jar'
$TestSrc = $PSScriptRoot

# Report the server jar build used for tests and require 160.9+
Add-Type -AssemblyName System.IO.Compression.FileSystem
$ServerBuild = 'unknown'
try{
    $Zip = [System.IO.Compression.ZipFile]::OpenRead($ServerJar)
    try{
        $Entry = $Zip.GetEntry('version.properties')
        if($Entry){
            $Reader = New-Object System.IO.StreamReader($Entry.Open())
            try{
                foreach($Line in ($Reader.ReadToEnd() -split "`r?`n")){
                    if($Line -match '^build=(.+)$'){ $ServerBuild = $Matches[1].Trim() }
                }
            }finally{ $Reader.Close() }
        }
    }finally{ $Zip.Dispose() }
}catch{
    Write-Host "[harness] warning: could not read version.properties from $ServerJar ($($_.Exception.Message))"
}
Write-Host "[harness] runtime Mindustry server jar: $ServerBuild ($ServerJar)"
if($ServerBuild -match '^(\d+)\.(\d+)'){
    $Major = [int]$Matches[1]
    $Minor = [int]$Matches[2]
    if($Major -lt 160 -or ($Major -eq 160 -and $Minor -lt 9)){
        throw "Partition Shield 1.3.0 tests require a Mindustry 160.9+ server jar, found $ServerBuild"
    }
}else{
    Write-Host "[harness] warning: unrecognized build string '$ServerBuild', version check skipped"
}

if($Build){
    Write-Host '[harness] rebuilding mod...'
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'build.ps1') -NoInstall
    if($LASTEXITCODE -ne 0){ throw "build failed ($LASTEXITCODE)" }
}

foreach($d in @($BootClasses, $HarnessClasses, (Join-Path $Run 'config\mods'))){
    if(Test-Path $d){ Remove-Item -Recurse -Force $d }
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}

$ModClasses = Join-Path $Root 'build\classes'

$bootArgs = '-encoding UTF-8 --release 17 -cp "' + $ServerJar + '" -d "' + $BootClasses + '" "' + (Join-Path $TestSrc 'ExoBoot.java') + '"'
$p = Start-Process -FilePath $Javac -ArgumentList $bootArgs -NoNewWindow -Wait -PassThru
if($p.ExitCode -ne 0){ throw "ExoBoot javac failed ($($p.ExitCode))" }

$hArgs = '-encoding UTF-8 --release 17 -cp "' + $ServerJar + ';' + $ModClasses + '" -d "' + $HarnessClasses + '" "' + (Join-Path $TestSrc 'ExoHarness.java') + '"'
$p = Start-Process -FilePath $Javac -ArgumentList $hArgs -NoNewWindow -Wait -PassThru
if($p.ExitCode -ne 0){ throw "ExoHarness javac failed ($($p.ExitCode))" }

# Test jar = normal mod jar + harness classes (so ExoHarness shares the mod's class loader)
Copy-Item $ModJar (Join-Path $Run 'config\mods\exogenesis.jar') -Force
Push-Location $Run
& $Jar uf 'config\mods\exogenesis.jar' -C $HarnessClasses .
if($LASTEXITCODE -ne 0){ Pop-Location; throw 'jar update failed' }
Pop-Location

$outLog = Join-Path $Run 'harness_out.log'
$errLog = Join-Path $Run 'harness_err.log'
$jArgs = '-Djava.awt.headless=true -cp "' + $ServerJar + ';' + $BootClasses + '" ExoBoot'
$p = Start-Process -FilePath $Java -ArgumentList $jArgs -WorkingDirectory $Run -NoNewWindow -Wait -PassThru -RedirectStandardOutput $outLog -RedirectStandardError $errLog
$out = Get-Content $outLog -Encoding UTF8
$out | ForEach-Object { Write-Host $_ }
if($p.ExitCode -ne 0 -or -not $Quiet){
    $err = Get-Content $errLog -Encoding UTF8 | Where-Object { $_ -notmatch '^WARNING' -and $_.Trim() -ne '' }
    if($err){ Write-Host '--- stderr ---'; $err | ForEach-Object { Write-Host $_ } }
}
Write-Host "[harness] exit code: $($p.ExitCode)"
exit $p.ExitCode
