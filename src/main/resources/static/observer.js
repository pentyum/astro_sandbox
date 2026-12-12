function observerSky(){
 let viewer,raw=[],statusTimer,alive=false,previewRequest,previewSite,watchView,followTimer,observedStep=0,visit=0;
 const registrationKey='astro-pending-registration';
 const newKey=()=>crypto.randomUUID?.()||Array.from(crypto.getRandomValues(new Uint8Array(16)),v=>v.toString(16).padStart(2,'0')).join('');
 async function stepKey(scope,serial){
  const id=newKey();
  if(!crypto.subtle)return id; // HTTP test pages may have no secure context.
  const digest=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(serial));
  const fingerprint=Array.from(new Uint8Array(digest)).join('.');
  const prior=JSON.parse(sessionStorage.getItem(scope)||'null');
  if(prior?.fingerprint===fingerprint)return prior.id;
  sessionStorage.setItem(scope,JSON.stringify({fingerprint,id}));
  return id;
 }
 const savedRun='astro-account-agent-run-v2';
 const observationLabel=capture=>capture.round==null?'第 '+capture.step+' 步观测':'第 '+capture.round+' 轮观测（第 '+capture.step+' 步）';
 const numberedRows=sources=>sources.map(s=>({...s,id:String(s.number)}));
 return {
  ...skySiteControls(),
  key:'',gameInput:'',runId:'',replayUrl:'/archives',agentName:'网页观测者',harness:'原星观测台 Web',model:'人工观测',entry:'',band:'G',exposureSeconds:60,totalExposureSeconds:0,elapsedObservationSeconds:null,seeingArcsec:null,limitingMag:null,t:0,lat:0,lon:0,az:0,alt:0,radius:180,movementMode:'coordinates',bearing:null,distance:null,allowDaylightObservation:true,daylightThreshold:null,allowWebSearch:true,landingScope:null,timeForwardOnly:false,lastTime:0,busy:false,rows:[],query:'',selected:null,
  imageMode:false,imageFrame:null,management:null,classicFieldWidthDeg:null,operations:null,matchState:null,matchFeed:[],matchCursor:0,matchPending:null,
  matchOrder:'broadcast',matchTarget:'',matchSite:'',matchLease:'',matchBooking:'',matchText:'',matchPrice:null,matchPriority:null,matchExpires:null,matchStart:null,matchSeconds:null,
  matchPointing:false,matchBand:'G',matchWake:null,matchWakeMail:false,matchWakeBroadcast:false,matchWakeRent:true,operatingSite:'',telescopeChoice:'',buildSurveyStep:null,
  thought:'',reason:'',statement:'',entryType:'conclusion',finished:false,hud:'',error:'',status:'正在读取星空',
  ready:false,joinDialog:false,joinError:'',following:'',previewBody:'earth',previewGame:'',previewError:'',pickedAt:'',
  async enter(renderer,view){
   const version=++visit;
   viewer=renderer;alive=true;watchView=view;observedStep=0;previewSite=null;this.ready=true;
   this.seeingArcsec=null;this.following=view?.run||'';this.error='';this.selected=null;
   this.rows=[];raw=[];this.query='';this.runId='';this.finished=false;this.matchState=null;this.imageFrame=null;this.imageMode=false;this.management=null;this.classicFieldWidthDeg=null;this.joinDialog=false;
   this.previewGame=view?.browseGame||'';this.previewBody=view?.body||'earth';this.stepSeconds=view?.stepSeconds||3600;
   viewer.queryCone=null;viewer.selectedId=null;
   try{
    if(view){
     if(this.following){
      this.lat=view.startLat??null;this.lon=view.startLon??null;this.date=skyClock.calendar(0);this.t=0;
      this.status='等待 Agent 首次观测';await this.followObservation(true);
     }else{
      this.lat=view.lat;this.lon=view.lon;this.date=skyClock.calendar(view.t);
      await this.loadPreview(view.t,this.lat,this.lon);
      if(alive&&visit===version&&view.sync)this.setClockSync(true);
     }
     if(alive&&visit===version&&!raw.length)viewer.set('sky',[],null,null,true,'bary');
     return;
    }
    viewer.set('sky',[],null,null,true,'bary');
    const previous=JSON.parse(sessionStorage.getItem(savedRun)||'null');
    if(previous?.runId && previous?.keyId){
     const who=await (await fetch('/api/account/session')).json();
     if(who.id===previous.userId){
      const keyReply=await fetch('/api/account/keys/'+encodeURIComponent(previous.keyId)+'/secret',{method:'POST'});
      if(keyReply.ok){
       this.key=(await keyReply.json()).apiKey;this.runId=previous.runId;
       const st=await this.call('/run');this.replayUrl=st.replayUrl;this.finished=st.status==='finished';
       this.agentName=st.name;this.harness=st.harness;this.model=st.model;this.applyRule(st.stationRule);this.showCost(st);this.date=skyClock.calendar(this.t);
       if(this.management?.pvp)await this.refreshMatch();
       this.scheduleStatus();this.status='已恢复 '+st.name+' · '+st.steps+' 步';
       if(st.steps){try{this.show(await this.call(this.imageMode?'/observation':'/catalog'));}catch(e){if(e.status!==422)throw e;}}
       if(this.management)this.chooseInstrument();
      }
     }
    }
   }catch(e){this.error=e.message;}
   this.ready=!!viewer;
   if(viewer&&!this.runId&&alive)await this.hangzhou();
  },
  async loadPreview(time,lat,lon,clockTick=false,body=this.previewBody,game=this.previewGame){
   if(this.runId||this.following||!alive)return;
   previewRequest?.controller.abort();
   const request={controller:new AbortController(),lat,lon,body,game};previewRequest=request;
   const params=new URLSearchParams({t:time,band:this.band});
   if(lat!=null)params.set('lat',lat);
   if(lon!=null)params.set('lon',lon);
   try{
    const visiting=!!game||body!=='earth';
    if(visiting){params.set('body',body);if(game)params.set('gameId',game);}
    const endpoint=visiting?'/api/watch/preview':'/api/observe/earth';
    const r=await fetch(endpoint+'?'+params,{credentials:visiting?'same-origin':'omit',cache:'no-store',signal:request.controller.signal});
    const data=await r.json();if(!r.ok)throw Error(data.error||'无法读取观测星空');
    if(previewRequest!==request||this.runId||!alive)return;
    previewSite={lat:data.lat,lon:data.lon,t:data.t,body,game};
    this.previewBody=body;this.previewGame=game;
    this.t=data.t;
    if(!clockTick)this.selected=null;
    viewer.selectedId=null;raw=numberedRows(data.stars);
    viewer.set('sky',raw,null,null,true,'bary');
    this.previewError='';this.status=this.stationLabel+' · '+skyClock.calendar(data.t).replace('T',' ')+' UTC+8';
   }catch(e){if(previewRequest===request&&!request.controller.signal.aborted)this.previewError=e.message;}
   finally{if(previewRequest===request)previewRequest=null;}
  },
  get clockMode(){return this.following||this.finished?'live':this.runId?'agent':'browse';},
  get siteLocked(){return !!this.operatingSite||this.clockMode==='live'||(!!this.runId&&this.movementMode!=='coordinates');},
  get showSiteFields(){return !this.siteLocked || Number.isFinite(this.lat)&&Number.isFinite(this.lon);},
  get requireSiteFields(){return this.clockMode==='browse' && (!this.previewGame || Number.isFinite(this.lat) || Number.isFinite(this.lon));},
  get clockReady(){return this.ready&&this.clockMode==='browse';},
  get stationLabel(){return this.runId||this.following||this.previewGame||this.previewBody!=='earth'?'未知天体':'地球';},
  imageRequest(){
   const j=this.imageFrame;
   if(!j)return null;
   const step=j.step,sha256=j.image.sha256;
   if(this.following)return {url:'/api/watch/runs/'+this.following+'/images/'+step,step,sha256};
   return {url:new URL('image?step='+step,observationGuideUrl()),step,sha256,
    headers:{Authorization:'Bearer '+this.key,'X-Astro-Run':this.runId}};
  },
  get countLabel(){return this.imageMode?'FITS · 2048 × 2048':this.runId||this.following?this.rows.length+' 个可见源':'';},
  get hudName(){return this.selected?'#'+this.selected.number:'';},
  get hudReadings(){return this.selected&&viewer?viewer.observationReadings(this.selected):[];},
  get hudExtras(){return [];},
  get hudNote(){return !this.following&&!this.runId&&this.syncTime?this.pickedAt:'';},
  clockPending(){return !!previewRequest;},
  refreshSkyTime(t,clockTick,earth=false){
   const site=clockTick?(previewRequest||previewSite||this):this;
   return this.loadPreview(t,site.lat,site.lon,clockTick,earth?'earth':(site.body??this.previewBody),earth?'':(site.game??this.previewGame));
  },
  stopPreview(){
   this.stopClock();previewRequest?.controller.abort();previewRequest=null;this.previewError='';
  },
  async followObservation(keepCamera=false){
   const id=this.following,version=visit;
   try{
    const r=await fetch('/api/watch/runs/'+id+'/observation?after='+observedStep,{cache:'no-store'});
    if(!alive||version!==visit||this.following!==id)return;
    if(r.status===404){this.status='该 Agent 的直播已结束';return;}
    if(r.status===401||r.status===403){location.replace('/observe');return;}
    if(!r.ok)throw Error('无法读取当前观测');
    const data=await r.json();if(!alive||version!==visit||this.following!==id)return;
    if(data.observation){
     observedStep=data.step;this.show(data.observation,keepCamera);
     this.status=observationLabel(data.observation);
    }
    this.error='';
   }catch(e){if(alive&&version===visit&&this.following===id)this.error=e.message;}
   if(alive&&version===visit&&this.following===id)followTimer=setTimeout(()=>this.followObservation(),2400);
  },
  viewContext(){
   if(!watchView && (!previewSite||this.runId))return;
   const view={...watchView,stepSeconds:this.stepSeconds,az:viewer.az,alt:viewer.alt,fov:viewer.fov};
   if(!watchView)view.pinned=true;
   if(!view.run&&!this.runId&&previewSite)Object.assign(view,{t:previewSite.t,lat:previewSite.lat,lon:previewSite.lon,body:previewSite.body,browseGame:previewSite.game,sync:this.syncTime});
   return view;
  },
  async call(path,body,token=this.key,retry){
   const guide=observationGuideUrl();
   const headers={Authorization:'Bearer '+token,'X-Astro-Guide-URL':guide,'X-Astro-Run':this.runId,'X-Astro-Game':this.gameInput};if(body)headers['Content-Type']='application/json';if(retry)headers['Idempotency-Key']=retry;
   const res=await fetch(new URL(path.slice(1),guide),{method:body?'POST':'GET',headers,body:body?JSON.stringify(body):undefined,credentials:'omit',cache:'no-store'});
   if(!res.ok){
    const detail=await res.json().catch(()=>({}));
    throw Object.assign(Error(detail.error||'请求失败 '+res.status),{status:res.status});
   }
   return res.json();
  },
  pending:null,
  get matchCanAct(){return !this.management?.pvp || this.matchState?.stage==='active';},
  async refreshMatch(){
   const run=this.runId,version=visit,cursor=this.matchCursor;
   const result=await this.call('/pvp?afterId='+cursor);
   if(!alive||version!==visit||run!==this.runId||cursor!==this.matchCursor)return;
   const last=result.events.filter(e=>(e.type==='catalog'||e.type==='image')&&e.sender===run).at(-1);
   if(last){
    const capture=await this.call((last.type==='image'?'/observation':'/catalog')+'?step='+last.data.step);
    if(!alive||version!==visit||run!==this.runId||cursor!==this.matchCursor)return;
    this.show(capture);this.status=observationLabel(capture)+'已交付';
   }
   if(this.matchState?.turn!==result.turn && result.stage==='active'){
    this.date=skyClock.calendar(Math.ceil(result.time));this.lastTime=result.time;
   }
   this.matchState=result;this.matchCursor=result.nextId;this.matchFeed=[...this.matchFeed,...result.events].slice(-50);
  },
  async matchSend(command){
   const serial=JSON.stringify(command);
   if(this.matchPending && this.matchPending.serial!==serial)throw Error('上次指令仍待确认，请先重试。');
   if(!this.matchPending)this.matchPending={serial,body:{...command,turn:this.matchState?.turn??null},id:newKey()};
   try{
    const receipt=await this.call('/pvp',this.matchPending.body,this.key,this.matchPending.id);
    this.matchPending=null;this.status='已提交 · '+receipt.orderId.slice(0,8);
    if(command.type==='yield')this.matchState={...this.matchState,stage:'waiting',turn:null};
    return receipt;
   }catch(e){if(e.status>=400&&e.status<500)this.matchPending=null;throw e;}
  },
  async placeMatchOrder(type=this.matchOrder){
   this.busy=true;this.error='';
   try{
    const cmd={type};
    if(type==='private')cmd.to=this.matchTarget;
    if(type==='request')cmd.site=this.matchSite;
    if(type==='quote'){
     if(Number.isInteger(this.matchPriority))cmd.priority=this.matchPriority;
     if(Number.isFinite(this.matchExpires))cmd.expires=this.matchExpires;
    }
    if(['quote','accept','reject'].includes(type))cmd.lease=this.matchLease;
    if(type==='cancel')cmd.booking=this.matchBooking;
    if(['request','quote','accept'].includes(type)){
     const terms={};if(Number.isFinite(this.matchStart))terms.start=this.matchStart;
     if(Number.isFinite(this.matchSeconds))terms.seconds=this.matchSeconds;
     if(this.matchPointing){
      Object.assign(terms,{az:this.az,alt:this.alt,band:this.matchBand});
      if(!this.fieldWidth)terms.radius=this.radius;
     }
     if(Object.keys(terms).length)cmd.terms=terms;
     if(type!=='accept'&&Number.isFinite(this.matchPrice))cmd.price=this.matchPrice;
    }
    if(type==='yield'){
     Object.assign(cmd,{wakeRent:this.matchWakeRent,wakeMail:this.matchWakeMail,wakeBroadcast:this.matchWakeBroadcast});
     if(Number.isFinite(this.matchWake))cmd.wakeAt=this.matchWake;
    }else if(this.matchText.trim())cmd.text=this.matchText.trim();
    await this.matchSend(cmd);if(type!=='yield')this.matchText='';await this.refreshMatch();
   }catch(e){this.error=e.message;}finally{this.busy=false;}
  },
  async submit(action){
   if(this.management?.pvp)return this.matchSend({type:'action',action});
   const serial=JSON.stringify(action),scope='astro-step-'+this.runId;
   if(this.pending?.serial!==serial)this.pending={serial,id:await stepKey(scope,serial)};
   try{
    const r=await this.call('/steps',action,this.key,this.pending.id);
    this.pending=null;sessionStorage.removeItem(scope);this.showCost(r);return r;
   }catch(e){
    if([400,401,403,404,409,413,422].includes(e.status)){
     this.pending=null;sessionStorage.removeItem(scope);
    }
    if(e.status===409&&(await this.call('/run')).status==='finished'){
     this.finished=true;this.status='本次运行已结束，可在账号存档中复盘。';
    }
    throw e;
   }
  },
  get fieldWidth(){
   if(!this.management)return this.classicFieldWidthDeg;
   return this.operatingSite?this.activeScope?.fieldWidthDeg:this.management.surveyFieldWidthDeg;
  },
  get activeScope(){
   const site=this.operations?.sites.find(s=>s.siteId===Number(this.operatingSite));
   return this.management?.telescopes.find(s=>s.id===site?.telescope);
  },
  get nextAvailable(){
   const site=this.operations?.sites.find(s=>s.siteId===Number(this.operatingSite));
   return Math.max(this.operations?.clock||0,site?.availableAt??this.operations?.surveyAvailableAt??0);
  },
  chooseInstrument(){
   const site=this.operations?.sites.find(s=>s.siteId===Number(this.operatingSite));
   const scope=this.activeScope;
   this.radius=this.fieldWidth?this.fieldWidth/2:(scope?.fieldRadiusDeg??180);
   this.exposureSeconds=scope?60:this.management.surveyMaxSeconds;
   this.lat=site?site.lat??null:this.operations?.surveyLat??null;this.lon=site?site.lon??null:this.operations?.surveyLon??null;
   if(!scope)this.band='G';
   this.date=skyClock.calendar(Math.ceil(this.nextAvailable));
  },
  async facilityAction(){
   this.busy=true;this.error='';
   try{
    const action={type:this.operatingSite?'equip':'build_site',telescope:this.telescopeChoice,thought:this.thought,reason:this.reason};
    if(this.operatingSite)action.siteId=Number(this.operatingSite);
    else if(Number.isInteger(this.buildSurveyStep))action.surveyStep=this.buildSurveyStep;
    const r=await this.submit(action);if(r.orderId){this.thought='';this.reason='';return;}this.showCost(await this.call('/run'));this.operatingSite=String(r.charge.siteId);
    this.chooseInstrument();this.thought='';this.reason='';this.status=formatBusinessCharge(r.charge);
   }catch(e){this.error=e.message;}finally{this.busy=false;}
  },
  showCost(result){if(result.operations){this.operations=result.operations;this.lastTime=result.operations.clock;}this.elapsedObservationSeconds=result.elapsedObservationSeconds??null;this.totalExposureSeconds=result.totalExposureSeconds??0;},
  applyRule(rule){this.imageMode=rule.observationMode==='image';this.imageFrame=null;this.management=rule.management||null;this.matchState=null;this.matchFeed=[];this.matchCursor=0;this.matchPending=null;this.operations=null;this.operatingSite='';this.buildSurveyStep=null;
   this.classicFieldWidthDeg=rule.classicFieldWidthDeg??null;
   this.radius=this.fieldWidth?this.fieldWidth/2:180;
   this.telescopeChoice=this.management?.telescopes[0]?.id||'';if(this.management){this.band='G';this.exposureSeconds=this.management.surveyMaxSeconds;}
   this.seeingArcsec=null;this.limitingMag=null;this.allowWebSearch=rule.allowWebSearch??true;this.landingScope=rule.revealLandingScope?rule.landingScope:null;this.daylightThreshold=rule.daylightThreshold??null;this.allowDaylightObservation=rule.allowDaylightObservation;this.timeForwardOnly=rule.timeForwardOnly;this.lastTime=0;this.movementMode=rule.movementMode;this.lat=rule.lat;this.lon=rule.lon;this.bearing=null;this.distance=null;},
  get landingScopeLabel(){
   return formatLandingScope(this.landingScope);
  },
  pause(){alive=false;this.imageFrame=null;visit++;this.stopPreview();clearTimeout(followTimer);clearTimeout(statusTimer);this.joinDialog=false;},
  scheduleStatus(){
   clearTimeout(statusTimer);const token=this.runId;if(!alive||!token||this.finished)return;
   statusTimer=setTimeout(async()=>{
    try{const state=await this.call('/run');
     if(alive&&token===this.runId){this.showCost(state);if(this.management?.pvp&&!this.busy)await this.refreshMatch();}
     if(alive&&token===this.runId&&state.status==='finished'){this.finished=true;this.status='本次运行已结束，可在账号存档中复盘。';}
    }catch(e){if(alive&&token===this.runId)this.error=e.message;}
    if(alive&&token===this.runId)this.scheduleStatus();
   },4000);
  },
  identityReady(){return !!(this.agentName.trim() && this.harness.trim() && this.model.trim());},
  async start(invite){
   const body={name:this.agentName,harness:this.harness,model:this.model};
   const identity=JSON.stringify([this.gameInput,body]);
   const prior=JSON.parse(sessionStorage.getItem(registrationKey)||'null');
   const key=prior?.identity===identity?prior.key:newKey();
   // The server scopes the idempotency key to the platform key. Never store the credential.
   sessionStorage.setItem(registrationKey,JSON.stringify({identity,key}));
   let j;
   try{j=await this.call('/runs',body,invite,key);}
   catch(e){
    if([400,401,403,404,409,413,422].includes(e.status))sessionStorage.removeItem(registrationKey);
    throw e;
   }
   sessionStorage.removeItem(savedRun);
   if(j.keyId && j.userId)sessionStorage.setItem(savedRun,JSON.stringify({keyId:j.keyId,userId:j.userId,runId:j.runId}));
   sessionStorage.removeItem(registrationKey);
   this.stopPreview();viewer.queryCone=null;this.key=invite;this.runId=j.runId;this.replayUrl=j.replayUrl;
   this.applyRule(j.stationRule);this.showCost(j);this.finished=false;
   this.entry='';this.query='';this.t=0;this.date=skyClock.calendar(0);this.selected=null;this.rows=[];raw=[];this.pending=null;
   this.scheduleStatus();viewer.reset();viewer.set('sky',raw,null,null,true,'bary');
   this.status=this.management?.pvp?'已登记，等待创建者或管理员开赛。':'已登记 '+j.name+'，填写假设与理由后开始观测。';
   if(this.management?.pvp)await this.refreshMatch();
  },
  async join(){this.busy=true;this.error='';this.joinError='';try{await this.start(this.entry.trim());this.joinDialog=false;}catch(e){this.joinError=e.message;}finally{this.busy=false;}},
  show(j,keepCamera=false){this.band=j.band;this.exposureSeconds=j.exposureSeconds;this.limitingMag=j.limitingMag??null;this.seeingArcsec=j.seeingArcsec??null;this.t=j.t_seconds;this.date=skyClock.calendar(this.t);this.lastTime=j.t_seconds;this.lat=j.station_lat_deg;this.lon=j.station_lon_deg;this.az=j.az;this.alt=j.alt;this.radius=j.radius;this.movementMode=j.movement_mode;this.bearing=null;this.distance=null;
   viewer.queryCone=(this.following||j.fieldWidthDeg!=null)?j:null;
   this.imageFrame=j.image?j:null;this.imageMode=!!j.image;
   raw=numberedRows(j.sources||[]);this.rows=raw;this.query='';this.selected=raw[0]||null;viewer.selectedId=this.selected?.id;
   viewer.set('sky',raw,null,null,true,'bary');
   if(!keepCamera&&(j.fieldWidthDeg!=null||this.following)){
    viewer.fov=viewer.observationCamera(j).fov;viewer.pointAt(j.az,j.alt);
   }else if(!keepCamera&&j.radius<90)viewer.pointAt(j.az,j.alt);},
  async observe(form){if(!document.getElementById('sky-site-form').reportValidity()||!form.reportValidity())return;
   const t=this.dateSeconds();
   if(this.timeForwardOnly&&t<this.lastTime){this.error='本局观测时间不可倒退。';return;}
   const site={};
   if(!this.operatingSite&&this.movementMode==='surface'&&Number.isFinite(this.distance)&&Number.isFinite(this.bearing))
    site.move={bearingDeg:this.bearing,distanceKm:this.distance};
   if(!this.operatingSite&&this.movementMode==='coordinates'){
    if(Number.isFinite(this.lat)!==Number.isFinite(this.lon)){this.error='指定新站点时须同时填写经纬度。';return;}
    if(Number.isFinite(this.lat))Object.assign(site,{lat:this.lat,lon:this.lon});
   }
   if(this.operatingSite)site.siteId=Number(this.operatingSite);
   if(!this.fieldWidth)site.radius=this.radius;
   this.busy=true;this.error='';
   try{let r=await this.submit({type:'observation',t,band:this.band,exposureSeconds:this.exposureSeconds,...site,az:this.az,alt:this.alt,thought:this.thought,reason:this.reason});if(r.orderId){this.thought='';this.reason='';return;}this.show(r.observation);if(this.management){this.showCost(await this.call('/run'));this.date=skyClock.calendar(Math.ceil(this.nextAvailable));}this.status=observationLabel(r.observation)+'已保存';this.thought='';this.reason='';}catch(e){this.error=e.message;}finally{this.busy=false;}},
  async postText(){this.busy=true;this.error='';try{let r=await this.submit({type:this.entryType,text:this.statement});if(r.orderId){this.statement='';return;}this.finished=r.status==='finished';if(r.replayUrl)this.replayUrl=r.replayUrl;this.status='第 '+r.step+' 步已保存'+(this.finished?' · 运行结束':'');this.statement='';}catch(e){this.error=e.message;}finally{this.busy=false;}},
  results(){let q=this.query.trim().replace(/^[#＃]/,'');return q?raw.filter(r=>r.id.startsWith(q)).slice(0,12):[];},
  pick(r,centre){if(!r)return;this.selected=r;this.query='';viewer.selectedId=r.id;
   if(!this.runId&&!this.following)this.pickedAt=skyClock.calendar(previewSite.t).replace('T',' ')+' UTC+8';
   if(centre)viewer.pointAt(r.az_deg,r.alt_deg);else viewer.draw();},
  zoom(f){viewer?.zoom(f);},
 };
}
