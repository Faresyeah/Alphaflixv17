const cors = {"Access-Control-Allow-Origin":"*","Access-Control-Allow-Headers":"Authorization,Content-Type","Access-Control-Allow-Methods":"GET,POST,OPTIONS"};
const json=(data,status=200)=>new Response(JSON.stringify(data),{status,headers:{...cors,"Content-Type":"application/json"}});
const MAX_BODY_BYTES=64*1024;
const MAX_FEED_BYTES=1024*1024;
const textEncoder=new TextEncoder();

async function readJson(request,maxBytes=MAX_BODY_BYTES){
  const declared=Number(request.headers.get('Content-Length')||0);
  if(declared>maxBytes)throw new Error('payload too large');
  const raw=await request.text();
  if(textEncoder.encode(raw).length>maxBytes)throw new Error('payload too large');
  try{return JSON.parse(raw);}catch{throw new Error('invalid json');}
}
async function userFor(request,env){
  const token=(request.headers.get('Authorization')||'').replace(/^Bearer\s+/i,'');
  if(!token||token.length>8192)throw new Error('unauthorized');
  const r=await fetch(`${env.SUPABASE_URL}/auth/v1/user`,{headers:{apikey:env.SUPABASE_ANON_KEY,Authorization:`Bearer ${token}`}});
  if(!r.ok)throw new Error('unauthorized');
  const user=await r.json();
  if(!user?.id)throw new Error('unauthorized');
  return user;
}
async function db(env,path,init={}){
  const r=await fetch(`${env.SUPABASE_URL}/rest/v1/${path}`,{...init,headers:{apikey:env.SUPABASE_SERVICE_ROLE_KEY,Authorization:`Bearer ${env.SUPABASE_SERVICE_ROLE_KEY}`,'Content-Type':'application/json',...(init.headers||{})}});
  const body=await r.text();
  if(!r.ok)throw new Error(`database ${r.status}`);
  if(!body.trim())return null;
  try{return JSON.parse(body);}catch{throw new Error('invalid database response');}
}
function b64url(bytes){return btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/=/g,'').replace(/\+/g,'-').replace(/\//g,'_');}
async function fcmAccess(env){
  const now=Math.floor(Date.now()/1000),header=b64url(textEncoder.encode(JSON.stringify({alg:'RS256',typ:'JWT'}))),claim=b64url(textEncoder.encode(JSON.stringify({iss:env.FIREBASE_CLIENT_EMAIL,scope:'https://www.googleapis.com/auth/firebase.messaging',aud:'https://oauth2.googleapis.com/token',iat:now,exp:now+3600}))),unsigned=`${header}.${claim}`;
  const pem=env.FIREBASE_PRIVATE_KEY.replace(/\\n/g,'\n').replace(/-----BEGIN PRIVATE KEY-----|-----END PRIVATE KEY-----|\s/g,'');
  const key=await crypto.subtle.importKey('pkcs8',Uint8Array.from(atob(pem),c=>c.charCodeAt(0)),{name:'RSASSA-PKCS1-v1_5',hash:'SHA-256'},false,['sign']);
  const sig=await crypto.subtle.sign('RSASSA-PKCS1-v1_5',key,textEncoder.encode(unsigned));
  const assertion=`${unsigned}.${b64url(sig)}`;
  const form=new URLSearchParams({grant_type:'urn:ietf:params:oauth:grant-type:jwt-bearer',assertion});
  const r=await fetch('https://oauth2.googleapis.com/token',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},body:form});
  if(!r.ok)throw new Error('FCM OAuth failed');
  const result=await r.json();
  if(!result.access_token)throw new Error('FCM OAuth failed');
  return result.access_token;
}
const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function fcmSend(env,access,token,message){
  const url=`https://fcm.googleapis.com/v1/projects/${env.FIREBASE_PROJECT_ID}/messages:send`;
  const contentId=String(message.content_id||message.id||'').slice(0,200);
  const contentType=String(message.content_type||message.type||'episode').slice(0,40);
  const category=String(message.category||(/admin|announcement/i.test(contentType)?'admin':/favorite/i.test(contentType)?'favorites':/movie|film/i.test(contentType)?'movies':'episodes')).slice(0,24);
  const profileId=String(message.profile_id||'').slice(0,80);
  const proposedLink=String(message.deep_link||'');
  const deepLink=/^alphaflix:\/\/(?:content|home)(?:\/[^\s]{0,300})?$/.test(proposedLink)?proposedLink:`alphaflix://content/${encodeURIComponent(contentId)}`;
  const title=String(message.title||'حلقة جديدة').slice(0,120);
  const body=String(message.body||message.name||'تمت إضافة محتوى جديد').slice(0,500);
  for(let attempt=0;attempt<3;attempt++){
    let response;
    try{response=await fetch(url,{method:'POST',headers:{Authorization:`Bearer ${access}`,'Content-Type':'application/json'},body:JSON.stringify({message:{token,android:{priority:'HIGH'},data:{content_id:contentId,content_type:contentType,category,profile_id:profileId,deep_link:deepLink,title,body}}})});}
    catch(error){if(attempt===2)throw error;await sleep(250*(2**attempt));continue;}
    if(response.ok)return 'sent';
    const responseText=await response.text();
    let details={};try{details=JSON.parse(responseText);}catch{}
    const fcmCodes=(details.error?.details||[]).map(item=>item.errorCode);
    if(response.status===404||fcmCodes.includes('UNREGISTERED'))return 'invalid-token';
    if(response.status===429||response.status>=500){if(attempt===2)throw new Error('temporary FCM failure');await sleep(250*(2**attempt));continue;}
    throw new Error('FCM delivery failed');
  }
  throw new Error('temporary FCM failure');
}
export async function activeDeviceTokens(env){
  const tokens=[];
  for(let offset=0;;offset+=500){
    const rows=await db(env,`device_tokens?select=fcm_token&active=eq.true&order=fcm_token.asc&limit=500&offset=${offset}`);
    const page=Array.isArray(rows)?rows:[];
    tokens.push(...page.map(row=>row?.fcm_token).filter(token=>typeof token==='string'&&token.length>0));
    if(page.length<500)break;
  }
  return tokens;
}
async function sendRelease(env,release){
  const tokens=await activeDeviceTokens(env);
  if(!tokens.length)return {recipients:0};
  const access=await fcmAccess(env);
  let recipients=0,failures=0;
  for(const token of tokens){
    try{
      const result=await fcmSend(env,access,token,release);
      if(result==='sent')recipients++;
      else await db(env,`device_tokens?fcm_token=eq.${encodeURIComponent(token)}`,{method:'PATCH',body:JSON.stringify({active:false})});
    }catch{failures++;}
  }
  if(failures)throw new Error('one or more FCM deliveries failed');
  return {recipients};
}
async function register(request,env){
  const user=await userFor(request,env),body=await readJson(request);
  if(typeof body?.token!=='string'||body.token.length<20||body.token.length>4096)return json({error:'invalid token'},400);
  await db(env,`device_tokens?on_conflict=fcm_token`,{method:'POST',headers:{Prefer:'resolution=merge-duplicates,return=minimal'},body:JSON.stringify({user_id:user.id,fcm_token:body.token,platform:'android',active:true,updated_at:new Date().toISOString()})});
  return json({ok:true});
}
function safeRelease(item){
  if(!item||typeof item!=='object'||Array.isArray(item))return null;
  const id=String(item.id||item.guid||'').slice(0,200);
  if(!id)return null;
  const clean={id};
  for(const key of ['title','name','body','deep_link','content_type','type','category','profile_id'])if(typeof item[key]==='string')clean[key]=item[key].slice(0,key==='body'?500:key==='deep_link'?500:200);
  clean.content_id=id;
  return clean;
}
async function ingestFeed(env){
  if(!env.RELEASE_FEED_URL)return;
  const response=await fetch(env.RELEASE_FEED_URL,{headers:{Accept:'application/json'}});
  if(!response.ok)return;
  const raw=await response.text();
  if(textEncoder.encode(raw).length>MAX_FEED_BYTES)return;
  let data;try{data=JSON.parse(raw);}catch{return;}
  const items=Array.isArray(data)?data:data?.items;
  if(!Array.isArray(items))return;
  const rows=[];
  for(const rawItem of items){
    const item=safeRelease(rawItem);if(!item)continue;
    const published=typeof rawItem.published_at==='string'&&Number.isFinite(Date.parse(rawItem.published_at))?rawItem.published_at:new Date().toISOString();
    rows.push({id:item.id,title:item.title||item.name||'حلقة جديدة',published_at:published,release_payload:item});
  }
  for(let offset=0;offset<rows.length;offset+=100){
    await db(env,'release_events?on_conflict=id',{method:'POST',headers:{Prefer:'resolution=ignore-duplicates,return=minimal'},body:JSON.stringify(rows.slice(offset,offset+100))});
  }
}
function retryAt(attempt){const minutes=Math.min(24*60,Math.max(1,2**Math.min(attempt,10)));return new Date(Date.now()+minutes*60*1000).toISOString();}
async function deliverPending(env){
  const now=encodeURIComponent(new Date().toISOString());
  const events=await db(env,`release_events?select=id,title,release_payload,attempt_count&notified_at=is.null&next_attempt_at=lte.${now}&order=created_at.asc&limit=25`);
  for(const event of events||[]){
    const release=event.release_payload&&typeof event.release_payload==='object'?event.release_payload:{id:event.id,title:event.title};
    try{
      const result=await sendRelease(env,release);
      const attempts=Number(event.attempt_count||0)+1;
      const update=result.recipients>0?{attempt_count:attempts,notified_at:new Date().toISOString(),last_error:null}:{attempt_count:attempts,next_attempt_at:retryAt(attempts),last_error:'no active recipients'};
      await db(env,`release_events?id=eq.${encodeURIComponent(event.id)}`,{method:'PATCH',body:JSON.stringify(update)});
    }catch{
      const attempts=Number(event.attempt_count||0)+1;
      await db(env,`release_events?id=eq.${encodeURIComponent(event.id)}`,{method:'PATCH',body:JSON.stringify({attempt_count:attempts,next_attempt_at:retryAt(attempts),last_error:'push delivery failed'})});
    }
  }
}
export default {
  async fetch(request,env){
    if(request.method==='OPTIONS')return new Response(null,{headers:cors});
    const url=new URL(request.url);
    try{
      if(url.pathname==='/health'&&request.method==='GET')return json({ok:true,service:'alphaflix-v17'});
      if(url.pathname==='/v1/device/register'&&request.method==='POST')return await register(request,env);
      if(url.pathname==='/v1/admin/notify'&&request.method==='POST'){
        if(!env.ADMIN_SECRET||request.headers.get('X-Admin-Secret')!==env.ADMIN_SECRET)return json({error:'forbidden'},403);
        const release=await readJson(request);
        if(!release||typeof release!=='object'||Array.isArray(release))return json({error:'invalid release'},400);
        const result=await sendRelease(env,release);
        return json({sent:true,recipients:result.recipients});
      }
      return json({error:'not found'},404);
    }catch(error){
      if(error.message==='unauthorized')return json({error:'unauthorized'},401);
      if(error.message==='payload too large'||error.message==='invalid json')return json({error:error.message},400);
      return json({error:'internal error'},500);
    }
  },
  async scheduled(event,env,ctx){
    ctx.waitUntil((async()=>{
      try{await ingestFeed(env);}catch{}
      try{await deliverPending(env);}catch{}
    })());
  }
};
