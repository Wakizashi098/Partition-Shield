param(
    [switch]$NoInstall
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Jdk  = 'C:\Program Files\Java\jdk-25.0.2\bin'
$Javac = Join-Path $Jdk 'javac.exe'
$Jar   = Join-Path $Jdk 'jar.exe'
$GameJar = 'C:\Program Files (x86)\Steam\steamapps\common\Mindustry\jre\desktop.jar'
$ModsDir = 'C:\Users\oper6\AppData\Roaming\Mindustry\mods'

$Build = Join-Path $Root 'build'
$Classes = Join-Path $Build 'classes'
$OutJar = Join-Path $Build 'exogenesis.jar'

# --- 0. report the target Mindustry build from the installed desktop.jar and require 160.9+
Add-Type -AssemblyName System.IO.Compression.FileSystem
$GameBuild = 'unknown'
try{
    $Zip = [System.IO.Compression.ZipFile]::OpenRead($GameJar)
    try{
        $Entry = $Zip.GetEntry('version.properties')
        if($Entry){
            $Reader = New-Object System.IO.StreamReader($Entry.Open())
            try{
                foreach($Line in ($Reader.ReadToEnd() -split "`r?`n")){
                    if($Line -match '^build=(.+)$'){ $GameBuild = $Matches[1].Trim() }
                }
            }finally{ $Reader.Close() }
        }
    }finally{ $Zip.Dispose() }
}catch{
    Write-Host "[build] warning: could not read version.properties from $GameJar ($($_.Exception.Message))"
}
Write-Host "[build] target Mindustry: $GameBuild (desktop.jar: $GameJar)"
if($GameBuild -match '^(\d+)\.(\d+)'){
    $GameMajor = [int]$Matches[1]
    $GameMinor = [int]$Matches[2]
    if($GameMajor -lt 160 -or ($GameMajor -eq 160 -and $GameMinor -lt 9)){
        throw "Partition Shield 1.3.0 requires Mindustry 160.9+, found $GameBuild"
    }
}else{
    Write-Host "[build] warning: unrecognized build string '$GameBuild', version check skipped"
}

if(Test-Path $Classes){ Remove-Item -Recurse -Force $Classes }
New-Item -ItemType Directory -Force -Path $Classes | Out-Null

# --- 1. compile Java sources (release 17 to match the game's bundled runtime)
$Sources = Get-ChildItem -Recurse -Path (Join-Path $Root 'src') -Filter '*.java' | ForEach-Object { $_.FullName }
$ArgsFile = Join-Path $Build 'sources.txt'
$QuotedSources = $Sources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }
[System.IO.File]::WriteAllLines($ArgsFile, $QuotedSources, (New-Object System.Text.UTF8Encoding($false)))

Write-Host "[build] compiling $($Sources.Count) source file(s)..."
$ClsArg = '"' + $Classes + '"'
$JavacArgs = '-encoding UTF-8 --release 17 -Xlint:all,-serial,-processing,-this-escape,-cast -cp "' + $GameJar + '" -d ' + $ClsArg + ' "@' + $ArgsFile + '"'
$Proc = Start-Process -FilePath $Javac -ArgumentList $JavacArgs -NoNewWindow -Wait -PassThru
if($Proc.ExitCode -ne 0){ throw "javac failed with exit code $($Proc.ExitCode)" }

# --- 2. copy resources into the jar staging dir
foreach($File in @('mod.json','icon.png')){
    $SrcFile = Join-Path $Root $File
    if(Test-Path $SrcFile){
        Copy-Item $SrcFile (Join-Path $Classes $File) -Force
    }
}
foreach($Dir in @('bundles','shaders','sprites')){
    $Src = Join-Path $Root $Dir
    if(Test-Path $Src){
        Copy-Item -Recurse -Force $Src (Join-Path $Classes $Dir)
    }
}

# --- 3. package jar
if(Test-Path $OutJar){ Remove-Item -Force $OutJar }
$JarArgs = '--create --file "' + $OutJar + '" -C ' + $ClsArg + ' .'
$Proc2 = Start-Process -FilePath $Jar -ArgumentList $JarArgs -NoNewWindow -Wait -PassThru
if($Proc2.ExitCode -ne 0){ throw "jar failed with exit code $($Proc2.ExitCode)" }
Write-Host "[build] jar written: $OutJar ($((Get-Item $OutJar).Length) bytes)"

# --- 4. install into the Mods directory
if(-not $NoInstall){
    New-Item -ItemType Directory -Force -Path $ModsDir | Out-Null
    Copy-Item $OutJar (Join-Path $ModsDir 'exogenesis.jar') -Force
    Write-Host "[build] installed to $(Join-Path $ModsDir 'exogenesis.jar')"
}
