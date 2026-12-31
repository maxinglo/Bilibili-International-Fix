param([Parameter(Mandatory=$true)][string]$JavaHome, [Parameter(Mandatory=$true)][string]$AndroidSdk, [string]$BuildTools='37.0.0', [string]$Platform='android-36')
$ErrorActionPreference='Stop'
Set-Location -LiteralPath $PSScriptRoot
New-Item -ItemType Directory -Force lib,classes,dex | Out-Null
$lock=Get-Content -LiteralPath dependency-lock.json -Raw | ConvertFrom-Json
foreach($entry in $lock.PSObject.Properties){
    $path=Join-Path lib ($entry.Name+'.jar')
    if(!(Test-Path -LiteralPath $path) -or (Get-FileHash -LiteralPath $path).Hash.ToLower() -ne $entry.Value.sha256){
        Invoke-WebRequest -Uri $entry.Value.url -OutFile $path
    }
    if((Get-FileHash -LiteralPath $path).Hash.ToLower() -ne $entry.Value.sha256){throw 'Dependency checksum mismatch'}
}
& "$JavaHome/bin/javac.exe" -encoding UTF-8 --release 8 -cp "lib/*;$AndroidSdk/platforms/$Platform/android.jar" -d classes MobiPatcher.java HomeRoute.java
if($LASTEXITCODE){throw 'Java compilation failed'}
& "$JavaHome/bin/jar.exe" cf patcher.jar -C classes local/bili/MobiPatcher.class -C classes local/bili/HomeRoute.class
$libraries=$lock.PSObject.Properties.Name | ForEach-Object { (Resolve-Path ('lib/'+$_+'.jar')).Path }
& "$JavaHome/bin/java.exe" -cp "$AndroidSdk/build-tools/$BuildTools/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$AndroidSdk/platforms/$Platform/android.jar" --output dex patcher.jar $libraries
if($LASTEXITCODE){throw 'DEX compilation failed'}
python package.py --output dist
if($LASTEXITCODE){throw 'Module packaging failed'}
