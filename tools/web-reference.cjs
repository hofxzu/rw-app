// Serve a local public Web UI build inside a disposable, offline browser context.
const {chromium} = require('../.local/web/node_modules/playwright-core');
const fs = require('node:fs');
const path = require('node:path');
const demo = require('../app/src/main/assets/demo.json');
const root = path.resolve(__dirname,'../.local/refs/frontend/dist');
const out = path.resolve(__dirname,'../docs/screens/web');
fs.mkdirSync(out,{recursive:true});
const origin='https://reference.invalid';
const empty = name => ({[name]:[],total:0});
const users = demo.users.map((u,i)=>({...u,shortUuid:"example"+u.id,
  subscriptionUrl:origin+'/example/'+u.id,ssPassword:'DEMO-ONLY',trojanPassword:'DEMO-ONLY',
  vlessUuid:'00000000-0000-4000-8000-00000000'+u.id}));
const fixture = {
  '/keygen':{secretKey:''},'/metadata/user/1001':{metadata:{}},
  '/auth/status':{isLoginAllowed:true,isRegisterAllowed:false,authentication:{password:{enabled:true},
    passkey:{enabled:false},oauth2:{providers:{github:false,telegram:false,yandex:false,pocketid:false,keycloak:false,generic:false}}},
    branding:{title:null,logoUrl:null}},
  '/auth/login':{accessToken:'synthetic-local-session'},
  '/system/metadata':{version:'3.4.11',build:{time:'2026-12-01T10:00:00Z',number:'1'},
    git:{backend:{commitSha:'1f64d22',branch:'fixture',commitUrl:origin},frontend:{commitSha:'a0a1325',commitUrl:origin}}},
  '/system/configuration':{notifications:{webhook:false,bandwidthUsage:null,notConnectedAfter:null,expirationNotifications:null},
    service:{cleanUsageHistory:false,disableUserUsageRecords:false,disableSrhRecords:false,exportToRedisStream:false},
    misc:{shortUuidLength:12,subPublicDomain:'reference.invalid',userUsageIgnoreBelowBytes:0}},
  '/system/stats':demo.stats,'/system/stats/bandwidth':demo.bandwidth,'/system/health':demo.health,
  '/internal-squads':{total:3,internalSquads:demo.squads.map((s,i)=>({...s,tags:[],viewPosition:i,
    info:{membersCount:users.filter(u=>u.activeInternalSquads[0].uuid===s.uuid).length,inboundsCount:0},
    inbounds:[],createdAt:users[0].createdAt,updatedAt:users[0].updatedAt}))},
  '/external-squads':empty('externalSquads'),'/users/tags':{tags:['PRO','BASIC']},
  '/users':{total:users.length,users},'/nodes':demo.nodes,'/nodes/tags':{tags:['CORE','EDGE']},
  '/config-profiles':empty('configProfiles'),'/hosts':[],'/node-plugins':empty('nodePlugins'),
  '/node-integrations':empty('nodeIntegrations'),'/infra-billing/providers':empty('providers'),
  '/subscription-templates':empty('templates'),'/subscription-page-configs':empty('configs')
};
for(const u of users) fixture['/users/'+u.id]=u;
for(const n of demo.nodes){fixture['/nodes/'+n.uuid]=n;fixture['/metadata/node/'+n.uuid]={metadata:{}};}

async function run(){
 const browser=await chromium.launch({executablePath:'/usr/bin/chromium',headless:true,
   chromiumSandbox:true,args:['--disable-dev-shm-usage','--disable-background-networking','--disable-sync','--disable-gpu']});
 try{
  const c=await browser.newContext({locale:'ru-RU',timezoneId:'UTC',serviceWorkers:'block',viewport:{width:1366,height:900}});
  await c.route('**/*',async r=>{
    const url=new URL(r.request().url());
    if(url.origin!==origin)return r.abort();
    if(url.pathname.startsWith('/api/')){
      const key=url.pathname.slice(4).replace(/\/$/,'');
      if(!(key in fixture)){console.log('unhandled fixture',key);return r.fulfill({status:404,json:{}});}
      return r.fulfill({status:200,json:{response:fixture[key]}});
    }
    const route=/^\/(auth|dashboard)(\/|$)/.test(url.pathname)||url.pathname==='/'?'/index.html':url.pathname;
    const target=path.resolve(root,'.'+decodeURIComponent(route));
    if(!target.startsWith(root+path.sep)||!fs.existsSync(target)||!fs.statSync(target).isFile())return r.fulfill({status:404,body:''});
    return r.fulfill({path:target});
  });
  await c.addInitScript(()=>localStorage.setItem('miscStore',JSON.stringify({state:{disclaimerAccepted:true,mobileWarningClosed:true,srrAdvancedModalClosed:false},version:3})));
  const page=await c.newPage();
  page.on('pageerror',e=>console.log('web fixture error',e.message.slice(0,200)));
  page.on('console',m=>{if(m.type()==='error')console.log(m.text().slice(0,115))});
  page.setDefaultTimeout(18000);
  const snap=async name=>{
   await page.evaluate(()=>document.fonts.ready);
   await page.waitForTimeout(1000);
   console.log(name, (await page.locator('body').innerText()).slice(0,220).replaceAll('\n',' '));
   await page.screenshot({path:path.join(out,name+'.png'),animations:'disabled'});
  };
  await page.goto(origin+'/auth/login');
  await page.locator('input[type=password]').first().waitFor();
  await snap('login');
  await page.locator('form input:not([type=password])').first().fill('demo');
  await page.locator('input[type=password]').first().fill('fixture-only');
  await page.locator('form button[type=submit]').first().click();
  await page.waitForURL('**/dashboard/home');
  await snap('home');
  for(const [route,match] of [['users','aurora'],['nodes','Helsinki 01']]){
   await page.goto(origin+'/dashboard/management/'+route);
   await page.getByText(match,{exact:false}).first().waitFor({state:'visible'});
   await snap(route);
   await page.getByText(match,{exact:false}).first().click();
   await page.waitForTimeout(600);
   await snap(route+'-detail');
  }
  await page.setViewportSize({width:412,height:892});
  await page.goto(origin+'/dashboard/home');
  await snap('mobile-home');
 }finally{await browser.close()}
}
run().catch(e=>{console.error(e.message.slice(0,675));process.exitCode=1;});
