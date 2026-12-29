#!/usr/bin/env python3
"""Deterministic local-only examples. No environment, network or production data."""
import base64, json
from pathlib import Path
from collections import Counter
ROOT = Path(__file__).resolve().parents[1]
GIB=1024**3
def uid(n): return "00000000-0000-4000-8000-%012d" % n
def dt(m,d,y=2026): return f"{y}-{m:02}-{d:02}T13:00:00.000Z"
squads = [dict(uuid=uid(90+i),name=s) for i,s in enumerate(("Standard","Premium","Test"))]
profiles = [dict(uuid=uid(80+i),name=name,
    inbounds=[dict(uuid=uid(70+i),tag="EDGE_"+str(i+1))])
    for i,name in enumerate(("Standard","North"))]
nodes = []
for i,(city,country,online,load,limit) in enumerate((
        ("Helsinki","FI",6,358,750),("Frankfurt","DE",4,714,1024),("Amsterdam","NL",3,219,800),
        ("Paris","FR",0,153,500),("Stockholm","SE",1,286,550),("Madrid","ES",0,11,100))):
    nodes.append(dict(uuid=uid(i+1), id=i+1,name=city+" 0"+str(i+1),countryCode=country,
        address=f"192.0.2.{10+i}",port=2222,isConnected=i not in (3,5),isDisabled=i==5,isConnecting=False,
        proxyUrl=None,lastStatusChange=dt(12,10+i),lastStatusMessage=None,isTrafficTrackingActive=True,
        trafficResetDay=1,trafficLimitBytes=limit*GIB,trafficUsedBytes=load*GIB,notifyPercent=90,viewPosition=i,
        consumptionMultiplier=1,nodeConsumptionMultiplier=1,tags=["CORE" if i<2 else "EDGE"],integrationUuids=[],ips=[],
        createdAt=dt(8,3),updatedAt=dt(11,10),configProfile=dict(activeConfigProfileUuid=uid(80),activeInbounds=profiles[0]["inbounds"]),
        providerUuid=None,provider=None,activePluginUuid=None,system=None,versions={"xray":"26.2.6","node":"2.8.0"},
        xrayUptime=328426 if online else 0,usersOnline=online,note=None))
names = "aurora orbit delta artemis echo comet polaris rio zenith atlas iris brook nova nimbus terra lumen fjord solace vega drift lotus ripple fern jade solar cobalt lynx west jadeite frost cloud ash".split()
users=[]
for i,name in enumerate(names):
    status = ("ACTIVE","ACTIVE","LIMITED","ACTIVE","DISABLED","ACTIVE","EXPIRED","ACTIVE")[i%8]
    amount = (42,87,100,16,5,73,28,21)[i%8]
    users.append(dict(id=1001+i,username=name,status=status,trafficLimitBytes=100*GIB if i%7!=3 else 0,
        trafficLimitStrategy="MONTH",expireAt=dt(11,18) if status=="EXPIRED" else dt(i%7+1,i%25+1,2027),
        telegramId=None,email=None,description=None,tag=["PRO","BASIC",None][i%3],hwidDeviceLimit=3,
        externalSquadUuid=None,lastTriggeredThreshold=0,subRevokedAt=None,lastTrafficResetAt=dt(12,1),
        createdAt=dt(9,i%25+1),updatedAt=dt(12,3),activeInternalSquads=[squads[1 if i%3==0 else 0]],
        userTraffic=dict(usedTrafficBytes=amount*GIB,lifetimeUsedTrafficBytes=(amount+163)*GIB,
            onlineAt=dt(12,21) if status=="ACTIVE" else dt(11,10),firstConnectedAt=dt(10,8),
            lastConnectedNodeUuid=nodes[i%3]["uuid"])))
counts=Counter(u['status'] for u in users)
stats = dict(cpu=dict(cores=4),memory=dict(total=8*GIB,free=5*GIB,used=3*GIB),uptime=1134281,timestamp=1797858000000,
    users=dict(statusCounts=counts,totalUsers=len(users)),onlineStats=dict(lastDay=21,lastWeek=26,neverOnline=1,onlineNow=14),
    nodes=dict(totalOnline=14,totalBytesLifetime=str(13571*GIB)))
bw = {k:dict(current=f"{v} GiB",previous=f"{old} GiB",difference=f"{v-old} GiB") for k,v,old in (
    ("bandwidthLastTwoDays",73,62),("bandwidthLastSevenDays",517,465),("bandwidthLast30Days",2491,2618),
    ("bandwidthCalendarMonth",1741,1622),("bandwidthCurrentYear",13571,10893))}
health = dict(runtimeMetrics=[dict(rss=187000000,heapUsed=72000000,heapTotal=120000000,external=17000000,
    arrayBuffers=4000000,eventLoopDelayMs=11.872651234,eventLoopP99Ms=14.2,activeHandles=48,uptime=264010,pid=11,
    timestamp=1797858000000,instanceId="0",instanceType="api")])
for i,profile in enumerate(profiles):
    for inbound in profile["inbounds"]:
        inbound.update(type="vless",network="tcp",port=8443,profileUuid=profile["uuid"])
    config=dict(log=dict(loglevel="warning"),inbounds=[dict(port=8443,tag=profile["inbounds"][0]["tag"],
        protocol="vless",settings=dict(clients=[],decryption="none"))],outbounds=[dict(tag="DIRECT",protocol="freedom")])
    linked=[dict(uuid=n["uuid"],name=n["name"],countryCode=n["countryCode"]) for n in nodes
            if n["configProfile"]["activeConfigProfileUuid"]==profile["uuid"]]
    profile.update(config=config,nodes=linked,tags=["EDGE" if i else "CORE"],viewPosition=i,updatedAt=dt(12,5))
internal=[]
for i,squad in enumerate(squads):
    linked=[p["inbounds"][0] for p in profiles[:2-i]]
    count=sum(1 for u in users if squad in u["activeInternalSquads"])
    internal.append(dict(**squad,viewPosition=i,tags=["EU"] if i==0 else [],inbounds=linked,updatedAt=dt(11,5+i),
        info=dict(membersCount=count,inboundsCount=len(linked))))
external=[dict(uuid=uid(110),name="Travel",viewPosition=0,tags=["MOBILE"],updatedAt=dt(10,3),
    info=dict(membersCount=0),templates=[],hostOverrides={},subscriptionSettings=dict(randomizeHosts=True),
    hwidSettings=None,customRemarks=None,responseHeadersAdd={},responseHeadersRemove=[])]
snippets=[dict(name="routing/direct",snippet=[dict(protocol="freedom",tag="DIRECT")])]
hosts=[]
for i,profile in enumerate(profiles):
    hosts.append(dict(uuid=uid(200+i),remark=["Helsinki · EDGE","Stockholm · EDGE"][i],address=f"192.0.2.{75+i}",
        port=8443,viewPosition=i,isDisabled=bool(i),isHidden=False,securityLayer="DEFAULT",tags=["EDGE"],
        inbound=dict(configProfileUuid=profile["uuid"],configProfileInboundUuid=profile["inbounds"][0]["uuid"]),
        nodes=[profile["nodes"][0]["uuid"]] if profile["nodes"] else [],internalSquads=dict(mode="EXCLUDE",squads=[]),
        mapper={},alpn="h2,http/1.1",path="/edge",excludeFromSubscriptionTypes=[],includeInSrrRules=[]))
templates=[]
for i,kind in enumerate(("XRAY_JSON","MIHOMO","STASH","SINGBOX","CLASH")):
    yaml=kind in ("MIHOMO","STASH","CLASH")
    templates.append(dict(uuid=uid(300+i),name="Default",tags=[],templateType=kind,viewPosition=0,
        templateJson=None if yaml else {"outbounds":[]},
        encodedTemplateYaml=base64.b64encode(b"mode: rule\nproxies: []\n").decode() if yaml else None))
demo_translation_pairs={
    "installationGuideHeader":("Установка","Installation guide"),"connectionKeysHeader":("Ключи подключения","Connection keys"),
    "linkCopied":("Ссылка скопирована","Link copied"),"linkCopiedToClipboard":("Скопировано в буфер","Copied to clipboard"),
    "getLink":("Получить ссылку","Get link"),"scanQrCode":("Сканировать QR-код","Scan QR code"),
    "scanQrCodeDescription":("Описание QR-кода","QR code description"),"copyLink":("Копировать ссылку","Copy link"),
    "name":("Имя","Name"),"status":("Статус","Status"),"active":("Активна","Active"),"inactive":("Неактивна","Inactive"),
    "expires":("Истекает","Expires"),"bandwidth":("Трафик","Bandwidth"),"scanToImport":("Сканировать для импорта","Scan to import"),
    "expiresIn":("Осталось","Expires in"),"expired":("Истекла","Expired"),"unknown":("Неизвестно","Unknown"),"indefinitely":("Бессрочно","Indefinitely")}
icon='<svg viewBox="0 0 24 24"><path d="M4 4h16v16H4z"/></svg>'
configs=[dict(uuid="00000000-0000-0000-0000-000000000000",name="Default",viewPosition=0,tags=["WEB"],
    config=dict(version="1",locales=["ru","en"],brandingSettings=dict(title="North",logoUrl="",supportUrl="about:blank"),
        uiConfig=dict(subscriptionInfoBlockType="cards",installationGuidesBlockType="timeline"),
        baseSettings=dict(metaTitle="North",metaDescription="North",showConnectionKeys=False,hideGetLinkButton=False),
        baseTranslations={k:dict(ru=ru,en=en) for k,(ru,en) in demo_translation_pairs.items()},svgLibrary=dict(Sample=icon),
        platforms=dict(android=dict(displayName=dict(ru="Android",en="Android"),svgIconKey="Sample",apps=[
            dict(name="Example App",featured=True,svgIconKey="Sample",blocks=[dict(svgIconKey="Sample",svgIconColor="cyan",
                title=dict(ru="Установка",en="Install"),description=dict(ru="Тестовая инструкция",en="Sample instruction"),
                buttons=[dict(link="demo:install",type="external",text=dict(ru="Открыть",en="Open"),svgIconKey="Sample")])])]))))]
fixture={"templates":templates,"configs":configs,"hosts":hosts,"stats":stats,"bandwidth":bw,"health":health,"users":users,"nodes":nodes,"squads":squads,"profiles":profiles,
         "internalSquads":internal,"externalSquads":external,"snippets":snippets}
out=ROOT/"app/src/main/assets/demo.json"
out.write_text(json.dumps(fixture,separators=(",",":"))+"\n")
assert all(s not in out.read_text().lower() for s in ["https://","http://","token","password","secret","@"])
print(len(users),"synthetic users,",len(nodes),"synthetic nodes")
