window.addEventListener('pageshow',event=>{if(event.persisted)location.reload();});
document.addEventListener('alpine:init',()=>{
 let viewer,skyModule,frames=new Map(),ticket=0,listVersion=0,openVersion=0,videoVersion=0,videoTimer,progressTimer,advance,queueTimer,queueVersion=0;
 const voiceVersions={narrator:0,observer:0};
 const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
 const pendingVideo=status=>['queued','rendering','cancelling','other'].includes(status);
 const kinds={observation:'观测',note:'操作笔记',conclusion:'阶段结论',final:'最终结论',game_end:'对局结束',build_site:'设立台址',equip:'更换设备'};
 async function request(path,options={},base="/api/archives"){
  const r=await fetch(base+path,{credentials:'same-origin',cache:'no-store',...options});
  if(r.status===401){location.replace('/login');throw Error('需要重新验证身份');}
  const result=await r.json();
  if(!r.ok)throw Error(result.error||result.message||'读取存档失败');
  return result;
 }
 function slew(v,az,alt,fov,version){
  const from=[v.az,v.alt,v.fov],da=((az-from[0]+540)%360)-180;
  const duration=window.matchMedia('(prefers-reduced-motion: reduce)').matches?0:900;
  return new Promise(done=>{
   const start=performance.now();
   function draw(now){
    if(ticket!==version){done();return;}
    let u=duration?Math.min(1,(now-start)/duration):1;u*=u*(3-2*u);
    v.fov=from[2]+(fov-from[2])*u;v.pointAt(from[0]+da*u,from[1]+(alt-from[1])*u);
    if(u>=1)done();else requestAnimationFrame(draw);
   }
   requestAnimationFrame(draw);
  });
 }
 Alpine.data('journalBrowser',()=>({
  queueItems:[],queueError:'',queueLoaded:false,cancellingTask:'',
  identityDraft:null,tab:'replay',videoDraft:null,videoError:'',videoSubmitting:false,movieUrl:'',
  visualGroups:[{id:'default',label:'default'}],
  async loadVisualGroups(){
   try{this.visualGroups=await request('',{},'/api/account/visual-groups');}
   catch(e){this.videoError=e.message;}
  },
  voiceRoles:['narrator','observer'],voiceChoices:{},serviceDraft:null,serviceSaving:false,
  admin:false,users:[],ownerFilter:'',blind:false,base:'/api/archives',q:'',filter:'all',page:0,more:false,runs:[],selectedId:'',data:null,current:null,index:-1,hud:'',caption:'',hudName:'',hudReadings:[],hudExtras:[],hudNote:'',error:'',playing:false,video:{status:'none'},
  async init(){
   if(location.hash==='#speech-settings'){
    this.tab='video';
    this.openSpeechSettings();
   }
   try{skyModule=await import('/viewer.js');const {Viewer}=skyModule;
    viewer=new Viewer(this.$refs.stage,this.$refs.sky,this.$refs.three,this.$refs.labels,{hud:v=>this.hud=v,focus:()=>{},pick:p=>this.pick(p)});
    const identity=await request('',{},'/api/account/session');this.admin=identity.admin;viewer.godView=identity.loggedIn===true&&!this.blind;
    if(this.admin)this.users=await request('',{},'/api/admin/users');
    await this.list();const id=new URLSearchParams(location.search).get('run')||this.runs[0]?.id;
    if(id)await this.open(id,this.blind?null:0);
   }catch(e){this.error=e.message;}
  },
  destroy(){this.stopQueue();ticket++;openVersion++;videoVersion++;clearTimeout(progressTimer);clearTimeout(videoTimer);clearTimeout(advance);viewer?.resize.disconnect();},
  focusTab(tab){document.getElementById('tab-'+tab)?.focus();this.selectTab(tab);},
  selectTab(tab){
   if(this.blind || !this.data || this.tab===tab)return;
   this.tab=tab;
   if(tab==='video'){this.stop();this.pollVideo(this.selectedId,{detectEngine:true});}
   else{
    videoVersion++;for(const role of this.voiceRoles)voiceVersions[role]++;
    clearTimeout(videoTimer);this.$refs.movie?.pause();
    this.$nextTick(()=>{if(this.tab==='replay' && this.data?.steps.length)this.show(Math.max(0,this.index));});
   }
  },
  kind(k){return kinds[k]||({private:'私信',broadcast:'广播',quote:'报价',accept:'成交',request:'租用申请',reject:'拒绝申请',reserved:'预约',paid:'支付租金',failed:'曝光失败',expired:'报价到期',cancelled:'撤销',rejected:'指令被拒绝',started:'开赛',last_turn:'收尾',joined:'入场',ended:'结束'})[k]||k;},
  async pick(p){
   if(this.playing)this.stop();
   const id=this.selectedId,step=viewer.queryCone?.step,version=ticket;
   viewer.selectedId=p.id;this.hudName=p.name;this.hudReadings=viewer.observationReadings(p.row);this.hudExtras=[];viewer.draw();
   if(this.blind||!step)return;
   try{
    const a=await request(this.framePath(step,'frames',{ref:p.id}));
    if(this.selectedId===id&&viewer.queryCone?.step===step&&viewer.selectedId===p.id&&version===ticket){
     let velocityLabel=null;
     if(!('radial_velocity_kms' in p.row))velocityLabel='视向速度';
     else if(p.row.radial_velocity_kms==null&&Number.isFinite(a.radial_velocity_kms))velocityLabel='模型视向速度';
     this.hudExtras=viewer.astrometryReadings(a,velocityLabel);
    }
   }catch(e){if(this.selectedId===id&&version===ticket)this.error=e.message;}
  },
  async list(){
   const v=++listVersion;
   try{const r=await request('?'+new URLSearchParams({q:this.q,filter:this.filter,page:this.page,...(this.admin && this.ownerFilter?{userId:this.ownerFilter}:{})}));
    if(v===listVersion){this.runs=r.items;this.more=r.more;}
   }catch(e){if(v===listVersion)this.error=e.message;}
  },
  async filterOwner(){
   this.page=0;await this.list();
   const id=this.runs[0]?.id;
   if(id){await this.open(id);return;}
   this.stop();openVersion++;videoVersion++;clearTimeout(videoTimer);clearTimeout(progressTimer);
   this.selectedId='';this.data=null;this.videoDraft=null;this.$refs.movie?.pause();
   history.replaceState(null,'','/archives');
  },
  async reload(){await this.list();if(this.selectedId)await this.open(this.selectedId,this.index);},
  stop(){this.playing=false;ticket++;clearTimeout(advance);this.$refs?.replayGlobe?.cancelMovement();},
  async open(id,initial=0){
   for(const role of this.voiceRoles)voiceVersions[role]++;
   this.voiceChoices={};this.identityDraft=null;this.videoDraft=null;this.videoError='';this.videoSubmitting=false;this.movieUrl='';videoVersion++;
   this.stop();const version=++openVersion;clearTimeout(progressTimer);clearTimeout(videoTimer);frames=new Map();this.selectedId=id;this.data=null;this.current=null;this.error='';this.video={status:'none'};this.caption='';this.hudName='';this.index=-1;
   if(this.$refs.movie){this.$refs.movie.removeAttribute('src');this.$refs.movie.load();}
   try{const a=await request('/'+encodeURIComponent(id),{},this.base);if(version!==openVersion)return;
    if(a.matchId)return this.open(a.matchId,initial);
    this.data=a;history.replaceState(null,'','/archives?'+new URLSearchParams({run:id}));await this.$nextTick();
    if(version!==openVersion)return;
    if(a.matchReplay && !a.finished)progressTimer=setTimeout(()=>this.refreshMatchReplay(id,version),5000);
    if(this.blind && !a.finished)progressTimer=setTimeout(()=>this.pollProgress(id,version),2500);
    this.index=a.steps.length?Math.max(0,Math.min(initial??a.steps.length-1,a.steps.length-1)):-1;
    if(this.index<0){viewer.queryCone=null;viewer.selectedId=null;viewer.set('sky',[],null,null,true,'bary');this.caption='尚无观测';}
    if(this.tab==='video' && !this.blind)await this.pollVideo(id,{detectEngine:true});
    else if(this.index>=0)await this.show(this.index);
   }catch(e){if(id===this.selectedId)this.error=e.message;}
  },
  async refreshMatchReplay(id,version){
   try{
    const update=await request('/'+id);
    if(version!==openVersion||id!==this.selectedId)return;
    if(update.finished||this.data.steps.length!==update.steps.length){
     const previous=this.current;
     this.data=update;
     if(update.finished){
      this.stop();frames=new Map();await this.list();
      if(version!==openVersion)return;
      this.index=Math.max(0,update.steps.findIndex(e=>previous&&e.type===previous.type&&e.runId===previous.runId&&e.runStep===previous.runStep&&e.orderId===previous.orderId));
     }
     if(this.tab==='replay'&&update.steps.length&&(update.finished||this.index<0))await this.show(Math.max(0,this.index));
    }
   }catch(e){if(version===openVersion)this.error=e.message;}
   if(version===openVersion&&!this.data.finished)progressTimer=setTimeout(()=>this.refreshMatchReplay(id,version),5000);
  },
  async pollProgress(id,version){
   if(version!==openVersion||id!==this.selectedId||!this.data)return;
   try{
    const after=this.data.steps.length;
    const update=await request('/'+id+'?after='+after,{},this.base);
    if(version!==openVersion)return;
    if(update.steps.length)this.data.steps=this.data.steps.concat(update.steps);
    this.data.harness=update.harness;this.data.model=update.model;
    this.data.totalSpent=update.totalSpent;this.data.finished=update.finished;this.data.elapsedObservationSeconds=update.elapsedObservationSeconds;this.data.totalExposureSeconds=update.totalExposureSeconds;
    if(this.index<0 && this.data.steps.length)await this.show(0);
   }catch(e){if(version===openVersion)this.error=e.message;}
   if(version===openVersion&&!this.data.finished)progressTimer=setTimeout(()=>this.pollProgress(id,version),2500);
  },
  framePath(step,kind,extra={}){
   const e=this.data?.steps.find(s=>s.step===step),params=new URLSearchParams(extra);
   if(this.data?.matchReplay && e?.runId)params.set('participant',e.runId);
   const local=this.data?.matchReplay?e?.runStep:step;
   return '/'+this.selectedId+'/'+kind+'/'+local+(kind==='steps'?'/response':'')+(params.size?'?'+params:'');
  },
  async frame(step,version){
   const id=this.selectedId,cache=frames;
   if(!cache.has(step)){
    const pending=this.blind
     ?request('/'+id+'/steps/'+step+'/response',{},this.base).then(r=>r.observation.sources.map(s=>({
       ...s,id:step+'-'+s.number,display_name:'#'+s.number
      })))
     :request(this.framePath(step,'frames')).then(skyModule.archiveRows);
    cache.set(step,pending.catch(e=>{cache.delete(step);throw e;}));
   }
   const rows=await cache.get(step);if(ticket!==version)return null;
   if(cache.size>6)cache.delete(cache.keys().next().value);
   viewer.set('sky',rows,null,null,true,'bary');return rows;
  },
  refLabel(ref){return '#'+ref.number+' · 第 '+(ref.runStep??ref.step)+' 步'+(this.blind?'':' · '+ref.name);},
  async reference(ref,version){
   const rows=await this.frame(ref.step,version);if(!rows)return;
   const target=this.blind?rows.find(s=>s.number===ref.number):rows.find(s=>s.id===ref.ref);
   if(!target)return;
   viewer.queryCone=this.data.steps.find(s=>s.step===ref.step);viewer.selectedId=target.id;
   this.hudName=this.refLabel(ref);this.hudReadings=viewer.observationReadings(target);this.hudExtras=[];
   await slew(viewer,target.az_deg,target.alt_deg,Math.min(48,viewer.fov),version);
  },
  async focusRef(ref){this.stop();try{await this.reference(ref,ticket);}catch(e){this.error=e.message;}},
  async jump(i){this.stop();await this.show(i);},
  async show(i){
   if(!this.data || i<0 || i>=this.data.steps.length)return;
   const v=++ticket,event=this.data.steps[i];this.index=i;this.current=event;this.hudName='';this.error='';
   try{
    if(this.playing && this.data.siteFilm?.journeys?.[event.step]){
     await this.$nextTick();
     if(ticket!==v)return;
     await this.$refs.replayGlobe?.playMovement(event.step);
     if(ticket!==v)return;
    }
    for(const ref of event.references){
     await this.reference(ref,v);if(v!==ticket)return;
     if(event.type==='observation'||ref!==event.references[event.references.length-1])await sleep(800);
     if(v!==ticket)return;
    }
    if(event.type==='observation'||!event.references.length){
     const scene=this.data.steps.slice(0,i+1).reverse().find(s=>s.type==='observation'&&(!event.runId||s.runId===event.runId));
     if(scene){
      if(!await this.frame(scene.step,v))return;
      viewer.selectedId=null;viewer.queryCone=scene;this.hudName='';
      this.caption='第 '+scene.step+' 步 '+(scene.band?scene.band+' 波段　':'观测天区　')+(scene.exposureSeconds!=null?scene.exposureSeconds+' 秒　':'')+scene.count+' 个源';
      const camera=skyModule.replayCamera(scene);
      await slew(viewer,camera.az,camera.alt,camera.fov,v);
     }else{viewer.selectedId=null;viewer.queryCone=null;viewer.set('sky',[],null,null,true,'bary');this.caption='尚无观测';}
    }
    if(this.playing&&ticket===v){
     if(i+1<this.data.steps.length)advance=setTimeout(()=>this.show(i+1),2100);
     else this.playing=false;
    }
   }catch(e){if(ticket===v){this.error=e.message;this.stop();}}
  },
  togglePlay(){if(this.playing){this.stop();return;}this.playing=true;this.show(this.index+1>=this.data.steps.length?0:this.index);},
  described(){const e=this.current;return e?[['参赛者',e.agentName],['公共时钟',e.clock!=null?formatScheduleTime(e.clock)+' · 阶段 '+(e.phase??'—'):''],['本步经费',formatBusinessCharge(e.charge)],['台址视宁度',formatSeeing(e.seeingArcsec)],['地表移动',e.move&&('方位角 '+e.move.bearingDeg+'° · '+e.move.distanceKm+' km')],['假设或目的',e.thought],['选择理由',e.reason],[this.kind(e.type)==='观测'?'观测备注':this.kind(e.type),e.text]].filter(x=>x[1]):[];},
  manageWorld(){
   if(!this.admin||!this.selectedId)return;
   location.assign('/watch?archive='+encodeURIComponent(this.data?.matchReplay?Object.keys(this.data.participants)[0]:this.selectedId));
  },
  async toggleArchive(){const id=this.selectedId;try{const r=await request('/'+id,{method:'PATCH',headers:{'Content-Type':'application/json'},body:JSON.stringify({archived:!this.data.archived})});if(id===this.selectedId)this.data.archived=r.archived;await this.list();}catch(e){this.error=e.message;}},
  editIdentity(actor=this.data){
   if(!this.admin || !this.data)return;
   this.identityDraft={id:actor.id,agentName:actor.agentName,model:actor.model,harness:actor.harness,saving:false,error:''};
   this.$nextTick(()=>this.$refs.agentNameInput?.focus());
  },
  async saveIdentity(){
   const draft=this.identityDraft,id=this.selectedId;
   if(!this.admin || !draft || draft.saving || !this.data)return;
   const changes={};
   for(const [key,label] of [['agentName','巡天员名称'],['model','模型名'],['harness','Harness 名']]){
    const value=draft[key].trim();
    if(!value){draft.error=label+'不能为空';return;}
    if(value!==(this.data.participants?.[draft.id]||this.data)[key])changes[key]=value;
   }
   if(!Object.keys(changes).length){this.identityDraft=null;return;}
   draft.saving=true;draft.error='';
   try{
    const saved=await request('/'+(draft.id||id)+'/identity',{method:'PATCH',headers:{'Content-Type':'application/json'},body:JSON.stringify(changes)});
    if(this.selectedId===id && this.data){if(this.data.matchReplay)await this.open(id,this.index);else Object.assign(this.data,saved);}
    if(this.identityDraft===draft)this.identityDraft=null;
    await this.list();
   }catch(e){draft.error=e.message;}finally{draft.saving=false;}
  },
  async openSpeechSettings(){
   if(this.serviceSaving || this.serviceDraft)return;
   this.serviceDraft={address:'',key:'',source:'',loaded:false,error:'',notice:'正在读取配置…'};
   const draft=this.serviceDraft;
   try{
    const config=await request('',{},'/api/account/tts');
    Object.assign(draft,{address:config.endpoint,source:config.cloudKeySource,loaded:true});
   }catch(e){draft.error=e.message;}
   finally{draft.notice='';}
  },
  async saveSpeechSetting(field){
   const draft=this.serviceDraft;
   if(!draft?.loaded || this.serviceSaving)return;
   this.serviceSaving=true;
   draft.error='';
   const isKey=field==='cloud-key';
   draft.notice=isKey?'正在验证密钥…':'正在保存地址并识别配音引擎…';
   try{
    const config=await request('/'+field,{method:'POST',headers:{'Content-Type':'application/json'},
      body:JSON.stringify(isKey?{key:draft.key}:{endpoint:draft.address})},'/api/account/tts');
    if(isKey){
     draft.key='';draft.source=config.source;draft.notice='火山引擎密钥已验证并保存。';
    }else{
     draft.address=config.endpoint;
     draft.notice=(draft.address?'地址已保存。':'')+config.detection.message;
    }
    if(this.tab==='video')this.loadVoices(null,this.videoPending?null:config.detection?.provider);
   }catch(e){draft.notice='';draft.error=e.message;}
   finally{this.serviceSaving=false;}
  },
  roleLabel(role){return role==='narrator'?'旁白':'观测者';},
  voiceSettings(role){return role==='narrator'?this.videoDraft?.narrator:this.videoDraft;},
  voiceGroups(role){
   const choices=this.voiceChoices[role];
   return [{items:(choices?.presets||[]).map(id=>({id,name:choices.labels?.[id]||id}))}];
  },
  get voiceLoading(){return this.voiceRoles.some(role=>this.voiceChoices[role]?.loading);},
  get voicesReady(){
   return this.voiceRoles.every(role=>this.voiceChoices[role]?.available &&
     this.voiceChoices[role].presets.includes(this.voiceSettings(role)?.preset));
  },
  async loadVoices(changedRole=null,preferredProvider=null,unchangedSince=null){
   if(this.blind || !this.videoDraft)return;
   const requests=new Map(),id=this.selectedId;
   await Promise.all((changedRole?[changedRole]:this.voiceRoles).map(async role=>{
    if(unchangedSince && unchangedSince[role]!==voiceVersions[role])return;
    const version=++voiceVersions[role];
    const selection=this.voiceSettings(role);
    const provider=preferredProvider||selection.provider;
    if(changedRole)selection.preset='';
    this.voiceChoices[role]={loading:true,message:'正在检测…'};
    if(!requests.has(provider))requests.set(provider,request('/'+id+'/voices?'+new URLSearchParams({provider})));
    try{
     const choices=await requests.get(provider);
     if(version!==voiceVersions[role])return;
     const current=this.voiceSettings(role);
     current.provider=choices.provider;
     this.voiceChoices[role]=choices;
     if(!this.videoPending && !choices.presets.includes(current.preset))current.preset=choices.presets[0]||'';
    }catch(e){
     if(version===voiceVersions[role])this.voiceChoices[role]={available:false,message:e.message};
    }
   }));
  },
  get videoPending(){return this.videoSubmitting || pendingVideo(this.video.status);},
  async pollVideo(id,{detectEngine=false}={}){
   if(this.blind || this.tab!=='video' || this.selectedId!==id)return;
   const version=++videoVersion;
   const entryVoiceVersions=detectEngine?{...voiceVersions}:null;
   if(detectEngine)this.voiceChoices={};
   clearTimeout(videoTimer);
   try{const job=await request('/'+id+'/video');if(version!==videoVersion)return;
    this.video=job;
    const row=this.runs.find(r=>r.id===id);if(row)row.hasVideo=job.bytes>0;
    this.videoError='';
    const fresh=!this.videoDraft;
    const pending=pendingVideo(job.status);
    const changed=pending && !fresh && (this.videoDraft.provider!==job.settings.provider ||
      this.videoDraft.narrator.provider!==job.settings.narrator.provider);
    if(job.status==='other'){this.videoDraft=null;this.voiceChoices={};}
    else if(fresh || pending)this.videoDraft={...job.settings,narrator:{...job.settings.narrator}};
    if(job.status!=='other' && (detectEngine || fresh || changed || !pending && !this.voicesReady)){
     if(pending)this.loadVoices();
     else this.loadVoices(null,'auto',entryVoiceVersions);
    }
    if(job.bytes>0 && (!this.movieUrl || job.status==='ready')){
     const revision=(job.status==='ready'?'':'previous-')+job.queuedAt;
     const url='/api/archives/'+id+'/movie?v='+encodeURIComponent(revision);
     if(this.movieUrl!==url){this.movieUrl=url;this.$refs.movie.src=url;}
    }
    if(!job.bytes && this.movieUrl){
     this.movieUrl='';this.$refs.movie?.removeAttribute('src');this.$refs.movie?.load();
    }
    if(pendingVideo(job.status))videoTimer=setTimeout(()=>this.pollVideo(id),2200);
   }catch(e){if(version===videoVersion){this.videoError=e.message;if(this.videoPending)videoTimer=setTimeout(()=>this.pollVideo(id),3000);}}
  },
  async videoStart(){
   if(this.blind || this.tab!=='video' || !this.data?.finished || !this.voicesReady || this.videoPending)return;
   const id=this.selectedId,version=openVersion;
   this.videoSubmitting=true;this.videoError='';videoVersion++;clearTimeout(videoTimer);
   try{
    const job=await request('/'+id+'/video'+(this.video.status==='ready'?'?regenerate=true':''),{
     method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(this.videoDraft)
    });
    if(version!==openVersion)return;
    this.video=job;this.videoDraft={...job.settings,narrator:{...job.settings.narrator}};
    await this.pollVideo(id);
   }catch(e){if(version===openVersion)this.videoError=e.message;}
   finally{if(version===openVersion)this.videoSubmitting=false;}
  },
  openQueue(){
   this.queueItems=[];this.queueLoaded=false;this.queueError='';
   this.$refs.queue.showModal();this.refreshQueue();
  },
  stopQueue(){queueVersion++;clearTimeout(queueTimer);},
  async refreshQueue(){
   this.stopQueue();const version=queueVersion;
   try{
    const items=await request('',{},'/api/video-queue');
    if(version!==queueVersion)return;
    this.queueItems=items;this.queueLoaded=true;this.queueError='';
   }catch(e){if(version===queueVersion)this.queueError=e.message;}
   finally{if(version===queueVersion && this.$refs.queue?.open)queueTimer=setTimeout(()=>this.refreshQueue(),2000);}
  },
  async cancelVideo(taskId,fromQueue=false){
   if(!taskId||this.cancellingTask)return;
   this.cancellingTask=taskId;
   try{
    await request('/'+encodeURIComponent(taskId),{method:'DELETE'},'/api/video-queue');
    if(this.$refs.queue?.open)await this.refreshQueue();
    if(this.tab==='video'&&this.selectedId)await this.pollVideo(this.selectedId);
   }catch(e){if(fromQueue)this.queueError=e.message;else this.videoError=e.message;}
   finally{this.cancellingTask='';}
  },
  progressPercent(job){
   if(job.status==='ready')return 100;
   if(job.status==='queued')return 0;
   const p=job.progress;
   if(!p?.total)return null;
   // One unit per voice segment, one per rendered scene and one for the published MP4.
   const done=p.stage==='audio'?p.completed:p.stage==='video'?p.total+p.completed:2*p.total;
   return Math.min(99,Math.floor(100*done/(2*p.total+1)));
  },
  progressText(job){
   if(job.status==='ready')return '生成完成';
   if(job.status==='queued')return '等待生成';
   if(job.status==='cancelling')return '正在取消';
   const p=job.progress;
   if(!p)return '正在准备回放';
   if(p.stage==='mux')return '正在封装 MP4';
   return (p.stage==='audio'?'配音':'渲染分镜')+' · '+p.completed+' / '+p.total+' 段';
  },
  videoMessage(){return ({none:this.data?.finished?'尚未生成视频':'运行结束后可生成视频',queued:'已排队',rendering:'生成中',cancelling:'正在取消',cancelled:'已取消，可重新生成',other:'其他用户任务',failed:this.video.error,ready:'已就绪 · '+(this.video.bytes/1048576).toFixed(1)+' MiB'})[this.video.status]||'';}
 }));
});
