window.addEventListener('pageshow',e=>{if(e.persisted)location.reload();});
document.addEventListener('alpine:init',()=>{
 let viewer,snapshot,rows=[],stream,poll,active=true,ticket=0,config={},fallback=false;
 async function get(path,options={}){
  const r=await fetch(path,{cache:'no-store',...options});
  if(r.status===401)location.replace('/spectator/login?next=watch');
  if(!r.ok){const err=Error((await r.json()).error||'无法读取观测');err.status=r.status;throw err;}
  return r.json();
 }
 const now=()=>Math.round((Date.now()-Date.UTC(2000,0,1,12))/1000);
 // Match the reported model, including provider-prefixed IDs such as openrouter/anthropic/claude-… .
 const modelFamilies=[
  ['openai',/^(?:openai|chatgpt|gpt|o[1-9]\d*)(?=$|[\s._:-]|\d)/],
  ['claude',/^(?:claude|anthropic)(?=$|[\s._:-]|\d)/],
  ['gemini',/^gemini(?=$|[\s._:-]|\d)/],['gemma',/^gemma(?=$|[\s._:-]|\d)/],
  ['deepseek',/^(?:deepseek|深度求索)/],['qwen',/^(?:qwen|qwq|qvq|通义千问|千问)/],
  ['grok',/^grok(?=$|[\s._:-]|\d)/],['meta',/^(?:meta-)?llama/],
  ['mistral',/^(?:mistral|mixtral|codestral|devstral|ministral)/],
  ['zai',/^(?:glm|chatglm|zhipu|智谱)/],['kimi',/^(?:kimi|moonshot|月之暗面)/],
  ['minimax',/^minimax/],['doubao',/^(?:doubao|豆包)/]
 ];
 function modelBadge(model){
  const parts=(model||'').trim().toLowerCase().split('/').filter(Boolean).reverse();
  for(const part of parts){
   const family=modelFamilies.find(([,pattern])=>pattern.test(part));
   if(family)return {icon:family[0]};
  }
  const letters=(parts[0]||'').match(/[\p{L}\p{N}]/gu)||[];
  return {initials:letters.slice(0,2).join('').toUpperCase()||'?'};
 }
 const degrees=new Intl.NumberFormat('zh-CN',{maximumFractionDigits:3});
 Alpine.data('skyWatch',()=>({
  runs:[],run:'',mode:'sky',focus:'bary',bodies:[],t:now(),lat:30.2741,lon:120.1551,station:'杭州 · 地球',count:0,event:null,
  q:'',pickName:'',coords:'',status:'正在连接',hud:'',error:'',prompt:'',copied:false,inviting:false,newTimeForwardOnly:false,adminLogin:false,
  async init(){
   try{
    const {Viewer}=await import('/viewer.js');
    viewer=new Viewer(this.$refs.stage,this.$refs.sky,this.$refs.three,this.$refs.labels,{hud:x=>this.hud=x,pick:x=>this.pick(x.id,false),focus:k=>{this.focus=k;this.draw();}});
    config=await get('/api/observe/endpoint');this.adminLogin=config.adminLoginAvailable;await this.refreshList();
   }catch(e){this.error=e.message;}
  },
  destroy(){active=false;clearTimeout(poll);stream?.close();viewer?.resize.disconnect();ticket++;},
  async refreshList(){
   try{
    const list=await get('/api/watch/runs');if(!active)return;this.runs=list.map(r=>({...r,badge:modelBadge(r.model)}));
    if(list.length){
     const current=list.find(x=>x.id===this.run);
     if(!current)await this.select(list[0].id);
     else if(fallback&&current.steps!==(snapshot?.step?.step||0))await this.loadLive(this.run);
    }else if(this.run||!snapshot){await this.select('');}
   }catch(e){this.error=e.message;}finally{if(active)poll=setTimeout(()=>this.refreshList(),2400);}
  },
  async select(id){
   stream?.close();ticket++;this.run=id;this.focus='bary';this.q='';this.event=null;this.pickName='';this.coords='';fallback=true;
   snapshot=null;rows=[];this.bodies=[];this.count=0;viewer.queryCone=null;viewer.selectedId=null;
   viewer.set('sky',rows,null,null,true,'bary');
   if(!id){this.station='地球';await this.hangzhou();return;}
   const row=this.runs.find(r=>r.id===id);
   if(row){this.station=row.stationName;this.t=row.t;this.lat=row.lat;this.lon=row.lon;}
   this.status='正在切换直播';
   if(typeof EventSource==='function'){
    stream=new EventSource('/api/watch/runs/'+id+'/stream');
    stream.addEventListener('connected',()=>{if(this.run===id){fallback=false;this.loadLive(id);}});
    stream.onerror=()=>{if(this.run===id)fallback=true;};
    stream.addEventListener('step',e=>{
     if(this.run!==id)return;const event=JSON.parse(e.data);
     if(this.event&&event.step<=this.event.step)return;this.event=event;
     if(event.type==='observation')this.loadLive(id);
     if(event.type==='final'){stream.close();this.status='本次运行已结束';}
    });
   }
   await this.loadLive(id);
  },
  async loadLive(id){const stamp=++ticket;try{
   const data=await get('/api/watch/runs/'+id);
   if(stamp!==ticket||this.run!==id)return;
   this.receive(data);if(!this.event||this.event.step<=(data.step?.step||0))this.event=data.step;
   if(data.step&&data.step.type==='observation'){viewer.fov=Math.min(125,Math.max(12,2.5*data.step.radius));viewer.pointAt(data.step.az,data.step.alt);}
  }catch(e){if(stamp===ticket&&e.status!==404)this.error=e.message;}},
  async earth(){const stamp=++ticket;try{
   const data=await get('/api/watch/earth?'+new URLSearchParams({t:this.t,lat:this.lat,lon:this.lon}));
   if(stamp===ticket&&!this.run)this.receive(data);
  }catch(e){if(stamp===ticket)this.error=e.message;}},
  async hangzhou(){this.t=now();this.lat=30.2741;this.lon=120.1551;await this.earth();},
  receive(data){
   snapshot=data;this.error='';this.t=data.t;this.lat=data.lat;this.lon=data.lon;this.bodies=data.world.bodies;
   this.station=data.world.bodies.find(x=>x.key===data.world.stationKey)?.name||'';this.count=data.stars.length;
   this.status=this.run?'直播中 · '+data.world.title:'地球自由浏览';this.q='';this.pickName='';this.coords='';
   for(const b of this.bodies)data.world.skyKeys['body:'+b.key]=b.key;
   rows=data.stars.map(s=>{
    const key=data.world.skyKeys[s.ref],body=key&&this.bodies.find(b=>b.key===key),dist=key&&data.scene.discs[key]?.distanceKm;
    return {id:s.ref,az_deg:s.az,alt_deg:s.alt,mag_g:s.mag,display_name:s.name,number:s.number,
     angular_diameter_arcsec:body&&dist?2*Math.asin(Math.min(1,body.radiusKm/dist))*180/Math.PI*3600:0};
   });
   viewer.selectedId=null;viewer.queryCone=this.run?data.step:null;this.draw();
  },
  draw(){if(snapshot)viewer.set(this.mode,rows,snapshot.world,snapshot.scene,true,this.focus);},
  zoom(f){viewer?.zoom(f);},
  matches(){const q=this.q.trim().toLowerCase();return q?rows.filter(o=>(o.display_name+' '+o.id).toLowerCase().includes(q)).slice(0,10):[];},
  pick(id,centre){const o=rows.find(o=>o.id===id);if(!o)return;const a=o.az_deg*Math.PI/180,h=o.alt_deg*Math.PI/180;
   const axes=snapshot.axes,dir=['x','y','z'].map(k=>axes.north[k]*Math.cos(h)*Math.cos(a)+axes.east[k]*Math.cos(h)*Math.sin(a)+axes.up[k]*Math.sin(h));
   const l=(Math.atan2(dir[1],dir[0])*180/Math.PI+360)%360,b=Math.asin(Math.max(-1,Math.min(1,dir[2])))*180/Math.PI;
   this.pickName=(o.number?'#'+o.number+' · ':'')+o.display_name;this.coords='ℓ '+l.toFixed(2)+'°　b '+b.toFixed(2)+'°　Az '+o.az_deg.toFixed(2)+'°　Alt '+o.alt_deg.toFixed(2)+'°';viewer.selectedId=id;
   this.q='';if(centre)viewer.pointAt(o.az_deg,o.alt_deg);else viewer.draw();},
  siteText(lat,lon){
   const east=Math.abs(lon)<=180?lon:((lon%360+540)%360)-180;
   return (lat<0?'南纬 ':'北纬 ')+degrees.format(Math.abs(lat))+'° · '+(east<0?'西经 ':'东经 ')+degrees.format(Math.abs(east))+'°';
  },
  lines(){const e=this.event;return e?[['观测目的',e.thought],['理由',e.reason],['记录',e.text]].filter(p=>p[1]):[];},
  kind(k){return ({observation:'观测',note:'笔记',conclusion:'阶段结论',final:'最终结论'})[k]||k;},
  async invite(){this.inviting=true;this.error='';try{
   const rule={timeForwardOnly:this.newTimeForwardOnly};
   const game=await get('/api/observe/games',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(rule)});
   this.prompt=observationPrompt(agentServiceBase(config),game.agentKey,rule);this.copied=false;
  }catch(e){this.error=e.message;}finally{this.inviting=false;}},
  async copy(){try{await navigator.clipboard.writeText(this.prompt);this.copied=true;}catch{this.$refs.prompt.focus();this.$refs.prompt.select();}}
 }));
});
