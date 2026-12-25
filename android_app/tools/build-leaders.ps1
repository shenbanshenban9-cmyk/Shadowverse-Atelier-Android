param([string]$Sdk='D:\AndroidSdk',[string]$Workspace='', [string]$Build='')
$ErrorActionPreference='Stop'
$project=Split-Path (Split-Path $PSScriptRoot)
if(!$Build){$Build=Join-Path $project '.work/android-v1.1/build'}
if(!$Workspace){$Workspace=Join-Path $project 'leader-core';if(!(Test-Path -LiteralPath $Workspace)){$Workspace=Join-Path $project 'rewrite-v1.2'}}
if(!(Test-Path -LiteralPath "$Workspace/Cargo.toml")){throw 'Missing Rust workspace for leader engine'}
$llvm=Join-Path $Sdk 'ndk/26.3.11579264/toolchains/llvm/prebuilt/windows-x86_64/bin'
if(!(Test-Path -LiteralPath "$llvm/llvm-ar.exe")){throw 'NDK 26.3.11579264 missing'}
$cache=Join-Path $project '.work/v12'
$oldPath=$env:PATH
$oldFlags=$env:RUSTFLAGS
if(Test-Path -LiteralPath "$cache/cargo/bin/cargo.exe"){
 $env:CARGO_HOME="$cache/cargo"
 $env:RUSTUP_HOME="$cache/rustup"
 $env:PATH="$cache;$cache/cargo/bin;$env:PATH"
}
if(!$env:CARGO_TARGET_DIR){$env:CARGO_TARGET_DIR="$cache/target"}
$env:PATH="$llvm;$env:PATH"
$env:RUSTFLAGS='-C link-arg=-Wl,-z,max-page-size=16384 -C strip=symbols'
try{
 foreach($pair in @(@('arm64-v8a','aarch64-linux-android'),@('armeabi-v7a','armv7-linux-androideabi'),@('x86','i686-linux-android'),@('x86_64','x86_64-linux-android'))){
  $abi,$triple=$pair
  $clang=($triple -replace '^armv7-','armv7a-')+'26-clang.cmd'
  $target=$triple.Replace('-','_')
  Set-Item -LiteralPath "Env:CC_$target" -Value $clang
  Set-Item -LiteralPath "Env:AR_$target" -Value 'llvm-ar.exe'
  Set-Item -LiteralPath "Env:CARGO_TARGET_$($target.ToUpperInvariant())_LINKER" -Value $clang
  & cargo build --manifest-path "$Workspace/Cargo.toml" --locked --release -p atelier-web --lib --target $triple
  if($LASTEXITCODE){throw "Building Android leader engine failed for $abi"}
  $folder=Join-Path $Build "lib/$abi"
  New-Item -ItemType Directory -Force $folder | Out-Null
  Copy-Item -LiteralPath "$env:CARGO_TARGET_DIR/$triple/release/libatelier_leaders.so" -Destination $folder -Force
 }
}finally{
 $env:PATH=$oldPath
 $env:RUSTFLAGS=$oldFlags
}
