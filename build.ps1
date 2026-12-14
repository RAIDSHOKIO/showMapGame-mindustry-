$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $root

$modName = "show-map-game"

# --- Find a JDK (javac + jar) ---
$jdk = $null
if($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME "bin\javac.exe"))){
    $jdk = $env:JAVA_HOME
}else{
    $jdk = Get-ChildItem "C:\Program Files\Java" -Directory -ErrorAction SilentlyContinue |
        Where-Object { Test-Path (Join-Path $_.FullName "bin\javac.exe") } |
        Sort-Object Name -Descending |
        Select-Object -First 1 -ExpandProperty FullName
}
if(-not $jdk){
    throw "JDK not found. Install JDK 17+ and set JAVA_HOME."
}

$javac = Join-Path $jdk "bin\javac.exe"
$jar   = Join-Path $jdk "bin\jar.exe"

# --- Find the Mindustry jar to compile against ---
$candidates = @()
if($env:MINDUSTRY_JAR){ $candidates += $env:MINDUSTRY_JAR }
$candidates += @(
    "D:\SteamLibrary\steamapps\common\Mindustry\jre\desktop.jar",
    "C:\Program Files (x86)\Steam\steamapps\common\Mindustry\jre\desktop.jar"
)
$gameJar = $candidates | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if(-not $gameJar){
    throw "Mindustry desktop.jar not found. Set MINDUSTRY_JAR to its path."
}

Write-Host "JDK:      $jdk"
Write-Host "Game jar: $gameJar"

# --- Compile (skip the old mods-list updater from the template) ---
$build = Join-Path $root ".modbuild"
$classes = Join-Path $build "classes"
$stage = Join-Path $build "jar"
$dist = Join-Path $root "dist"

Remove-Item $build -Recurse -Force -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $classes, $stage, $dist | Out-Null

$sources = Get-ChildItem "$root\src" -Recurse -Filter *.java |
    Where-Object { $_.FullName -notmatch '\\modupdater\\' } |
    ForEach-Object FullName

if(-not $sources){
    throw "No mod sources found under src\."
}

& $javac -encoding UTF-8 --release 17 -classpath $gameJar -d $classes $sources
if($LASTEXITCODE -ne 0){ throw "Compilation failed." }

# --- Stage jar contents ---
Copy-Item (Join-Path $root "mod.hjson") $stage
if(Test-Path (Join-Path $root "bundles")){
    Copy-Item (Join-Path $root "bundles") $stage -Recurse
}
if(Test-Path (Join-Path $root "icon.png")){
    Copy-Item (Join-Path $root "icon.png") $stage
}
Copy-Item (Join-Path $classes "*") $stage -Recurse

$out = Join-Path $dist "$modName.jar"
Remove-Item $out -Force -ErrorAction SilentlyContinue
& $jar --create --file $out -C $stage .
if($LASTEXITCODE -ne 0){ throw "Jar creation failed." }

Write-Host "Built: $out"

# --- Install into the game's mods folder ---
$modDirs = @(
    "D:\SteamLibrary\steamapps\common\Mindustry\saves\mods",
    "C:\Program Files (x86)\Steam\steamapps\common\Mindustry\saves\mods"
)
$installed = $false
foreach($dir in $modDirs){
    if(Test-Path (Split-Path $dir -Parent)){
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        Copy-Item $out (Join-Path $dir "$modName.jar") -Force
        Write-Host "Installed: $(Join-Path $dir "$modName.jar")"
        $installed = $true
    }
}
if(-not $installed){
    Write-Host "Game mods folder not found; copy the jar manually."
}
