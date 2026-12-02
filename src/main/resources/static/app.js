window.addEventListener('pageshow',e=>{if(e.persisted)location.reload();});
document.addEventListener('alpine:init',()=>{
 let viewer=null,timer=null,requestNo=0,latestController=null,rawRows=[],rawWorld=null,rawScene=null,editOriginal={},pendingPlay=false;
 let visibleRefs={},selectionStamp=0,searchStamp=0;
 const fmt=(v,n=6)=>Number.isFinite(v)?new Intl.NumberFormat('zh-CN',{maximumSignificantDigits:n}).format(v):'—';
 const days=v=>v<2?fmt(v*24)+' 小时':fmt(v,7)+' 天';
 const distance=(km,moon)=>moon?fmt(km)+' km':fmt(km/149597870.7)+' AU';
 const labels={new:'随机开局',prompt:'Agent 观测提示词',edit:'天体与落点设置',population:'行星生成设置'};
 const keyStore='astro-observatory-session-v1';
 Alpine.data('observatory',()=>({
  tabs:[{id:'sky',label:'天球',glyph:'✧'},{id:'orbit',label:'恒星系',glyph:'◎'},{id:'galaxy',label:'银河',glyph:'⊹'}],
  mode:'sky',panel:'',keys:null,world:null,scene:null,station:null,focus:'bary',focusName:'整个恒星系',
  t:0,lat:28,lon:0,step:3600,grid:true,playing:false,position:{x:0,y:0,z:0},picked:null,hud:'',visibleCount:0,
  busy:false,ready:false,submitting:false,status:'正在连接观测服务',error:'',dialogError:'',copied:false,agentBase:location.origin,
  fixedSite:false,query:'',matches:[],searchHint:'',selected:null,selectedRef:'',filters:{area:'any',target:'any',realOnly:false,allowStationMove:true,timeForwardOnly:false},rules:null,popVersion:0,systems:0,regenConfirm:false,editKey:'',stationChoice:'',edit:{},
  ruleFields:[['minPlanets','行星数下限',1],['maxPlanets','行星数上限',1],['maxMoons','每颗最多卫星',1],['spacing','轨道间距倍数',.01],['eMax','偏心率上限',.01],['giantFraction','巨行星概率',.01],['binaryFraction','模拟双星概率',.01],['albedoMin','几何反照率下限',.01],['albedoMax','几何反照率上限',.01],['tiltMax','轴倾角上限 / °',1],['spinMinDays','自转最短 / 天',.01],['spinMaxDays','自转最长 / 天',.01]],
  editFields:[['aKm','半长轴 / km'],['e','偏心率'],['inc','轨道倾角 / °'],['node','升交点 / °'],['peri','近心点幅角 / °'],['mean','初始平近点角 / °'],['spinDays','有符号自转 / 天'],['tilt','轴倾角 / °'],['spinNode','自转轴节点 / °'],['phase','本初子午线相位 / °'],['precessionYears','轴进动 / 年（0 关闭）'],['albedo','几何反照率'],['bond','Bond 反照率'],['greenhouse','温室增温 / K'],['radiusKm','半径 / km'],['massEarth','质量 / 地球质量']],
  async init(){
   this.$watch('panel',()=>{this.dialogError='';this.copied=false;this.regenConfirm=false;});
   try{
    const {Viewer}=await import('/viewer.js');
    viewer=new Viewer(this.$refs.stage,this.$refs.sky,this.$refs.three,this.$refs.labels,{hud:t=>this.hud=t,pick:p=>{this.picked=null;const ref=this.mode==='galaxy'?'star:'+p.id:visibleRefs[p.id];if(ref)this.choose(ref,false);},focus:key=>{this.focus=key;this.changeFocus();}});
    let saved;try{saved=JSON.parse(localStorage.getItem(keyStore));}catch{}
    const blindKey=sessionStorage.getItem('astro-blind-key');
    if(sessionStorage.getItem('astro-adopt-observation')&&blindKey){
     sessionStorage.removeItem('astro-adopt-observation');
     if(saved?.keys?.agentKey!==blindKey){this.keys=await this.api('/world/adopt',{method:'POST',owner:false,data:{agentKey:blindKey}});await this.loadWorld();return;}
    }
    if(saved?.keys){this.keys=saved.keys;this.t=Number(saved.t)||0;this.lat=Number(saved.lat)||0;this.lon=Number(saved.lon)||0;
     try{await this.loadWorld(true);return;}catch(e){if(e.status!==401)throw e;}}
    await this.newWorld(true);
   }catch(e){this.error=e.message;this.status='服务连接失败';}
  },
  async api(path,{method='GET',data,owner=true,signal}={}){
   const headers={};if(data)headers['Content-Type']='application/json';if(owner&&this.keys)headers['X-Owner-Key']=this.keys.ownerKey;
   const res=await fetch('/api'+path,{method,headers,body:data?JSON.stringify(data):undefined,signal,cache:'no-store'});
   let j;try{j=await res.json();}catch{j={};}
   if(!res.ok){if(j.loginRequired){location.assign('/login');}const err=new Error(j.error||('HTTP '+res.status));err.status=res.status;throw err;}return j;
  },
  persist(){if(this.keys)try{localStorage.setItem(keyStore,JSON.stringify({keys:{ownerKey:this.keys.ownerKey,agentKey:this.keys.agentKey},t:this.t,lat:this.lat,lon:this.lon}));}catch{}},
  async newWorld(initial=false){this.submitting=true;this.dialogError='';this.stopPlay();
   try{const keys=await this.api(initial?'/worlds?preview=true':'/worlds',{method:'POST',owner:false,data:initial?{area:'any',target:'any'}:this.filters});this.keys=keys;this.t=0;this.ready=false;await this.loadWorld();this.panel='';}
   catch(e){if(initial)throw e;this.dialogError=e.message;}finally{this.submitting=false;}},
  async loadWorld(restore=false){rawWorld=await this.api('/world');this.world=rawWorld;this.agentBase=agentServiceBase(rawWorld);this.station=rawWorld.bodies.find(b=>b.key===rawWorld.stationKey);
   this.fixedSite=!rawWorld.stationRule.allowStationMove;
   if(this.fixedSite||!restore){this.lat=rawWorld.stationRule.lat;this.lon=rawWorld.stationRule.lon;}
   this.scene=null;this.selectedRef='';this.selected=null;this.matches=[];this.query='';visibleRefs={};selectionStamp++;searchStamp++;
   this.focus='bary';this.focusName='整个恒星系';this.picked=null;this.error='';rawScene=null;rawRows=[];this.mode='sky';viewer.reset();viewer.aimInitial=true;await this.refresh();this.persist();},
  async refresh(){
   if(!this.keys||!rawWorld)return;if(![this.t,this.lat,this.lon].every(Number.isFinite)){this.error='请输入有效的时刻与站点坐标';return;}
   const stamp=++requestNo;latestController?.abort();latestController=new AbortController();const signal=latestController.signal;
   this.busy=true;this.error='';this.status='读取观测数据…';
   try{let rows=null;const tasks=[this.api('/world/scene?'+new URLSearchParams({t:this.t,lat:this.lat,lon:this.lon}),{signal})];
    if(this.mode==='sky')tasks.push(this.api('/world/sky?'+new URLSearchParams({t:this.t,lat:this.lat,lon:this.lon}),{signal}));
    else if(this.mode==='galaxy')tasks.push(this.api('/explorer/galactic?'+new URLSearchParams({...this.position,t:this.t}),{signal}));
    const [sc,cat]=await Promise.all(tasks);if(stamp!==requestNo)return;
    rawScene=sc;this.scene=sc;if(cat){rows=cat.sources;rawRows=rows;this.visibleCount=rows.length;visibleRefs=cat.refs||{};}
    this.ready=true;this.status='星表已同步';this.draw();this.persist();
    const ref=this.selectedRef||(this.mode==='sky'&&rows?.length?visibleRefs[rows[0].id]:'body:'+rawWorld.stationKey);
    if(ref)await this.locate(ref,false);
   }catch(e){if(e.name==='AbortError'||stamp!==requestNo)return;this.error=e.message;this.status='观测请求失败';this.stopPlay();}
   finally{if(stamp===requestNo)this.busy=false;}
  },
  draw(){viewer?.set(this.mode,rawRows,rawWorld,rawScene,this.grid,this.focus);},
  async switchMode(mode){if(this.mode===mode)return;this.mode=mode;this.picked=null;this.ready=false;viewer.reset();await this.refresh();},
  changeFocus(){if(this.mode==='orbit'&&this.focus!=='bary'&&this.selectedRef!=='body:'+this.focus)this.choose('body:'+this.focus,false);this.focusName=rawWorld?.bodies.find(b=>b.key===this.focus)?.name||'整个恒星系';this.draw();},
  zoom(v){viewer?.zoom(v);},resetView(){viewer?.reset();},
  stepTime(dir){this.t=Number(this.t)+dir*Number(this.step);return this.refresh();},
  togglePlay(){if(this.playing)return this.stopPlay();this.playing=true;timer=setInterval(async()=>{if(this.busy||pendingPlay)return;pendingPlay=true;try{await this.stepTime(1);}finally{pendingPlay=false;}},1000);},
  stopPlay(){clearInterval(timer);timer=null;this.playing=false;},
  metric(n){return Number.isFinite(n)?Math.round(n):'—';},
  timeLabel(){const a=Math.abs(this.t);return 'T'+(this.t<0?'−':'+')+Math.floor(a/86400)+'d '+[Math.floor(a/3600)%24,Math.floor(a/60)%60,Math.floor(a)%60].map(x=>String(x).padStart(2,'0')).join(':');},
  dialogTitle(){return labels[this.panel]||'';},solids(){return this.world?.bodies.filter(b=>b.kind!=='star')||[];},
  openEdit(){this.stopPlay();this.stationChoice=this.world.stationKey;this.editKey=this.stationChoice;this.loadEdit();this.panel='edit';},
  loadEdit(){let b=rawWorld.bodies.find(b=>b.key===this.editKey);this.edit={aKm:b.orbit.aKm,e:b.orbit.e,inc:b.orbit.inc,node:b.orbit.node,peri:b.orbit.peri,mean:b.orbit.mean,spinDays:b.spin.days,tilt:b.spin.tilt,spinNode:b.spin.node,phase:b.spin.phase,precessionYears:b.spin.precessionYears,albedo:b.albedo,bond:b.bond,greenhouse:b.greenhouse,radiusKm:b.radiusKm,massEarth:b.massEarth};editOriginal={...this.edit};},
  async saveEdit(){this.submitting=true;try{const v={};for(const k of Object.keys(this.edit))if(this.edit[k]!==editOriginal[k])v[k]=this.edit[k];
   this.keys=await this.api('/world/revise',{method:'POST',data:{stationKey:this.stationChoice,bodyKey:this.editKey,values:v}});await this.loadWorld(true);this.panel='';}catch(e){this.dialogError=e.message;}finally{this.submitting=false;}},
  async openPopulation(){this.stopPlay();try{let p=await this.api('/population');this.rules=p.rules;this.popVersion=p.version;this.systems=p.systems;this.panel='population';}catch(e){this.error=e.message;}},
  async regenerate(){this.submitting=true;try{let p=await this.api('/population/regenerate',{method:'POST',data:this.rules});this.popVersion=p.version;this.systems=p.systems;this.regenConfirm=false;this.panel='';this.status='已发布行星目录 v'+p.version;}catch(e){this.dialogError=e.message;}finally{this.submitting=false;}},
  openPrompt(){this.stopPlay();this.panel='prompt';},
  promptText(){if(!this.keys)return '';return observationPrompt(this.agentBase.trim(),this.keys.agentKey,this.world?.stationRule);},
  goObserver(){
   if(this.keys)sessionStorage.setItem('astro-blind-key',this.keys.agentKey);
   const form=document.createElement('form');form.method='post';form.action='/logout';document.body.append(form);form.submit();
  },
  async searchTargets(){const q=this.query.trim(),stamp=++searchStamp;this.matches=[];this.searchHint='';
   if(!q||!this.keys)return;this.searchHint='搜索中…';
   try{const hits=await this.api('/world/targets?'+new URLSearchParams({q}));if(stamp!==searchStamp||q!==this.query.trim())return;
    this.matches=hits;this.searchHint=hits.length?'':'本局目录中没有匹配的天体。';
   }catch(e){if(stamp===searchStamp)this.searchHint=e.message;}
  },
  async choose(ref,centre){this.query='';this.matches=[];this.searchHint='';searchStamp++;this.selectedRef=ref;
   if(centre&&((this.mode==='orbit'&&!ref.startsWith('body:'))||(this.mode==='galaxy'&&!rawRows.some(r=>'star:'+r.id===ref))))await this.switchMode('sky');
   await this.locate(ref,centre);
  },
  async locate(ref,centre){const stamp=++selectionStamp;const params=new URLSearchParams({ref,t:this.t,lat:this.lat,lon:this.lon});
   try{const info=await this.api('/world/target?'+params);if(stamp!==selectionStamp)return;
    const dir=info.direction;
    const measurement=this.mode==='galaxy'?rawRows.find(r=>'star:'+r.id===ref):dir;
    const stellar=ref.startsWith('star:')||rawWorld.bodies.find(b=>'body:'+b.key===ref)?.kind==='star';
    this.selectedRef=ref;this.selected={...info,details:viewer.sourceDetails({...measurement,stellar,
     spectral_type:measurement?.spectral_type??dir.spectral_type})};
    viewer.selectedId=this.mode==='galaxy'?ref.slice(5):dir.id;
    if(centre){
     if(this.mode==='orbit'){this.focus=ref.slice(5);this.changeFocus();}
     else if(this.mode==='galaxy'){let r=rawRows.find(r=>'star:'+r.id===ref);if(r)viewer.pointAt(r.l_deg,r.b_deg);}
     else if(dir.alt_deg!=null)viewer.pointAt(dir.az_deg??viewer.az,dir.alt_deg);
    }
    viewer.draw();
   }catch(e){if(stamp===selectionStamp)this.error=e.message;}
  },
  axisPair(a,x,b,y){return a+' '+(x==null?'—':x.toFixed(2)+'°')+'   '+b+' '+(y==null?'—':y.toFixed(2)+'°');},
  factGroups(){const b=this.station,f=this.scene?.stationFacts;if(!b||!f)return [];
   const moon=b.kind==='moon',o=b.orbit;
   return [
    {title:'物理性质',rows:[['平均半径',fmt(b.radiusKm)+' km'],['质量',fmt(b.massEarth)+' M⊕'],['平均密度',fmt(f.densityGcm3,4)+' g/cm³'],['表面引力',fmt(f.gravityMs2,4)+' m/s²'],['逃逸速度',fmt(f.escapeKms,4)+' km/s'],['几何 / Bond 反照率',fmt(b.albedo,3)+' / '+fmt(b.bond,3)]]},
    {title:'轨道',rows:[['绕转中心',f.orbitCentre],['轨道半长轴',distance(o.aKm,moon)],['离心率',fmt(o.e,5)],['公转周期',days(o.periodDays)],['近心距',distance(o.aKm*(1-o.e),moon)],['远心距',distance(o.aKm*(1+o.e),moon)]]},
    {title:'自转与历法',rows:[['黄赤交角',fmt(f.obliquityDeg,5)+'°'],['自转方向',f.spinDirection],['自转周期',days(Math.abs(b.spin.days))],['平太阳日',f.meanSolarDayDays==null?f.solarDayStatus:days(f.meanSolarDayDays)],['恒星年',days(f.siderealYearDays)],['回归年',f.tropicalYearDays==null?f.seasonalStatus:days(f.tropicalYearDays)]]}
   ];},
  calendarNote(){const f=this.scene?.stationFacts;if(!f)return '';
   return '1 天为 86,400 秒，M⊕ 为地球质量。年和黄赤交角以'+f.yearCarrier+'绕'+f.yearCentre+'的轨道为准，回归年按当前春分点漂移率估算。'+(f.multipleStars?'多星系统的平太阳日采用该年轨道的平均太阳。':'');
  },
  async copyPrompt(){try{await navigator.clipboard.writeText(this.promptText());this.copied=true;}catch{const el=document.querySelector('textarea');el.focus();el.select();if(document.execCommand('copy'))this.copied=true;else this.dialogError='已选中提示词，请使用系统复制快捷键。';}}
 }));
});
