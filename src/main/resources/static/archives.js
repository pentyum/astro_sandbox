window.addEventListener('pageshow',event=>{if(event.persisted)location.reload();});
document.addEventListener('alpine:init',()=>{
 const personal=location.pathname==='/replay';
 let viewer,frames=new Map(),ticket=0,listVersion=0,openVersion=0,videoVersion=0,voiceVersion=0,videoTimer,progressTimer,advance;
 const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
 const kinds={observation:'观测',note:'操作笔记',conclusion:'阶段结论',final:'最终结论',game_end:'对局结束'};
 async function request(path,options={},base="/api/archives"){
  const r=await fetch(base+path,{credentials:'same-origin',cache:'no-store',...options});
  if(personal&&(r.status===401||r.status===403)){location.replace('/replay');throw Error('复盘授权已变化');}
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
  identityDraft:null,tab:'replay',videoDraft:null,videoError:'',videoSubmitting:false,movieUrl:'',
  voices:null,voiceLoading:false,ttsConfig:null,ttsAddress:'',ttsKey:'',ttsNotice:'',ttsBusy:false,
  personal,blind:personal,base:'/api/archives',q:'',filter:'all',page:0,more:false,runs:[],selectedId:'',data:null,current:null,index:-1,hud:'',caption:'',hudName:'',hudReadings:[],hudExtras:[],hudNote:'',error:'',playing:false,video:{status:'none'},
  async init(){
   try{const {Viewer}=await import('/viewer.js');
    viewer=new Viewer(this.$refs.stage,this.$refs.sky,this.$refs.three,this.$refs.labels,{hud:v=>this.hud=v,focus:()=>{},pick:p=>this.pick(p)});
    let id;
    if(personal){
     const r=await fetch('/api/replay/self',{cache:'no-store'});
     const grant=await r.json();id=grant.runId;this.blind=grant.view==='agent';
     if(this.blind)this.base='/api/replay/runs';
     if(!id){location.replace('/replay-key');return;}
    }else{
     await this.list();id=new URLSearchParams(location.search).get('run')||this.runs[0]?.id;
    }
    if(id)await this.open(id,this.blind?null:0);
   }catch(e){this.error=e.message;}
  },
  destroy(){ticket++;openVersion++;videoVersion++;clearTimeout(progressTimer);clearTimeout(videoTimer);clearTimeout(advance);viewer?.resize.disconnect();},
  focusTab(tab){document.getElementById('tab-'+tab)?.focus();this.selectTab(tab);},
  selectTab(tab){
   if(this.blind || !this.data || this.tab===tab)return;
   this.tab=tab;
   if(tab==='video'){this.stop();this.pollVideo(this.selectedId);}
   else{
    videoVersion++;clearTimeout(videoTimer);this.$refs.movie?.pause();
    this.$nextTick(()=>{if(this.tab==='replay' && this.data?.steps.length)this.show(Math.max(0,this.index));});
   }
  },
  kind(k){return kinds[k]||k;},
  async pick(p){
   if(this.playing)this.stop();
   const id=this.selectedId,step=viewer.queryCone?.step,version=ticket;
   viewer.selectedId=p.id;this.hudName=p.name;this.hudReadings=viewer.observationReadings(p.row);this.hudExtras=[];viewer.draw();
   if(this.blind||!step)return;
   try{
    const a=await request('/'+id+'/frames/'+step+'?'+new URLSearchParams({ref:p.id}));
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
   try{const r=await request('?'+new URLSearchParams({q:this.q,filter:this.filter,page:this.page}));
    if(v===listVersion){this.runs=r.items;this.more=r.more;}
   }catch(e){if(v===listVersion)this.error=e.message;}
  },
  async reload(){if(!personal)await this.list();if(this.selectedId)await this.open(this.selectedId,this.index);},
  stop(){this.playing=false;ticket++;clearTimeout(advance);},
  async open(id,initial=0){
   voiceVersion++;this.voiceLoading=false;this.voices=null;this.ttsKey='';this.ttsNotice='';this.identityDraft=null;this.videoDraft=null;this.videoError='';this.videoSubmitting=false;this.movieUrl='';videoVersion++;
   this.stop();const version=++openVersion;clearTimeout(progressTimer);clearTimeout(videoTimer);frames=new Map();this.selectedId=id;this.data=null;this.current=null;this.error='';this.video={status:'none'};this.caption='';this.hudName='';this.index=-1;
   if(this.$refs.movie){this.$refs.movie.removeAttribute('src');this.$refs.movie.load();}
   try{const a=await request('/'+encodeURIComponent(id),{},this.base);if(version!==openVersion)return;
    this.data=a;if(!personal)history.replaceState(null,'','/archives?'+new URLSearchParams({run:id}));await this.$nextTick();
    if(version!==openVersion)return;
    if(this.blind && !a.finished)progressTimer=setTimeout(()=>this.pollProgress(id,version),2500);
    this.index=a.steps.length?Math.max(0,Math.min(initial??a.steps.length-1,a.steps.length-1)):-1;
    if(this.index<0){viewer.queryCone=null;viewer.selectedId=null;viewer.set('sky',[],null,null,true,'bary');this.caption='尚无观测';}
    if(this.tab==='video' && !this.blind)await this.pollVideo(id);
    else if(this.index>=0)await this.show(this.index);
   }catch(e){if(id===this.selectedId)this.error=e.message;}
  },
  async pollProgress(id,version){
   if(version!==openVersion||id!==this.selectedId||!this.data)return;
   try{
    const after=this.data.steps.length;
    const update=await request('/'+id+'?after='+after,{},this.base);
    if(version!==openVersion)return;
    if(update.steps.length)this.data.steps=this.data.steps.concat(update.steps);
    this.data.harness=update.harness;this.data.model=update.model;
    this.data.finished=update.finished;this.data.elapsedObservationSeconds=update.elapsedObservationSeconds;this.data.totalExposureSeconds=update.totalExposureSeconds;this.data.unmeteredObservations=update.unmeteredObservations;
    if(this.index<0 && this.data.steps.length)await this.show(0);
   }catch(e){if(version===openVersion)this.error=e.message;}
   if(version===openVersion&&!this.data.finished)progressTimer=setTimeout(()=>this.pollProgress(id,version),2500);
  },
  async frame(step,version){
   const id=this.selectedId,cache=frames;
   if(!cache.has(step)){
    const pending=this.blind
     ?request('/'+id+'/steps/'+step+'/response',{},this.base).then(r=>r.observation.sources.map(s=>({
       ...s,id:step+'-'+s.number,display_name:'#'+s.number
      })))
     :request('/'+id+'/frames/'+step).then(stars=>stars.map(s=>({
       id:s.ref,display_name:s.name,az_deg:s.az,alt_deg:s.alt,mag_g:s.mag,number:s.number,...s.details
      })));
    cache.set(step,pending.catch(e=>{cache.delete(step);throw e;}));
   }
   const rows=await cache.get(step);if(ticket!==version)return null;
   if(cache.size>6)cache.delete(cache.keys().next().value);
   viewer.set('sky',rows,null,null,true,'bary');return rows;
  },
  refLabel(ref){return '第 '+ref.step+' 步 #'+ref.number+(this.blind?'':' · '+ref.name);},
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
    for(const ref of event.references){
     await this.reference(ref,v);if(v!==ticket)return;
     if(event.type==='observation'||ref!==event.references[event.references.length-1])await sleep(800);
     if(v!==ticket)return;
    }
    if(event.type==='observation'||!event.references.length){
     const scene=this.data.steps.slice(0,i+1).reverse().find(s=>s.type==='observation');
     if(scene){
      if(!await this.frame(scene.step,v))return;
      viewer.selectedId=null;viewer.queryCone=scene;this.hudName='';
      this.caption='第 '+scene.step+' 步 '+(scene.band?scene.band+' 波段　':'观测天区　')+(scene.exposureSeconds!=null?scene.exposureSeconds+' 秒　':'')+scene.count+' 个源';
      await slew(viewer,scene.az,scene.alt,Math.max(8,Math.min(130,scene.radius*2.6)),v);
     }else{viewer.selectedId=null;viewer.queryCone=null;viewer.set('sky',[],null,null,true,'bary');this.caption='尚无观测';}
    }
    if(this.playing&&ticket===v){
     if(i+1<this.data.steps.length)advance=setTimeout(()=>this.show(i+1),2100);
     else this.playing=false;
    }
   }catch(e){if(ticket===v){this.error=e.message;this.stop();}}
  },
  togglePlay(){if(this.playing){this.stop();return;}this.playing=true;this.show(this.index+1>=this.data.steps.length?0:this.index);},
  described(){const e=this.current;return e?[['地表移动',e.move&&('方位角 '+e.move.bearingDeg+'° · '+e.move.distanceKm+' km')],['假设或目的',e.thought],['选择理由',e.reason],[this.kind(e.type)==='观测'?'观测备注':this.kind(e.type),e.text]].filter(x=>x[1]):[];},
  async manageWorld(){
   try{
    const r=await fetch('/api/admin/archives/'+this.selectedId+'/world',{method:'POST'});
    if(!r.ok)throw Error('无法打开管理台');
    localStorage.setItem('astro-observatory-session-v1',JSON.stringify({keys:await r.json(),t:this.current?.t||0,lat:this.current?.lat||0,lon:this.current?.lon||0}));
    location.assign('/');
   }catch(e){this.error=e.message;}
  },
  async toggleArchive(){const id=this.selectedId;try{const r=await request('/'+id,{method:'PATCH',headers:{'Content-Type':'application/json'},body:JSON.stringify({archived:!this.data.archived})});if(id===this.selectedId)this.data.archived=r.archived;await this.list();}catch(e){this.error=e.message;}},
  editIdentity(){
   if(personal || !this.data)return;
   this.identityDraft={model:this.data.model,harness:this.data.harness,saving:false,error:''};
   this.$nextTick(()=>this.$refs.modelInput?.focus());
  },
  async saveIdentity(){
   const draft=this.identityDraft,id=this.selectedId;
   if(personal || !draft || draft.saving || !this.data)return;
   const changes={};
   for(const key of ['model','harness']){
    const value=draft[key].trim();
    if(!value){draft.error='模型名和 Harness 名不能为空';return;}
    if(value!==this.data[key])changes[key]=value;
   }
   if(!Object.keys(changes).length){this.identityDraft=null;return;}
   draft.saving=true;draft.error='';
   try{
    const saved=await request('/'+id+'/identity',{method:'PATCH',headers:{'Content-Type':'application/json'},body:JSON.stringify(changes)});
    if(this.selectedId===id && this.data)Object.assign(this.data,saved);
    if(this.identityDraft===draft)this.identityDraft=null;
    await this.list();
   }catch(e){draft.error=e.message;}finally{draft.saving=false;}
  },
  async loadVoices(changed){
   if(this.blind || !this.videoDraft)return;
   const provider=this.videoDraft.provider,id=this.selectedId,v=++voiceVersion;
   this.voices=null;this.voiceLoading=true;
   if(changed){
    this.videoDraft.preset='';this.ttsKey='';this.ttsNotice='';
    this.ttsAddress=this.ttsConfig?.endpoints[provider]||'';
   }
   try{
    const choices=await request('/'+id+'/voices?'+new URLSearchParams({provider}));
    if(v!==voiceVersion)return;
    this.voices=choices;
    if(choices.available && !choices.presets.includes(this.videoDraft.preset))this.videoDraft.preset=choices.presets[0]||'';
   }catch(e){if(v===voiceVersion)this.voices={available:false,presets:[],message:e.message};}
   finally{if(v===voiceVersion)this.voiceLoading=false;}
  },
  async loadTtsConfig(){
   if(personal)return;
   try{
    this.ttsConfig=await request('',{},'/api/admin/tts');
    this.ttsAddress=this.ttsConfig.endpoints[this.videoDraft?.provider]||'';
   }catch(e){this.ttsNotice=e.message;}
  },
  async saveTts(action,form){
   if(personal || this.ttsBusy || !this.videoDraft)return;
   const provider=this.videoDraft.provider,id=this.selectedId;
   this.ttsBusy=true;this.ttsNotice='';
   try{
    if(action==='voice'){
     const body=new FormData(form);body.set('provider',provider);
     const r=await fetch('/api/admin/tts/voices',{method:'POST',body});
     if(!r.ok)throw Error((await r.json()).error||'导入音色失败');
     form.reset();
    }else{
     const body=action==='key'?{key:this.ttsKey}:{provider,endpoint:this.ttsAddress};
     await request(action==='key'?'/cloud-key':'/server',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)},'/api/admin/tts');
    }
    if(this.selectedId!==id || this.videoDraft?.provider!==provider)return;
    this.ttsKey='';this.ttsNotice=action==='voice'?'音色已导入':'配置已保存';
    await this.loadTtsConfig();await this.loadVoices(false);
   }catch(e){if(this.selectedId===id && this.videoDraft?.provider===provider)this.ttsNotice=e.message;}
   finally{this.ttsBusy=false;}
  },
  get videoPending(){return this.videoSubmitting || ['queued','rendering'].includes(this.video.status);},
  async pollVideo(id){
   if(this.blind || this.tab!=='video' || this.selectedId!==id)return;
   const version=++videoVersion;
   clearTimeout(videoTimer);
   try{const job=await request('/'+id+'/video');if(version!==videoVersion)return;
    this.video=job;
    this.videoError='';
    const initial=!this.videoDraft || this.videoDraft.provider!==job.settings.provider && ['queued','rendering'].includes(job.status);
    if(!this.videoDraft || ['queued','rendering'].includes(job.status))this.videoDraft={...job.settings};
    if(initial)this.loadVoices(false);
    if(job.bytes>0 && (!this.movieUrl || job.status==='ready')){
     const revision=(job.status==='ready'?'':'previous-')+job.queuedAt;
     const url='/api/archives/'+id+'/movie?v='+encodeURIComponent(revision);
     if(this.movieUrl!==url){this.movieUrl=url;this.$refs.movie.src=url;}
    }
    if(['queued','rendering'].includes(job.status))videoTimer=setTimeout(()=>this.pollVideo(id),2200);
   }catch(e){if(version===videoVersion)this.videoError=e.message;}
  },
  async videoStart(){
   if(this.blind || this.tab!=='video' || !this.data?.finished || !this.videoDraft || this.videoPending)return;
   const id=this.selectedId,version=openVersion;
   this.videoSubmitting=true;this.videoError='';videoVersion++;clearTimeout(videoTimer);
   try{
    const job=await request('/'+id+'/video'+(this.video.status==='ready'?'?regenerate=true':''),{
     method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(this.videoDraft)
    });
    if(version!==openVersion)return;
    this.video=job;this.videoDraft={...job.settings};
    await this.pollVideo(id);
   }catch(e){if(version===openVersion)this.videoError=e.message;}
   finally{if(version===openVersion)this.videoSubmitting=false;}
  },
  videoMessage(){return ({none:this.data?.finished?'尚未生成视频':'运行结束后可生成视频',queued:'已排队',rendering:'正在生成配音及画面',failed:this.video.error,ready:'已就绪 · '+(this.video.bytes/1048576).toFixed(1)+' MiB'})[this.video.status]||'';}
 }));
});
