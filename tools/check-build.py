#!/usr/bin/env python3
"""Structural Android checks. Never opens a private profile or reads the environment."""
from pathlib import Path
import xml.etree.ElementTree as ET
import hashlib, re, sys, zipfile, subprocess
base=Path(__file__).resolve().parents[1]
src=base/'app/src/main'
ns='{http://schemas.android.com/apk/res/android}'
app=ET.parse(src/'AndroidManifest.xml').find('application')
for attr,value in dict(allowBackup='false',usesCleartextTraffic='false',fullBackupContent='@xml/backup_rules',dataExtractionRules='@xml/data_extraction_rules').items():
    assert app.get(ns+attr)==value,attr
legacy=ET.parse(src/'res/xml/backup_rules.xml').getroot()
modern=ET.parse(src/'res/xml/data_extraction_rules.xml')
required=set('root file database sharedpref external device_root device_file device_database device_sharedpref'.split())
for tag in legacy,modern.find('cloud-backup'),modern.find('device-transfer'):
    assert tag is not None
    assert {i.get('domain') for i in tag.findall('exclude') if i.get('path')=='.'}==required
for f in src.rglob('*.kt'):
    code=f.read_text()
    # Keep untrusted JSON on the checked path while the decoder is pinned.
    if f.name!="BoundedJson.kt":
        assert not re.search(r"\b(parseToJsonElement|decodeFromString|decodeFromStream|decodeToSequence)\b",code),f
    assert not re.search(r'(?:android\.webkit\.WebView|androidx\.browser|CustomTabsIntent|X-Remnawave-Client-Type|Log\.[dviwe]\(|println\(|TrustAll|ignoreSslErrors|allowAllHostnames|HttpLoggingInterceptor|\.followRedirects\(true\))',code),f
demo=src/'assets/demo.json'
assert not any(item in demo.read_text().lower() for item in ('https://','http://','token','secret','password','@'))
for filename in sys.argv[1:]:
    path=Path(filename)
    with zipfile.ZipFile(path) as apk:
        assert apk.testzip() is None
        files=apk.namelist()
        assert apk.read('assets/demo.json')==demo.read_bytes()
        assert not any(n.lower().endswith(('.env','.keystore','.jks','.pem','.p12','.log','.html','.js')) for n in files)
        assert not any('.local/' in n or n.startswith('docs/') for n in files)
        # aapt2 resource optimization renames physical paths; inspect the actual
        # manifest references and both compiled XML documents instead of filenames.
        manifest=subprocess.check_output(["aapt2","dump","xmltree","--file","AndroidManifest.xml",str(path)],text=True)
        for flag in ("allowBackup","usesCleartextTraffic"):
            assert re.search(r":"+flag+r"\([^)]*\)=false",manifest),flag
        resources=subprocess.check_output(["aapt2","dump","resources",str(path)],text=True)
        # AndroidX Biometric uses an AppCompat dialog on API 26–27. Check the
        # packaged theme, including after release resource shrinking.
        app_theme = re.search(r" style/AppTheme\n((?: {6}[^\n]*\n)+)", resources)
        assert app_theme and re.search(r"alertDialogTheme\(0x[0-9a-f]+\)=@style/Theme\.AppCompat\.Dialog\.Alert\b", app_theme[1]), "Missing AppCompat fingerprint dialog theme"
        for attr,name in (("fullBackupContent","backup_rules"),("dataExtractionRules","data_extraction_rules")):
            ref=re.search(r":"+attr+r"\([^)]*\)=@(0x[0-9a-f]+)",manifest)
            entry=re.search(r"resource (0x[0-9a-f]+) xml/"+name+r"\n[^\n]*\(file\) (\S+) type=XML",resources)
            assert ref and entry and ref[1]==entry[1] and entry[2] in files,name
            tree=subprocess.check_output(["aapt2","dump","xmltree","--file",entry[2],str(path)],text=True)
            parts=[tree] if name=="backup_rules" else [tree.split("E: cloud-backup",1)[1].split("E: device-transfer",1)[0],tree.split("E: device-transfer",1)[1]]
            for part in parts:
                assert set(re.findall(r'A: domain="([^"]+)"',part))==required,name
                assert len(re.findall(r'A: path="\."',part))==len(required),name
                assert "E: include" not in part,name
        for n in files:
            if n.endswith('.dex'):
                body=apk.read(n)
                assert b'1f64d22b5e1c44968a0ec4a7f29d97fd7d871dd0' in b''.join(apk.read(x) for x in files if x.endswith('.dex'))
                assert not re.search(rb'eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{16,}',body)
    print(path.name,path.stat().st_size,hashlib.sha256(path.read_bytes()).hexdigest())
print("Manifest, backup exclusions, synthetic assets and static checks passed")
