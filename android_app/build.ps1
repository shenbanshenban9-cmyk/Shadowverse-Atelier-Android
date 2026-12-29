param(
 [string]$Sdk = 'D:\AndroidSdk',
 [string]$Jdk = 'C:\Program Files\Java\jdk-17',
 [string]$Go = '',
 [string]$SigningKeystore = $env:ATELIER_ANDROID_KEYSTORE,
 [string]$SigningStorePassword = $env:ATELIER_ANDROID_STORE_PASSWORD,
 [string]$SigningKeyPassword = $env:ATELIER_ANDROID_KEY_PASSWORD,
 [string]$SigningKeyAlias = 'atelier',
 [switch]$CloudTest,
 [string]$CandidateDirectory
)
$ErrorActionPreference='Stop'
function Run($Program,[string[]]$Arguments) {
 & $Program @Arguments
 if($LASTEXITCODE -ne 0){throw "$Program failed with exit code $LASTEXITCODE"}
}
function Write-AtelierApkChecksums([string]$ApkPath,[string]$Channel) {
 $folder=[IO.Path]::GetDirectoryName($ApkPath)
 $name=[IO.Path]::GetFileName($ApkPath)
 $version=[IO.Path]::GetFileNameWithoutExtension($name).Substring('Shadowverse-Atelier-Android-'.Length)
 $hash=(Get-FileHash -LiteralPath $ApkPath -Algorithm SHA256).Hash.ToLowerInvariant()
 $files=@("SHA256-$version.txt")
 # The release alias belongs only to the signed APK's own output directory.
 # Local test APKs may share a folder with the current production release.
 if($Channel -ceq 'release'){$files+='SHA256.txt'}
 foreach($filename in $files){
  $destination=Join-Path $folder $filename
  $temporary=Join-Path $folder ([IO.Path]::GetRandomFileName())
  try{
   [IO.File]::WriteAllText($temporary,"$hash  $name`n",[Text.UTF8Encoding]::new($false))
   [IO.File]::Move($temporary,$destination,$true)
  }finally{
   if([IO.File]::Exists($temporary)){[IO.File]::Delete($temporary)}
  }
 }
}
$root=$PSScriptRoot
$workshop=$env:ATELIER_WORKSHOP_URL
if(!$workshop){$workshop='http://127.0.0.1:18790'}
$workshop=$workshop.TrimEnd('/')
if($workshop -cne 'http://127.0.0.1:18790' -and ($workshop -cnotmatch '^https://[a-zA-Z0-9.-]+(:[0-9]{1,5})?(/[a-zA-Z0-9._~-]+)*$' -or ![Uri]::IsWellFormedUriString($workshop,[UriKind]::Absolute))){throw 'ATELIER_WORKSHOP_URL must be a trusted HTTPS base URL.'}
$env:ATELIER_WORKSHOP_URL=$workshop
$isLocalWorkshop=$workshop -ceq 'http://127.0.0.1:18790'
$testCode=[string]$env:ATELIER_TEST_CODE
$workshopCa=''
if($CloudTest){
 if($isLocalWorkshop){throw 'Cloud tests require ATELIER_WORKSHOP_URL with an HTTPS endpoint.'}
 if($testCode -cnotmatch '\A[a-f0-9]{64}\z'){throw 'Cloud tests require ATELIER_TEST_CODE with exactly 64 lowercase hex digits.'}
 if($env:ATELIER_WORKSHOP_CA){
  $pem=[IO.File]::ReadAllText((Resolve-Path -LiteralPath $env:ATELIER_WORKSHOP_CA).Path)
  if($pem -cnotmatch '\A\s*-----BEGIN CERTIFICATE-----\s*([A-Za-z0-9+/=\s]+)-----END CERTIFICATE-----\s*\z'){throw 'ATELIER_WORKSHOP_CA must contain one public PEM certificate.'}
  $der=[Convert]::FromBase64String($Matches[1])
  $cert=[Security.Cryptography.X509Certificates.X509Certificate2]::new($der)
  try{
   $now=Get-Date
   if($cert.HasPrivateKey -or $cert.Subject -cne $cert.Issuer -or !$cert.Extensions['2.5.29.19'].CertificateAuthority -or $cert.NotBefore -gt $now -or $cert.NotAfter -le $now){throw 'Expected a valid public root CA for workshop tests.'}
   $workshopCa=[Convert]::ToBase64String($cert.RawData)
   if($workshopCa -cne [Convert]::ToBase64String($der) -or $workshopCa.Length -gt 16384){throw 'Invalid workshop root CA encoding.'}
  }finally{$cert.Dispose()}
 }
}elseif($testCode){throw 'ATELIER_TEST_CODE is only valid with -CloudTest.'}
elseif($env:ATELIER_WORKSHOP_CA){throw 'ATELIER_WORKSHOP_CA is only valid with -CloudTest.'}
$isTest=$isLocalWorkshop -or $CloudTest
$channel=if($CloudTest){'cloud-test'}elseif($isLocalWorkshop){'local-test'}else{'release'}
$distSuffix=if($isTest){'-test'}else{''}
$shared=Join-Path (Split-Path $root) 'shared'
if(!(Test-Path -LiteralPath "$shared/leaders.js")){$shared=Join-Path (Split-Path $root) 'rewrite-v1.2/desktop_app'}
$build=Join-Path (Split-Path $root) '.work/android-v1.1/build'
if(!$isTest){$build+='-release'}
$classes=Join-Path $build 'classes'
$dex=Join-Path $build 'dex'
$dist=Join-Path (Split-Path $root) 'android-dist'
if($CloudTest){$dist=Join-Path $dist 'cloud-test'}
if($PSBoundParameters.ContainsKey('CandidateDirectory')){
 if($isTest -or !$CandidateDirectory){throw 'Expected an isolated release candidate directory'}
 $candidate=Get-Item -LiteralPath $CandidateDirectory -Force -ErrorAction Stop
 $workspace=Join-Path (Split-Path $root) '.work'
 if(!$candidate.PSIsContainer -or $candidate.Parent.FullName -ne $workspace -or
    $candidate.Name -cnotmatch '\Acandidate-[a-z0-9_]{8}\z' -or
    ($candidate.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
    ($candidate.Parent.Attributes -band [IO.FileAttributes]::ReparsePoint)){
  throw 'Candidate output must be a new .work/candidate-* directory'
 }
 $build=Join-Path $candidate.FullName 'android-build'
 $dist=Join-Path $candidate.FullName 'android-dist'
 foreach($output in @($build,$dist)){
  New-Item -ItemType Directory -Path $output -ErrorAction Stop | Out-Null
 }
}
# Only these generated staging directories may be recreated; user data and keys stay outside.
foreach($stage in @('classes','dex','assets')){
 $stagePath=[IO.Path]::GetFullPath((Join-Path $build $stage))
 $buildPath=[IO.Path]::GetFullPath($build).TrimEnd('\')+'\'
 if(!$stagePath.StartsWith($buildPath,[StringComparison]::OrdinalIgnoreCase)){throw 'Build staging path escaped cache root'}
 if(Test-Path -LiteralPath $stagePath){Remove-Item -LiteralPath $stagePath -Recurse -Force}
 New-Item -ItemType Directory -Force $stagePath | Out-Null
}
if(!$SigningKeystore){$SigningKeystore=Join-Path $root 'build/development.keystore'}
if(!(Test-Path -LiteralPath $SigningKeystore -PathType Leaf)){throw 'Signing key is missing. Supply the existing keystore; a new update key will not be generated automatically.'}
if(!$SigningStorePassword){$SigningStorePassword='android'}
if(!$SigningKeyPassword){$SigningKeyPassword=$SigningStorePassword}

New-Item -ItemType Directory -Force $classes,$dex,$dist | Out-Null
$env:JAVA_HOME=$Jdk
$tools=Join-Path $Sdk 'build-tools\34.0.0'
$platform=Join-Path $Sdk 'platforms\android-34\android.jar'
& "$root/tools/build-leaders.ps1" -Sdk $Sdk -Build $build
if($LASTEXITCODE -ne 0){throw 'Leader toolchain build failed'}
& "$root/tools/build-audio.ps1" -Sdk $Sdk -Go $Go -Build $build
if($LASTEXITCODE -ne 0){throw 'Audio toolchain build failed'}
$shizuku=@(Get-ChildItem -LiteralPath "$root/vendor/shizuku" -Filter '*.jar')
$shizuku+=Get-Item -LiteralPath "$root/vendor/zxing-core-3.5.3.jar"
$classpath=$platform+';'+($shizuku.FullName -join ';')
if(!$CandidateDirectory){Run 'python' @("$root/tools/update-audio-sources.py")}
$buildId=& "$root/tools/verify-source.ps1" -Root $root -CloudTest:$CloudTest
$versionName=([xml][IO.File]::ReadAllText("$root/AndroidManifest.xml")).manifest.versionName
if($buildId -notmatch ('^android-'+[regex]::Escape($versionName)+'-[a-f0-9]{12}$')){throw 'Source verification failed'}
$buildInfo=Join-Path $build 'BuildInfo.java'
[IO.File]::WriteAllText($buildInfo,('package com.atelier.android; final class BuildInfo { static final String VERSION="'+$versionName+'"; static final String ID="'+$buildId+'"; static final String WORKSHOP_URL="'+$workshop+'"; static final String WORKSHOP_TEST_CODE="'+$testCode+'"; static final String WORKSHOP_CA="'+$workshopCa+'"; }'),[Text.UTF8Encoding]::new($false))
$sources=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter '*.java')
if($CandidateDirectory){
 $stagedSources=New-Item -ItemType Directory -Path (Join-Path $build 'src')
 Copy-Item -LiteralPath $sources.FullName -Destination $stagedSources.FullName
 $sources=@(Get-ChildItem -LiteralPath $stagedSources.FullName -Filter '*.java')
}
foreach($file in $sources){
 $value=[IO.File]::ReadAllText($file.FullName)
 [IO.File]::WriteAllText($file.FullName,$value,[Text.UTF8Encoding]::new($false))
}
Run "$Jdk\bin\javac.exe" (@('--release','8','-encoding','UTF-8','-classpath',$classpath,'-d',$classes)+$sources.FullName+@($buildInfo))
Run "$Jdk\bin\jar.exe" @('cf',"$build\classes.jar",'-C',$classes,'.')
Run "$tools\d8.bat" (@('--lib',$platform,'--min-api','26','--output',$dex,"$build\classes.jar")+$shizuku.FullName)
$assets=Join-Path $build 'assets'
$hero=Join-Path $assets 'hero'
New-Item -ItemType Directory -Force $assets,$hero | Out-Null
# Included before signing so the distribution check can identify the channel offline.
[IO.File]::WriteAllText((Join-Path $assets 'atelier-channel.txt'),$channel,[Text.Encoding]::ASCII)
Copy-Item -LiteralPath "$root/assets/audio-licenses" -Destination $assets -Recurse -Force
Copy-Item -LiteralPath "$root\assets\home.html" -Destination $assets -Force
Copy-Item -LiteralPath "$root/assets/mods.html" -Destination $assets -Force
foreach($asset in @("wallpaper.js","wallpaper.css","navigation.js","navigation.css")){Copy-Item -LiteralPath "$root/assets/$asset" -Destination $assets -Force}
foreach($file in @('mods.css','mods.js','workshop.css','workshop.js','leaders.js','stage-preview.js','stage-preview.css','field-guide.js')){Copy-Item -LiteralPath (Join-Path $shared "$file") -Destination $assets -Force}
foreach($page in @("library","detail","settings","background","guide","homes","leaders")){Copy-Item -LiteralPath "$root/assets/$page.html" -Destination $assets -Force}
Copy-Item -LiteralPath (Join-Path $shared 'leader_entry.png') -Destination "$assets/leader_entry.png" -Force
Copy-Item -LiteralPath (Join-Path $shared 'home_entry.webp') -Destination "$assets/cover-home.webp" -Force
Copy-Item -LiteralPath "$root/assets/voice.js" -Destination $assets -Force
Copy-Item -LiteralPath "$root/assets/mobile.css" -Destination $assets -Force
Copy-Item -LiteralPath "$root/assets/legacy-card-index.tsv.gz" -Destination "$assets/legacy-card-index.bin" -Force
Copy-Item -LiteralPath "$root/assets/foil-webgl.js" -Destination "$assets/foil-webgl.js" -Force
Copy-Item -LiteralPath "$root/assets/foil-studio.js" -Destination "$assets/foil-studio.js" -Force
Copy-Item -LiteralPath "$root/assets/foil-studio.css" -Destination "$assets/foil-studio.css" -Force
Copy-Item -LiteralPath "$root/assets/foil-native.js" -Destination "$assets/foil-native.js" -Force
Copy-Item -LiteralPath "$root/vendor/shizuku/LICENSE" -Destination "$assets/shizuku-LICENSE.txt" -Force
foreach($pair in @(@("tile0.webp","cover-card.webp"),@("tile1.webp","cover-stage.webp"))){
 Copy-Item -LiteralPath (Join-Path $shared ("hero1223/"+$pair[0])) -Destination (Join-Path $assets $pair[1]) -Force
}
Copy-Item -LiteralPath (Join-Path $shared 'candidate.bin') -Destination "$assets\bundle.bin" -Force
foreach($name in @('class_1223.skel','hero.atlas','hero.png','spine-player.min.css','spine-player.min.js','LICENSE')){
 Copy-Item -LiteralPath (Join-Path $shared "hero1223\$name") -Destination $hero -Force
}
Copy-Item -LiteralPath "$root/vendor/ww2ogg/packed_codebooks_aoTuV_603.bin" -Destination $assets -Force
Copy-Item -LiteralPath "$root/vendor/texture-decoder/LICENSE" -Destination "$assets/texture-decoder-license.txt" -Force
Copy-Item -LiteralPath "$root/vendor/ww2ogg/COPYING" -Destination "$assets/ww2ogg-license.txt" -Force
Copy-Item -LiteralPath (Join-Path $shared 'lib/unitypy-1.25.4.dist-info/licenses/LICENSE') -Destination "$assets/unitypy-license.txt" -Force
$manifest="$root\AndroidManifest.xml"
if($isTest){
 $devManifest=[IO.File]::ReadAllText($manifest)
 if($isLocalWorkshop){
  $devManifest=$devManifest.Replace('<application android:theme=', '<application android:networkSecurityConfig="@xml/workshop_loopback" android:theme=')
 }
 $devManifest=$devManifest.Replace('android:label="影之工坊"', 'android:label="影之工坊 测试版"')
 $manifest="$build\AndroidManifest.xml"
 [IO.File]::WriteAllText($manifest,$devManifest,[Text.UTF8Encoding]::new($false))
}
Run "$tools\aapt.exe" @('package','-f','-M',$manifest,'-I',$platform,'-A',$assets,'-S',"$root\res",'-F',"$build\unsigned.apk")
$compiler=Join-Path $Sdk 'ndk/26.3.11579264/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe'
$ww=Join-Path $root 'vendor/ww2ogg/src'
$nativeInputs=@(Get-ChildItem -LiteralPath "$root/native","$root/vendor/texture-decoder",$ww -Recurse -File | Where-Object { $_.Extension -in '.cpp','.c','.h' })
$nativeNewest=($nativeInputs | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1).LastWriteTimeUtc
foreach($target in @(@('arm64-v8a','aarch64-linux-android26'),@('armeabi-v7a','armv7a-linux-androideabi26'),@('x86_64','x86_64-linux-android26'),@('x86','i686-linux-android26'))){
 $entry="lib/$($target[0])/libatelier_voice.so"
 $lib=Join-Path $build $entry
 New-Item -ItemType Directory -Force (Split-Path $lib) | Out-Null
 if(!(Test-Path -LiteralPath $lib) -or (Get-Item -LiteralPath $lib).LastWriteTimeUtc -lt $nativeNewest){
  Run $compiler @("--target=$($target[1])",'-O2','-fPIC','-shared','-static-libstdc++','-Wl,-z,max-page-size=16384','-Wl,-s',"-I$ww","$root/native/voice.cpp","-I$root/vendor/texture-decoder","$root/native/texture.cpp","$root/vendor/texture-decoder/astc.cpp","$ww/wwriff.cpp","$ww/codebook.cpp","$ww/crc.c",'-o',$lib)
 }
 Push-Location $build
 try{Run "$tools/aapt.exe" @('add',"$build/unsigned.apk",$entry)}finally{Pop-Location}
 foreach($audioLib in @('libatelier_encoder.so','libatelier_wemtool.so','libatelier_leaders.so')){
  Push-Location $build
  try{Run "$tools/aapt.exe" @('add',"$build/unsigned.apk",("lib/"+$target[0]+"/"+$audioLib))}finally{Pop-Location}
 }
}
Push-Location $dex
try{Run "$tools\aapt.exe" @('add',"$build\unsigned.apk",'classes.dex')}finally{Pop-Location}
Run "$tools\zipalign.exe" @('-f','4',"$build\unsigned.apk","$build\aligned.apk")
$apk=Join-Path $dist "Shadowverse-Atelier-Android-v$versionName$distSuffix.apk"
Run "$tools\apksigner.bat" @('sign','--ks',$SigningKeystore,'--ks-key-alias',$SigningKeyAlias,'--ks-pass',('pass:'+$SigningStorePassword),'--key-pass',('pass:'+$SigningKeyPassword),'--out',$apk,"$build\aligned.apk")
Run "$tools\apksigner.bat" @('verify','--verbose',$apk)
Write-AtelierApkChecksums $apk $channel
Get-Item -LiteralPath $apk | Select-Object FullName,Length


