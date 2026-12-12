function spectatorSky(){
 let viewer,snapshot,rows=[],stream,poll,active=false,ticket=0,listVersion=0,rosterVersion=0,fallback=false;
 async function get(path,options={}){
  const r=await fetch(path,{cache:'no-store',...options});
  if(r.status===401)location.replace('/login');
  if(!r.ok){const err=Error((await r.json()).error||'无法读取观测');err.status=r.status;throw err;}
  return r.json();
 }
 const {now,calendar}=skyClock;
 let galaxyFrame=null,galaxyRequest=null,horizonCamera=null;
 let browseGame='',pinned=false,browseRequest=null;
 function galactic(az,alt,axes){
  const a=az*Math.PI/180,h=alt*Math.PI/180;
  const [x,y,z]=['x','y','z'].map(k=>axes.north[k]*Math.cos(h)*Math.cos(a)+axes.east[k]*Math.cos(h)*Math.sin(a)+axes.up[k]*Math.sin(h));
  return {l_deg:(Math.atan2(y,x)*180/Math.PI+360)%360,b_deg:Math.atan2(z,Math.hypot(x,y))*180/Math.PI};
 }
 const degrees=new Intl.NumberFormat('zh-CN',{maximumFractionDigits:3});
 return {
  ...skySiteControls(),
  galaxyObserver:'station',stationPosition:null,galaxyDraft:{x:0,y:0,z:0},galaxyPosition:{x:0,y:0,z:0},galaxyCount:0,galaxyStatus:'',galaxyError:'',
  runs:[],run:'',mode:'sky',focus:'bary',bodies:[],profile:null,t:now(),lat:30.2741,lon:120.1551,station:'',count:0,event:null,
  q:'',pickName:'',hudReadings:[],hudExtras:[],hudNote:'',moving:false,initializing:true,status:'正在连接',hud:'',error:'',
  games:[],gameId:'',matchRoom:null,matchEvents:[],matchCursor:0,gameRule:null,dialog:'',canClose:false,busy:false,
  ...matchRuleForm(),...matchInvitation(),
  async enter(renderer,view){
   viewer=renderer;active=true;this.initializing=true;
   try{
    const cached=snapshot && view && view.gameId===this.gameId;
    if(cached){
     if(this.run)this.listen(this.run);
     await this.restoreView(view);
    }
    await this.refreshList(view?.gameId||sessionStorage.getItem('astro-watch-game'));
    if(active && view && !cached)await this.restoreView({...view,gameId:view.gameId??this.gameId});
   }catch(e){if(active)this.error=e.message;}finally{this.initializing=false;}
  },
  pause(){
   if(this.mode==='galaxy'&&horizonCamera){
    viewer.fov=horizonCamera.fov;viewer.pointAt(horizonCamera.az,horizonCamera.alt);
   }
   this.cancelGalaxy();this.clearInvitation();active=false;listVersion++;rosterVersion++;ticket++;clearTimeout(poll);
   this.stopBrowsing();stream?.close();stream=null;this.dialog='';
  },
  gameLabel(g){return g.systemName+' · '+(g.pvpStage?'经营 PvP · '+matchStage(g.pvpStage):g.gameMode==='management'?'天文台经营':'经典')+(g.observationMode==='image'?' · FITS':'')+' · '+g.id.slice(0,8)+' · '+g.activeRuns+' 位 Agent';},
  async refreshList(preferred){
   clearTimeout(poll);const v=++listVersion;
   try{
    const games=await get('/api/watch/games');if(!active||v!==listVersion)return;this.games=games;
    const wanted=preferred||this.gameId;
    const id=(games.find(g=>g.id===wanted)||games[0])?.id||'';
    if(id!==this.gameId)await this.switchGame(id);
    else if(id)await this.refreshRoster(id);
    else if(!snapshot)await this.select('');
   }catch(e){if(v===listVersion)this.error=e.message;}finally{if(active&&v===listVersion)poll=setTimeout(()=>this.refreshList(),2400);}
  },
  async switchGame(id){
   this.stopBrowsing();
   this.gameId=id;this.gameRule=null;this.matchRoom=null;this.matchEvents=[];this.matchCursor=0;sessionStorage.setItem('astro-watch-game',id);rosterVersion++;ticket++;stream?.close();stream=null;
   this.runs=[];this.run='';this.event=null;this.canClose=false;this.clearInvitation();
   this.dialog='';this.error='';snapshot=null;rows=[];this.station='';this.bodies=[];this.profile=null;this.count=0;this.pickName='';
   browseGame='';pinned=false;this.moving=false;
   viewer.queryCone=null;viewer.selectedId=null;if(this.mode==='galaxy')this.refreshGalaxy();else viewer.set('sky',rows,null,null,true,'bary');
   if(!id){await this.select('');return;}
   try{await this.refreshRoster(id);}catch(e){if(id===this.gameId)this.error=e.message;}
  },
  async refreshRoster(id){
   const v=++rosterVersion,r=await get('/api/watch/games/'+id+'/runs');
   if(!active||v!==rosterVersion||id!==this.gameId)return;
   this.canClose=r.canClose;
   if(this.games.find(game=>game.id===id)?.pvpStage){
    const m=await get('/api/watch/games/'+id+'/pvp?afterId='+this.matchCursor);
    if(!active||v!==rosterVersion||id!==this.gameId)return;
    this.matchRoom=m.stage?m:null;this.matchCursor=m.nextId??0;
    this.matchEvents=[...this.matchEvents,...(m.events||[])].slice(-40);
   }
   const numbers=new Map(this.matchRoom?.players.map(p=>[p.id,p.playerNumber]));
   this.runs=r.runs.map(agent=>({...agent,badge:modelBadge(agent.model,agent.modelFamily),playerNumber:numbers.get(agent.id)}));
   const current=this.runs.find(agent=>agent.id===this.run);
   if(this.moving||pinned)return;
   if(!this.runs.length){if(this.run||!snapshot)await this.select('');}
   else if(!current)await this.select(this.runs[0].id);
   else if(fallback&&current.steps!==(snapshot?.step?.step||0))await this.loadLive(this.run);
  },
  async startCompetition(){
   const id=this.gameId;this.busy=true;
   try{await get('/api/watch/games/'+id+'/start',{method:'POST'});if(id===this.gameId)await this.refreshRoster(id);}
   catch(e){this.error=e.message;}finally{this.busy=false;}
  },
  async select(id){
   this.stopBrowsing();
   stream?.close();stream=null;ticket++;this.run=id;this.focus='bary';this.q='';this.event=null;this.pickName='';fallback=true;
   browseGame='';pinned=false;this.moving=false;
   snapshot=null;rows=[];this.bodies=[];this.profile=null;this.station='';this.count=0;viewer.queryCone=null;viewer.selectedId=null;
   if(this.mode==='galaxy')this.refreshGalaxy();else viewer.set('sky',rows,null,null,true,'bary');
   if(!id){
    if(this.gameId)await this.browse(null,this.gameId,0,null,null);
    else await this.hangzhou();
    return;
   }
   const row=this.runs.find(r=>r.id===id);
   if(row){this.station=row.stationName;this.t=row.t;this.lat=row.lat;this.lon=row.lon;}
   this.status='正在切换直播';
   this.listen(id);
   await this.loadLive(id);
  },
  listen(id){
   if(typeof EventSource==='function'){
    stream=new EventSource('/api/watch/runs/'+id+'/stream');
    stream.addEventListener('connected',()=>{if(active && this.run===id){fallback=false;this.loadLive(id);}});
    stream.onerror=()=>{if(this.run===id)fallback=true;};
    stream.addEventListener('step',e=>{
     if(!active||this.run!==id||this.moving)return;const event=JSON.parse(e.data);
     if(this.event&&event.step<=this.event.step)return;this.event=event;
     if(event.type==='observation')this.loadLive(id);
     if(event.type==='final'||event.type==='game_end'){stream.close();this.status='本次运行已结束';}
    });
   }
  },
  async loadLive(id){if(this.moving)return;const stamp=++ticket;try{
   const data=await get('/api/watch/runs/'+id);
   if(stamp!==ticket||this.run!==id)return;
   const newStep=data.step?.step!==snapshot?.step?.step;
   this.receive(data);if(!this.event||this.event.step<=(data.step?.step||0))this.event=data.step;
   if(this.mode==='sky'&&newStep&&data.step?.type==='observation'){viewer.fov=data.step.fieldWidthDeg!=null?viewer.observationCamera(data.step).fov:Math.min(125,Math.max(12,2.5*data.step.radius));viewer.pointAt(data.step.az,data.step.alt);}
  }catch(e){if(stamp===ticket&&e.status!==404)this.error=e.message;}},
  stopBrowsing(){
   this.stopClock();
   browseRequest?.controller.abort();browseRequest=null;
  },
  get clockMode(){return this.run?'live':'browse';},
  get showSiteFields(){return this.mode!=='galaxy'||this.galaxyObserver==='station';},
  get requireSiteFields(){return this.showSiteFields;},
  get siteLocked(){return !!this.run;},
  get clockReady(){return !!this.profile&&!this.moving;},
  get countLabel(){return this.mode==='galaxy'?this.galaxyCount+(this.galaxyObserver==='station'?' 个可见源':' 颗恒星'):this.count+' 个可见源';},
  get hudName(){return this.mode==='orbit'?'':this.pickName;},
  get stationLabel(){return this.station||'载入中';},
  clockPending(){return !!browseRequest;},
  refreshSkyTime(t,clockTick,earth=false){
   const place=clockTick&&browseRequest?browseRequest:{body:snapshot?.world.stationKey||'earth',game:browseGame,
    lat:clockTick?snapshot.lat:this.lat,lon:clockTick?snapshot.lon:this.lon};
   return this.browse(earth?'earth':place.body,earth?'':place.game,t,place.lat,place.lon);
  },
  viewContext(){
   if(!snapshot||this.moving)return;
   const rule=snapshot.world.stationRule;
   const hiddenStart=browseGame && !rule.revealStartCoordinates && snapshot.lat===rule.lat && snapshot.lon===rule.lon;
   const site=this.run?{startLat:rule.revealStartCoordinates?rule.lat:null,startLon:rule.revealStartCoordinates?rule.lon:null}:
    {browseGame,pinned,body:snapshot.world.stationKey,t:snapshot.t,lat:hiddenStart?null:snapshot.lat,lon:hiddenStart?null:snapshot.lon,sync:this.syncTime};
   const orbit=this.mode==='orbit'&&viewer.renderer?{zoom:viewer.camera.zoom,position:viewer.camera.position.toArray()}:null;
   return {...site,run:this.run,gameId:this.gameId,stepSeconds:this.stepSeconds,orbit,
    ...(this.mode==='galaxy'?horizonCamera:{az:viewer.az,alt:viewer.alt,fov:viewer.fov}),
    mode:this.mode,focus:this.focus};
  },
  async restoreView(view){
   if((view.gameId||'')!==this.gameId)return;
   if(view.run){
    if(view.run!==this.run&&this.runs.some(r=>r.id===view.run))await this.select(view.run);
    if(view.run!==this.run)return;
   }else{
    if((view.browseGame&&view.browseGame!==this.gameId)||(this.run&&!view.pinned))return;
    const same=snapshot && browseGame===view.browseGame && snapshot.world.stationKey===view.body && snapshot.t===view.t
     && (snapshot.lat===view.lat && snapshot.lon===view.lon || view.lat==null && view.lon==null && snapshot.lat===snapshot.world.stationRule.lat && snapshot.lon===snapshot.world.stationRule.lon);
    if(!same){
     this.lat=view.lat;this.lon=view.lon;
     await this.browse(view.body,view.browseGame,view.t,view.lat,view.lon,true);
    }
    if(this.run||!snapshot||(view.gameId||'')!==this.gameId)return;
    pinned=!!view.pinned;
    if(view.sync)this.setClockSync(true);
   }
   this.stepSeconds=view.stepSeconds||3600;this.pickName='';viewer.selectedId=null;viewer.queryCone=this.run?snapshot?.step:null;
   this.mode=view.mode==='orbit'?'orbit':'sky';this.focus=this.bodies.some(b=>b.key===view.focus)?view.focus:'bary';
   viewer.fov=view.fov;viewer.pointAt(view.az,view.alt);this.draw();
   if(view.mode==='galaxy')await this.switchMode('galaxy');
   if(this.mode==='orbit' && viewer.renderer && view.orbit){
    viewer.camera.zoom=view.orbit.zoom;viewer.camera.position.fromArray(view.orbit.position);viewer.draw();
   }
  },
  async moveToFocus(){
   if(!snapshot||this.focus==='bary'||this.moving)return;
   const time=this.run?this.t:this.dateSeconds();
   if(!this.run&&!document.getElementById('sky-site-form').reportValidity())return;
   await this.browse(this.focus,this.run?this.gameId:browseGame,time,this.lat,this.lon,true);
  },
  async browse(body,game,time,lat,lon,move=false){
   const stamp=++ticket;this.moving=move;
   browseRequest?.controller.abort();
   const controller=new AbortController();browseRequest={body,game,lat,lon,controller};
   try{
    const params=new URLSearchParams({t:time});if(game)params.set('gameId',game);
    if(body!=null)params.set('body',body);
    if(lat!=null)params.set('lat',lat);if(lon!=null)params.set('lon',lon);
    const data=await get('/api/watch/sky?'+params,{signal:controller.signal});
    if(stamp!==ticket||controller.signal.aborted)return;
    if(!move&&!this.run&&game===browseGame&&snapshot?.world.stationKey===body)data.world=snapshot.world;
    if(move){
     stream?.close();stream=null;this.run='';this.event=null;pinned=true;
     this.mode='sky';this.date=calendar(time);viewer.selectedId=null;
    }
    browseGame=game;
    if(lat==null||lon==null){this.lat=data.lat;this.lon=data.lon;this.date=calendar(data.t);}
    this.receive(data);
    if(this.focus!=='bary'&&!this.bodies.some(b=>b.key===this.focus)){this.focus='bary';this.draw();}
   }catch(e){if(stamp===ticket&&!controller.signal.aborted){this.error=e.message;if(move&&this.run)fallback=true;}}
   finally{if(browseRequest?.controller===controller)browseRequest=null;if(stamp===ticket)this.moving=false;}
  },
  receive(data){
   if(data.gameRule)this.gameRule=data.gameRule;
   const query=snapshot?.world===data.world?this.q:'';
   const previous=!this.run&&snapshot?.world.stationKey===data.world.stationKey?viewer.selectedId:null;
   snapshot=data;this.stationPosition=data.position_pc;this.error='';this.t=data.t;this.bodies=data.world.bodies;
   if(this.run){this.lat=data.lat;this.lon=data.lon;this.date=calendar(data.t);}
   const body=data.world.bodies.find(b=>b.key===data.world.stationKey);
   this.profile=describeStation(body,data.scene,data.world);
   this.station=body?.name||'';this.count=data.stars.length;
   this.status=this.run?'直播中 · '+data.world.title:this.station+'自由浏览 · '+calendar(data.t).replace('T',' ')+' UTC+8';
   for(const b of this.bodies)data.world.skyKeys['body:'+b.key]=b.key;
   rows=data.stars.map(s=>{
    const key=data.world.skyKeys[s.ref],disc=data.scene.discs[key];
    return {id:s.ref,az_deg:s.az,alt_deg:s.alt,mag_g:s.mag,display_name:s.name,searchTerms:data.searchTerms?.[s.ref],starLabel:s.starLabel,number:s.number,...s.details,
     angular_diameter_arcsec:s.details?.angular_diameter_arcsec??disc?.angularDiameterArcsec??null};
   });
   if(this.mode==='galaxy'){this.refreshGalaxy();return;}
   this.q='';this.pickName='';viewer.selectedId=null;viewer.queryCone=this.run?data.step:null;this.draw();
   if(previous)this.pick(previous,false);
   this.q=query;
  },
  switchMode(mode){
   if(this.mode===mode)return;
   const camera={az:viewer.az,alt:viewer.alt,fov:viewer.fov};
   const selected=viewer.selectedId;
   this.q='';this.pickName='';viewer.selectedId=null;
   if(mode==='galaxy'){
    horizonCamera=camera;this.mode=mode;viewer.queryCone=null;this.galaxyObserver='station';
    if(snapshot?.axes){
     const aim=galactic(camera.az,camera.alt,snapshot.axes);
     viewer.pointAt(aim.l_deg,aim.b_deg);
    }
    viewer.selectedId=selected;
    return this.refreshGalaxy();
   }
   if(this.mode==='galaxy'){
    this.cancelGalaxy();
    if(horizonCamera){viewer.fov=horizonCamera.fov;viewer.pointAt(horizonCamera.az,horizonCamera.alt);}
   }
   this.mode=mode;viewer.queryCone=this.run?snapshot?.step:null;this.draw();
   if(mode==='sky'&&selected)this.pick(selected,false);
  },
  draw(){
   if(this.mode==='galaxy')viewer.set('galaxy',galaxyFrame?.sources||[],null,null,true,'bary');
   else if(snapshot)viewer.set(this.mode,rows,snapshot.world,snapshot.scene,true,this.focus);
  },
  setGalaxyObserver(observer){
   this.galaxyObserver=observer;this.cancelGalaxy();galaxyFrame=null;
   this.pickName='';this.galaxyError='';this.galaxyCount=0;viewer.selectedId=null;this.draw();
   return this.refreshGalaxy();
  },
  applyGalaxyPosition(){
   const {x,y,z}=this.galaxyDraft;
   if(![x,y,z].every(Number.isFinite)||Math.hypot(x,y,z)>10){
    this.galaxyError='观测位置的日心距离须在 10 pc 以内。';return;
   }
   this.galaxyPosition={x,y,z};this.galaxyError='';return this.refreshGalaxy();
  },
  cancelGalaxy(){galaxyRequest?.controller.abort();galaxyRequest=null;},
  async refreshGalaxy(){
   if(!active||this.mode!=='galaxy')return;
   if(this.galaxyObserver==='station'){
    this.cancelGalaxy();
    const sources=rows.map(({az_deg,alt_deg,...o})=>({...o,...galactic(az_deg,alt_deg,snapshot.axes)}));
    galaxyFrame={sources};this.galaxyCount=sources.length;this.galaxyError='';
    this.galaxyStatus=snapshot?this.station+'观测站 · 银道坐标':'正在读取观测站…';
    this.pickName='';const selected=viewer.selectedId;viewer.selectedId=null;this.draw();
    if(selected)this.pick(selected,false);
    return;
   }
   const params=new URLSearchParams({...this.galaxyPosition,t:this.t}).toString();
   if(galaxyRequest?.params===params)return;
   this.cancelGalaxy();
   if(galaxyFrame?.params===params){this.galaxyStatus='日心银道坐标';this.draw();return;}
   const request={params,controller:new AbortController()};galaxyRequest=request;
   this.galaxyStatus='正在读取银道星表…';
   try{
    const data=await get('/api/watch/galactic?'+params,{signal:request.controller.signal});
    if(galaxyRequest!==request)return;
    const selected=viewer.selectedId;
    galaxyFrame={params,sources:data.sources};this.galaxyCount=data.sources.length;
    this.galaxyError='';this.galaxyStatus='日心银道坐标';this.pickName='';viewer.selectedId=null;
    this.draw();if(selected)this.pickGalaxy(selected,false);
   }catch(e){if(galaxyRequest===request){this.galaxyError=e.message;this.galaxyStatus='银道星表读取失败';}}
   finally{if(galaxyRequest===request)galaxyRequest=null;}
  },
  async pickGalaxy(id,centre){
   const frame=galaxyFrame,o=frame?.sources.find(row=>row.id===id);
   if(!o)return;
   this.pickName=o.display_name;this.hudNote=o.designation===o.display_name?'':o.designation;
   this.hudReadings=viewer.observationReadings(o);this.hudExtras=[];this.q='';viewer.selectedId=id;
   if(centre)viewer.pointAt(o.l_deg,o.b_deg);else viewer.draw();
   try{
    const info=await get('/api/watch/galactic/target?'+frame.params+'&id='+encodeURIComponent(id));
    if(active&&this.mode==='galaxy'&&galaxyFrame===frame&&viewer.selectedId===id)this.hudExtras=viewer.astrometryReadings(info);
   }catch(e){if(active&&this.mode==='galaxy'&&galaxyFrame===frame&&viewer.selectedId===id)this.hudNote=e.message;}
  },
  zoom(f){viewer?.zoom(f);},
  matches(){
   const norm=s=>s.normalize('NFKD').replace(/[\p{M}\s·._:-]+/gu,'').toLowerCase();
   const q=norm(this.q),catalog=this.mode==='galaxy'?galaxyFrame?.sources||[]:rows;
   return q?catalog.filter(o=>(o.searchTerms?.includes(q)||norm([o.display_name,o.designation,o.id].join('|')).includes(q))).slice(0,10):[];
  },
  async pick(id,centre){
   const survey=this.mode==='galaxy';
   if(survey&&this.galaxyObserver==='free')return this.pickGalaxy(id,centre);
   const o=rows.find(o=>o.id===id);if(!o)return;
   const {l_deg:l,b_deg:b}=galactic(o.az_deg,o.alt_deg,snapshot.axes);
   const extra=survey?[]:viewer.galacticReadings(l,b);
   this.pickName=(o.number?'#'+o.number+' · ':'')+o.display_name;viewer.selectedId=id;
   this.hudReadings=viewer.observationReadings(survey?{...o,l_deg:l,b_deg:b}:o);this.hudExtras=extra;this.hudNote='';this.q='';
   if(centre)viewer.pointAt(survey?l:o.az_deg,survey?b:o.alt_deg);else viewer.draw();
   const mode=this.mode;
   const frame=snapshot,game=this.run?this.gameId:browseGame;
   const params=new URLSearchParams({ref:id,body:frame.world.stationKey,t:frame.t,lat:frame.lat,lon:frame.lon});
   if(game)params.set('gameId',game);
   try{
    const data=await get('/api/watch/target?'+params);
    if(active&&this.mode===mode&&(!survey||this.galaxyObserver==='station')&&snapshot===frame&&viewer.selectedId===id){
     const supplement=o.radial_velocity_kms==null&&Number.isFinite(data.radial_velocity_kms)?'模型视向速度':null;
     this.hudExtras=[...extra,...viewer.astrometryReadings(data,supplement)];
    }
   }catch(e){if(active&&this.mode===mode&&(!survey||this.galaxyObserver==='station')&&snapshot===frame&&viewer.selectedId===id)this.hudNote=e.message;}
  },
  siteText(lat,lon){
   const east=Math.abs(lon)<=180?lon:((lon%360+540)%360)-180;
   return (lat<0?'南纬 ':'北纬 ')+degrees.format(Math.abs(lat))+'° · '+(east<0?'西经 ':'东经 ')+degrees.format(Math.abs(east))+'°';
  },
  get gameRuleRows(){
   const r=this.gameRule;if(!r)return [];
   return [
    ['模式',r.management?.pvp?'天文台经营 · PvP':r.management?'天文台经营模式':'经典模式'],
    ...(r.classicFieldWidthDeg?[['固定视场',r.classicFieldWidthDeg+'° × '+r.classicFieldWidthDeg+'°']]:[]),
    ...(r.management?[['经费规则',r.management.fundingMode==='unlimited'?'无限经费，按累计支出计分':'有限经费，初始 '+r.management.budget],['建站费',r.management.buildCost],['便携镜口径',r.management.surveyApertureMm+' mm'],
       ...(r.management.surveyFieldWidthDeg?[['便携镜视场',r.management.surveyFieldWidthDeg+'° × '+r.management.surveyFieldWidthDeg+'°']]:[]),
       ['勘测上限',r.management.surveyMaxSeconds+' 秒'],
       ...r.management.telescopes.map(t=>[t.name+'视场',formatInstrumentField(t)])]:[]),
    ['大气视宁度',r.seeing?'中位数 '+r.seeing.medianArcsec+'″ · 相关长度 '+r.seeing.correlationDeg+'° · 对数标准差 '+r.seeing.logScatter:'关闭'],
    ...(r.seeing?[['大气保留判定',r.seeing.thermal
      ? '五种气体热逃逸 · 外逸层温度为参考表温的 '+r.seeing.thermal.temperatureFactor+' 倍 · 通量占比上限 '+r.seeing.thermal.maxEscapeFluxPpm+' ppm'
      : '逃逸速度阈值 '+r.seeing.escapeThresholdKms+' km/s']]:[]),
    ['定位误差',r.astrometricNoise?r.astrometrySigmaArcsec+' 角秒（参考每轴）':'关闭'],
    ['开局限定范围',formatLandingScope(r.landingScope)||'未记录'],
    ['向 Agent 告知范围',r.revealLandingScope?'是':'否'],
    ['起始经纬度',r.revealStartCoordinates?'公开':'隐藏'],
    ['观测站移动',{fixed:'禁止移动',surface:'按地表距离移动',coordinates:'任意经纬度'}[r.movementMode]],
    ['联网搜索',r.allowWebSearch?'允许':'禁止'],
    ['观测时间',r.timeForwardOnly?'只可持平或前进':'可前进或回退'],
    ['白天观测',r.allowDaylightObservation?'允许':r.daylightThreshold==null?'所有母恒星落下或全食时可观测':'当地总照度低于 1 AU 太阳正照的 '+(r.daylightThreshold*100).toLocaleString('zh-CN',{maximumSignificantDigits:5})+'% 时可观测'],
    ['随机测光误差',r.photometricNoise?'开启':'关闭'],
    ['参考通量标准差',r.fluxNoisePercent+'%（2 等源，60 秒）']
   ];
  },
  lines(){const e=this.event;return e?[['经营记录',formatBusinessCharge(e.charge)],['台址视宁度',formatSeeing(e.seeingArcsec)],['观测波段',e.band],['曝光时间',e.exposureSeconds!=null && e.exposureSeconds+' 秒'],['地表移动',e.move&&('方位角 '+e.move.bearingDeg+'° · '+e.move.distanceKm+' km')],['观测目的',e.thought],['理由',e.reason],['记录',e.text]].filter(p=>p[1]):[];},
  kind(k){return ({observation:'观测',note:'笔记',conclusion:'阶段结论',final:'最终结论',game_end:'对局结束',build_site:'设立台址',equip:'更换设备'})[k]||k;},
  async openGame(){
   if(!this.landingValid())return;
   this.busy=true;this.error='';
   try{
    const settings={...this.filters};
    if(settings.gameMode!=='management')delete settings.management;
    else{
     for(const control of this.matchRules)if(control.classicOnly)delete settings[control.field.key];
     if(settings.management.fundingMode==='unlimited')settings.management={...settings.management,budget:undefined};
    }
    const game=await get('/api/watch/games',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(settings)});
    this.dialog='';await this.selectOpenedGame(game);
   }catch(e){if(e.message.includes('行星目录已更新'))this.landingRangeChanged();this.error=e.message;}finally{this.busy=false;}
  },
  async selectOpenedGame(game){
   clearTimeout(poll);listVersion++;
   await this.switchGame(game.gameId);await this.refreshList();
  },
  async endGame(){
   const id=this.gameId;if(!id||!this.canClose)return;this.busy=true;this.error='';
   try{
    await get('/api/watch/games/'+id+'/close',{method:'POST'});
    this.dialog='';await this.refreshList();
   }catch(e){this.error=e.message;if(id===this.gameId && e.status===403)this.canClose=false;}finally{this.busy=false;}
  }
 };
}
