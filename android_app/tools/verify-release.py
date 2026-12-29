"""Read-only distribution gate. No device writes, game files or private keys are needed."""
import argparse,hashlib,json,os,re,struct,subprocess,zipfile,io,tempfile,shutil,ssl,base64
from pathlib import Path
from xml.etree import ElementTree
ROOT=Path(__file__).resolve().parent.parent
CERT='2324240b1ee73d2cafc4e370c38fdad879fb8217fae781387b727f46b56e51b7'
LOCAL='http://127.0.0.1:18790'
CHANNELS=('release','cloud-test','local-test')
MARKER='assets/atelier-channel.txt'
VERSION_PATTERN=r'[0-9]{1,6}(?:\.[0-9]{1,6}){2,3}'

def valid_code(code):
 if not re.fullmatch(r'[1-9][0-9]{0,9}',code) or int(code)>2147483647:
  raise ValueError('Invalid Android versionCode')
 return int(code)

def app_version(path):
 manifest=ElementTree.parse(path).getroot()
 android='{http://schemas.android.com/apk/res/android}'
 name=manifest.get(android+'versionName','')
 code=manifest.get(android+'versionCode','')
 if not re.fullmatch(VERSION_PATTERN,name) or not re.search('[1-9]',name):
  raise ValueError('Invalid Android versionName')
 return name,valid_code(code)

def package_spec(channel='release'):
 if channel not in CHANNELS:raise ValueError('Unexpected Android channel')
 version,version_code=app_version(ROOT/'AndroidManifest.xml')
 suffix='' if channel=='release' else '-test'
 dist=ROOT.parent/'android-dist'
 if channel=='cloud-test':dist=dist/'cloud-test'
 return version,version_code,dist/f'Shadowverse-Atelier-Android-v{version}{suffix}.apk'

def verify_badging(badging,version,version_code,channel):
 package=next((line for line in badging.splitlines() if line.startswith('package: ')),'')
 fields=dict(re.findall(r"(\w+)='([^']*)'",package))
 code=valid_code(fields.get('versionCode',''))
 if fields.get('name')!='com.atelier.android' or fields.get('versionName')!=version or (version_code is not None and code!=version_code):
  raise ValueError('Unexpected APK package or version')
 label='影之工坊' if channel=='release' else '影之工坊 测试版'
 if f"application-label:'{label}'" not in badging.splitlines():
  raise ValueError('Unexpected APK label for selected channel')
 return code

def check_upgrade(dist,version,version_code,read_badging):
 # Match AppUpdates.compareVersions: 1.3.0 and 1.3.0.0 are equivalent.
 def ordered(name):
  parts=tuple(map(int,name.split('.')))
  return parts+(0,)*(4-len(parts))
 previous=[]
 for apk in dist.glob('Shadowverse-Atelier-Android-v*.apk'):
  match=re.fullmatch(r'Shadowverse-Atelier-Android-v('+VERSION_PATTERN+r')\.apk',apk.name)
  if match and match[1]!=version and apk.is_file():
   previous.append((ordered(match[1]),match[1],apk))
 if not previous:return None,None
 highest,name,path=max(previous)
 if highest>=ordered(version):
  raise ValueError(f'Android versionName must exceed previous release {name}')
 code=verify_badging(read_badging(path),name,None,'release')
 if version_code<=code:
  raise ValueError(f'Android versionCode must exceed {code} from previous release {name}')
 return name,code

def verify_checksums(apk,channel,digest):
 expected=f"{digest}  {apk.name}"
 version=apk.stem.removeprefix('Shadowverse-Atelier-Android-')
 files=[f'SHA256-{version}.txt']
 if channel=='release':
  files.append('SHA256.txt')
 for name in files:
  path=apk.with_name(name)
  if not path.is_file() or path.read_text('utf-8-sig').strip()!=expected:
   raise ValueError(f"{name} missing or does not match {apk.name}")

def verify_channel(channel,marker,dex):
 # This marker is part of the signed APK. Never infer a production release
 # from a file name or the absence of a test flag on an older build.
 if marker is None and channel=='release':
  raise ValueError('Missing signed release channel marker')
 if marker is not None and marker!=channel.encode('ascii'):
  raise ValueError('Incorrect APK channel marker')
 if (LOCAL.encode() in dex)!=(channel=='local-test'):
  raise ValueError('Unexpected loopback configuration')
 # Legacy test builds predate the marker. The HTTP header name is present
 # in every build, even when the corresponding constant is empty.
 has_test_code=re.search(rb'@[a-f0-9]{64}\x00',dex) is not None
 if has_test_code!=(channel=='cloud-test') or (has_test_code and b'X-Atelier-Test' not in dex):
  raise ValueError('Unexpected cloud test configuration')

def main():
 if not __debug__:raise RuntimeError('Distribution checks require Python without -O')
 p=argparse.ArgumentParser(description=__doc__)
 channels=p.add_mutually_exclusive_group()
 channels.add_argument('--channel',choices=CHANNELS)
 channels.add_argument('--cloud-test',dest='channel',action='store_const',const='cloud-test')
 p.add_argument('--offline',action='store_true',help='Verify the signed package without workshop settings or source fingerprint. Defaults to the release channel.')
 p.add_argument('--apk',type=Path);p.add_argument('--sdk',type=Path,default=Path('D:/AndroidSdk'));p.add_argument('--jdk',default='C:/Program Files/Java/jdk-17');p.add_argument('--json',type=Path);p.add_argument('--certificate',default=CERT);p.add_argument('--skip-source',action='store_true');a=p.parse_args()
 env=dict(os.environ,JAVA_HOME=a.jdk)
 if a.offline:
  for key in ('ATELIER_WORKSHOP_URL','ATELIER_TEST_CODE','ATELIER_WORKSHOP_CA'):env.pop(key,None)
  a.skip_source=True
  channel=a.channel or 'release'
  endpoint=code=ca=None
 else:
  endpoint=(env.get('ATELIER_WORKSHOP_URL') or LOCAL).rstrip('/')
  channel=a.channel or ('local-test' if endpoint==LOCAL else 'release')
  code=env.get('ATELIER_TEST_CODE','');ca=env.get('ATELIER_WORKSHOP_CA')
  if (channel=='local-test')!=(endpoint==LOCAL) or (endpoint!=LOCAL and not endpoint.startswith('https://')):
   p.error('Expected the workshop endpoint for the requested channel')
  if channel=='cloud-test':
   if not re.fullmatch('[a-f0-9]{64}',code):p.error('Expected a valid ATELIER_TEST_CODE')
   if ca:der=ssl.PEM_cert_to_DER_cert(Path(ca).read_text('ascii').strip())
  elif code or ca:p.error('ATELIER_TEST_CODE and ATELIER_WORKSHOP_CA are only valid with --cloud-test')
 if channel=='release' and a.certificate!=CERT:p.error('Release builds must use the original signing certificate')
 version,version_code,default=package_spec(channel)
 if a.apk is None:a.apk=default
 def run(*args):return subprocess.check_output(list(map(str,args)),env=env,text=True,encoding='utf-8',errors='replace',stderr=subprocess.STDOUT)
 temp=tempfile.TemporaryDirectory(prefix='atelier-apk-');cli_apk=Path(temp.name)/'app.apk';shutil.copyfile(a.apk,cli_apk)
 tools=a.sdk/'build-tools/34.0.0'
 signature=run(tools/'apksigner.bat','verify','--verbose','--print-certs',cli_apk)
 cert=re.search(r'certificate SHA-256 digest: ([0-9a-f]+)',signature).group(1);assert cert==a.certificate,'Unexpected update signing certificate'
 manifest=run(tools/'aapt.exe','dump','xmltree',cli_apk,'AndroidManifest.xml');assert 'E: instrumentation ' not in manifest,'Test instrumentation packaged';assert not re.search(r'android:debuggable[^\n]*(?:0xffffffff|true)',manifest),'Debuggable APK'
 badging=run(tools/'aapt.exe','dump','badging',cli_apk)
 verify_badging(badging,version,version_code,channel)
 if channel=='release':
  def read_previous(path):
   old=Path(temp.name)/'previous.apk'
   shutil.copyfile(path,old)
   return run(tools/'aapt.exe','dump','badging',old)
  previous,previous_code=check_upgrade(ROOT.parent/'android-dist',version,version_code,read_previous)
 if channel=='local-test':
  assert 'android:networkSecurityConfig' in manifest
  loopback=run(tools/'aapt.exe','dump','xmltree',cli_apk,'res/xml/workshop_loopback.xml')
  assert '127.0.0.1' in loopback and loopback.count('E: domain ')==1
 else:
  assert 'android:networkSecurityConfig' not in manifest
 with zipfile.ZipFile(cli_apk) as z:
  names=z.namelist();assert len(names)==len(set(names));assert z.testzip() is None
  banned=[n for n in names if re.search(r'(^|/)(qa-[^/]*|original-card-resources|applied-resources[^/]*|diagnostics|__pycache__)(/|$)',n) or n.lower().endswith(('.keystore','.jks','.p12','.log','.db','.sqlite','.apk','.idsig'))];assert not banned,banned
  assert [n for n in names if re.fullmatch(r'classes\d*\.dex',n)]==['classes.dex']
  assert z.read('assets/legacy-card-index.bin')==(ROOT/'assets/legacy-card-index.tsv.gz').read_bytes()
  assert 'android.permission.REQUEST_INSTALL_PACKAGES' in manifest and 'com.atelier.android.update' in manifest
  for cls in ['LegacyCardPack','VoiceBankFile','VoiceImport','ResourceTransaction','CardPackage','ApkDownload','UpdateProvider','ApkUpdateDialog','WorkshopHttp','WorkshopPackage','WorkshopInventory']:
   assert ('Lcom/atelier/android/'+cls+';').encode() in z.read('classes.dex'),cls
  dex=z.read('classes.dex');assert b'Lsmoke/' not in dex and b'MaterialRuntimeProbe' not in dex
  ids=set(re.findall(rb'android-'+re.escape(version.encode())+rb'-[0-9a-f]{12}',dex));assert len(ids)==1,'Unexpected build ID';build=ids.pop().decode()
  has_marker=MARKER in names
  verify_channel(channel,z.read(MARKER) if has_marker else None,dex)
  if endpoint:assert endpoint.encode() in dex,'Expected workshop endpoint is not embedded'
  if channel=='cloud-test' and not a.offline:
   assert b'X-Atelier-Test' in dex and code.encode() in dex,'Missing cloud test configuration'
   assert b'http://127.0.0.1:18790' not in dex,'Cloud test must not use loopback'
   if ca:assert base64.b64encode(der) in dex and b'workshop-private-root' in dex,'Incorrect workshop trust anchor'
  assert b'https://atelier.invalid/workshop' in z.read('assets/home.html')
  assert b'src="workshop.js"' in z.read('assets/mods.html') and b'href="workshop.css"' in z.read('assets/mods.html')
  assert b'window.cardWorkshop' in z.read('assets/workshop.js') and b'#card-workshop' in z.read('assets/workshop.css')
  abi=set(n.split('/')[1] for n in names if n.startswith('lib/'));assert abi=={'arm64-v8a','armeabi-v7a','x86','x86_64'}
  for architecture in abi:
   for lib in ('libatelier_voice.so','libatelier_encoder.so','libatelier_wemtool.so','libatelier_leaders.so'):
    b=z.read(f'lib/{architecture}/{lib}');assert b[:4]==b'\x7fELF';bit=b[4];off=struct.unpack_from('<Q' if bit==2 else '<I',b,32 if bit==2 else 28)[0];size,num=struct.unpack_from('<HH',b,54 if bit==2 else 42)
    for i in range(num):
     at=off+i*size
     if struct.unpack_from('<I',b,at)[0]==1:assert struct.unpack_from('<Q' if bit==2 else '<I',b,at+(48 if bit==2 else 28))[0]>=16384,(architecture,lib,'ELF load alignment')
  css=z.read('assets/mobile.css')
  assert css.startswith(b':root') and b'<html' not in css and b'.detail footer' in css
  if not a.skip_source:
   assert css==(ROOT/'assets/mobile.css').read_bytes()
   assert z.read('assets/guide.html')==(ROOT/'assets/guide.html').read_bytes(),'Outdated in-app guide'
  assert b'src="leader_entry.png"' in z.read('assets/home.html')
  cover=z.read('assets/leader_entry.png')
  assert cover.startswith(b'\x89PNG\r\n\x1a\n')
  if not a.skip_source:
   shared=ROOT.parent/'shared'
   if not shared.is_dir():shared=ROOT.parent/'rewrite-v1.2/desktop_app'
   assert cover==(shared/'leader_entry.png').read_bytes()
   for file in ('mods.js','workshop.css','workshop.js','stage-preview.js','stage-preview.css','field-guide.js'):
    assert z.read('assets/'+file)==(shared/file).read_bytes(),file
  for page in ('home','library','detail','settings','guide','background','homes'):
   html=z.read('assets/'+page+'.html')
   assert b'href="mobile.css"' in html and ('<body class="'+page+'">').encode() in html,page
  for n in ('assets/leaders.html','assets/leaders.js','assets/mods.html','assets/mods.js','assets/mods.css','assets/guide.html'  ,'assets/foil-native.js','assets/audio-licenses/NOTICE.txt','assets/audio-licenses/audio-tools-source.zip','assets/shizuku-LICENSE.txt'):assert n in names,n
  with zipfile.ZipFile(io.BytesIO(z.read('assets/audio-licenses/audio-tools-source.zip'))) as source:
   assert not any(n.lower().endswith(('.exe','.keystore','.jks')) for n in source.namelist())
 if not a.skip_source:
  source=run('pwsh','-NoProfile','-ExecutionPolicy','Bypass','-File',ROOT/'tools/verify-source.ps1','-Root',ROOT,*(['-CloudTest'] if channel=='cloud-test' else [])).strip();assert source==build,(source,build)
 report={'status':'PASS','sha256':hashlib.sha256(cli_apk.read_bytes()).hexdigest(),'build':build,'certificate_sha256':cert,'package':'com.atelier.android','version':version,'version_code':version_code,'min_sdk':26,'target_sdk':34,'abis':sorted(abi),'native_libraries':16,'elf_alignment':16384,'instrumentation':False,'debuggable':False,'user_data_in_package':False,'source_fingerprint_checked':not a.skip_source,'channel':channel,'channel_marker':has_marker,'workshop_config_checked':not a.offline}
 if channel=='release':report.update(previous_version=previous,previous_version_code=previous_code)
 if channel=='cloud-test':report['cloud_test']=True
 if ca:report['workshop_root_sha256']=hashlib.sha256(der).hexdigest()
 if a.apk.resolve()==default.resolve():
  verify_checksums(default,channel,report['sha256'])
  report['distribution_checksum_checked']=True
 if a.json:a.json.parent.mkdir(parents=True,exist_ok=True);a.json.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
 print(json.dumps(report,ensure_ascii=False,indent=2))
if __name__=='__main__':main()
