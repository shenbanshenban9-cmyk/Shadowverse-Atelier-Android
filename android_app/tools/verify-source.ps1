param([string]$Root=(Split-Path $PSScriptRoot),[switch]$CloudTest)
$ErrorActionPreference='Stop'
$Root=[IO.Path]::GetFullPath($Root)
$manifest=([xml][IO.File]::ReadAllText("$Root/AndroidManifest.xml")).manifest
$version=$manifest.GetAttribute('versionName','http://schemas.android.com/apk/res/android')
$versionCode=$manifest.GetAttribute('versionCode','http://schemas.android.com/apk/res/android')
if($version -cnotmatch '\A[0-9]{1,6}(?:\.[0-9]{1,6}){2,3}\z' -or $version -notmatch '[1-9]'){throw 'Invalid Android versionName'}
if($versionCode -cnotmatch '\A[1-9][0-9]{0,9}\z' -or [long]$versionCode -gt [int]::MaxValue){throw 'Invalid Android versionCode'}
$project=Split-Path $Root
$shared=Join-Path $project 'shared'
if(!(Test-Path -LiteralPath "$shared/leaders.js")){$shared=Join-Path $project 'rewrite-v1.2/desktop_app'}
$core=Join-Path $project 'leader-core'
if(!(Test-Path -LiteralPath "$core/Cargo.toml")){$core=Join-Path $project 'rewrite-v1.2'}
$stream=[IO.MemoryStream]::new()
function Add-AtelierBuildInput([string]$Name,[string]$File){
 $label=[Text.Encoding]::UTF8.GetBytes($Name.Replace('\','/'))
 $bytes=[IO.File]::ReadAllBytes($File)
 $stream.Write([BitConverter]::GetBytes($label.Length),0,4)
 $stream.Write($label,0,$label.Length)
 $stream.Write([BitConverter]::GetBytes($bytes.Length),0,4)
 $stream.Write($bytes,0,$bytes.Length)
}
$local=@(Get-ChildItem -LiteralPath "$Root/src","$Root/assets","$Root/native","$Root/vendor","$Root/tools","$Root/res" -Recurse -File)+@(Get-Item -LiteralPath "$Root/AndroidManifest.xml","$Root/build.ps1")
foreach($item in ($local | Where-Object { $_.FullName -notmatch '[\\/](__pycache__|\.git)[\\/]' -and $_.Extension -notin '.pyc','.pyo' } | Sort-Object FullName)){
 Add-AtelierBuildInput ('android_app/'+[IO.Path]::GetRelativePath($Root,$item.FullName)) $item.FullName
}
$workshop=$env:ATELIER_WORKSHOP_URL
if(!$workshop){$workshop='http://127.0.0.1:18790'}
$bytes=[Text.Encoding]::UTF8.GetBytes($workshop.TrimEnd('/'))
$stream.Write([BitConverter]::GetBytes($bytes.Length),0,4)
$stream.Write($bytes,0,$bytes.Length)
if($CloudTest){
 if([string]$env:ATELIER_TEST_CODE -cnotmatch '\A[a-f0-9]{64}\z' -or !$workshop.StartsWith('https://')){throw 'Invalid cloud test configuration'}
 $bytes=[Text.Encoding]::ASCII.GetBytes('cloud-test:'+$env:ATELIER_TEST_CODE)
 $stream.Write([BitConverter]::GetBytes($bytes.Length),0,4)
 $stream.Write($bytes,0,$bytes.Length)
 if($env:ATELIER_WORKSHOP_CA){Add-AtelierBuildInput 'cloud-test/workshop-root.crt' (Resolve-Path -LiteralPath $env:ATELIER_WORKSHOP_CA).Path}
}
$front=@('mods.css','mods.js','workshop.css','workshop.js','leaders.js','stage-preview.js','stage-preview.css','field-guide.js','home_entry.webp','leader_entry.png','candidate.bin','lib/unitypy-1.25.4.dist-info/licenses/LICENSE')
$front+=@('tile0.webp','tile1.webp','class_1223.skel','hero.atlas','hero.png','spine-player.min.css','spine-player.min.js','LICENSE') | ForEach-Object {"hero1223/$_"}
foreach($file in $front){Add-AtelierBuildInput "shared/$file" "$shared/$file"}
foreach($file in @('Cargo.toml','Cargo.lock','crates/atelier-web/Cargo.toml','crates/atelier-web/src/mobile.rs','crates/atelier-web/src/leader_view.rs')){
 Add-AtelierBuildInput "leader-core/$file" "$core/$file"
}
foreach($crate in @('atelier-core','atelier-master','atelier-unity','atelier-tex','atelier-audio')){
 $folder="$core/crates/$crate"
 Add-AtelierBuildInput "leader-core/crates/$crate/Cargo.toml" "$folder/Cargo.toml"
 foreach($item in (Get-ChildItem -LiteralPath "$folder/src" -Recurse -File | Sort-Object FullName)){
  Add-AtelierBuildInput ('leader-core/'+[IO.Path]::GetRelativePath($core,$item.FullName)) $item.FullName
 }
}
$hash=[Security.Cryptography.SHA256]::Create()
try{"android-$version-"+([BitConverter]::ToString($hash.ComputeHash($stream.ToArray()))).Replace('-','').ToLowerInvariant().Substring(0,12)}finally{$hash.Dispose();$stream.Dispose()}
