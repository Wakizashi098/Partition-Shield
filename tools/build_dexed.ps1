param(
    [string]$InputJar = (Join-Path (Split-Path -Parent $PSScriptRoot) 'build\exogenesis.jar'),
    [string]$OutputJar = (Join-Path (Split-Path -Parent $PSScriptRoot) 'build\dexed-PartitionShield.jar'),
    [string]$R8Jar = $env:R8_JAR,
    [string]$AndroidJar = $env:ANDROID_JAR,
    [string]$GameJar = 'C:\Program Files (x86)\Steam\steamapps\common\Mindustry\jre\desktop.jar',
    [int]$MinApi = 24
)

# Builds an Android-compatible copy of a mod JAR: the original JAR contents
# (Java classes + resources) plus a classes.dex at the root. Mindustry's
# GitHub importer prefers an asset whose name starts with "dexed" and ends
# with ".jar", so upload this as dexed-PartitionShield.jar.

$ErrorActionPreference = 'Stop'

if(-not (Test-Path $InputJar)){
    throw "Input JAR not found: $InputJar. Run build.ps1 first."
}

$Java = if($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))){ Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
$Work = Join-Path (Split-Path -Parent $OutputJar) 'dex'

# Locate an Android platform android.jar if none was supplied.
if(-not $AndroidJar -or -not (Test-Path $AndroidJar)){
    $sdkCandidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, 'C:\Program Files (x86)\Android\android-sdk', "$env:LOCALAPPDATA\Android\Sdk") | Where-Object { $_ -and (Test-Path $_) }
    foreach($sdk in $sdkCandidates){
        $platforms = Join-Path $sdk 'platforms'
        if(Test-Path $platforms){
            $found = Get-ChildItem $platforms -Directory | Sort-Object Name -Descending | ForEach-Object { Join-Path $_.FullName 'android.jar' } | Where-Object { Test-Path $_ } | Select-Object -First 1
            if($found){ $AndroidJar = $found; break }
        }
    }
}
if(-not $AndroidJar -or -not (Test-Path $AndroidJar)){
    throw 'android.jar not found. Install an Android SDK platform or pass -AndroidJar.'
}

# Fetch R8/D8 from Google Maven if no local copy was supplied.
if(-not $R8Jar -or -not (Test-Path $R8Jar)){
    $r8Dir = Join-Path (Split-Path -Parent $PSScriptRoot) 'build\tools'
    New-Item -ItemType Directory -Force -Path $r8Dir | Out-Null
    $R8Jar = Join-Path $r8Dir 'r8.jar'
    if(-not (Test-Path $R8Jar)){
        Write-Host '[dexed] downloading R8/D8 from Google Maven...'
        $meta = (Invoke-WebRequest -Uri 'https://dl.google.com/dl/android/maven2/com/android/tools/r8/maven-metadata.xml' -UseBasicParsing).Content
        $latest = ([regex]::Matches($meta, '<version>([^<]+)</version>') | ForEach-Object { $_.Groups[1].Value } | Where-Object { $_ -notmatch 'alpha|beta|rc' } | Select-Object -Last 1)
        if(-not $latest){ throw 'Could not resolve the latest R8 version.' }
        $url = "https://dl.google.com/dl/android/maven2/com/android/tools/r8/$latest/r8-$latest.jar"
        Write-Host "[dexed] $url"
        Invoke-WebRequest -Uri $url -OutFile $R8Jar -UseBasicParsing
    }
}

if(Test-Path $Work){ Remove-Item -Recurse -Force $Work }
New-Item -ItemType Directory -Force -Path $Work | Out-Null
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $OutputJar) | Out-Null

$D8Args = @('-cp', $R8Jar, 'com.android.tools.r8.D8', '--debug', '--min-api', "$MinApi", '--classpath', $AndroidJar)
if(Test-Path $GameJar){ $D8Args += @('--classpath', $GameJar) }
$D8Args += @('--output', $Work, $InputJar)

Write-Host "[dexed] running D8 (min-api $MinApi)..."
& $Java @D8Args
if($LASTEXITCODE -ne 0){ throw "D8 failed with exit code $LASTEXITCODE" }

$Dex = Join-Path $Work 'classes.dex'
if(-not (Test-Path $Dex)){ throw "D8 did not produce $Dex" }

Copy-Item $InputJar $OutputJar -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$Zip = [System.IO.Compression.ZipFile]::Open($OutputJar, [System.IO.Compression.ZipArchiveMode]::Update)
try{
    $Old = $Zip.GetEntry('classes.dex')
    if($Old){ $Old.Delete() }
    $Entry = $Zip.CreateEntry('classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
    $Out = $Entry.Open()
    $In = [System.IO.File]::OpenRead($Dex)
    try{ $In.CopyTo($Out) } finally { $In.Close(); $Out.Close() }
}finally{
    $Zip.Dispose()
}

Write-Host "[dexed] written: $OutputJar ($((Get-Item $OutputJar).Length) bytes, classes.dex $((Get-Item $Dex).Length) bytes)"
