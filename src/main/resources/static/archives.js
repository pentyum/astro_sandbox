window.addEventListener('pageshow',event=>{if(event.persisted)location.reload();});
document.addEventListener('alpine:init',()=>{
 const personal=location.pathname==='/replay';
 let viewer,frames=new Map(),ticket=0,listVersion=0,videoTimer,advance;
 const sleep=ms=>new Promise(resolve=>setTimeout(resolve,ms));
 const kinds={observation:'观测',note:'操作笔记',conclusion:'阶段结论',final:'最终结论'};
 async function request(path,options={}){
  const r=await fetch('/api/archives'+path,{credentials:'same-origin',cache:'no-store',...options});
  if(r.status===401){location.replace(personal?'/spectator/login?next=replay':'/login');throw Error('需要重新验证身份');}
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
  personal,q:'',filter:'all',page:0,more:false,runs:[],selectedId:'',data:null,current:null,index:-1,hud:'',caption:'',error:'',playing:false,video:{status:'none'},
  async init(){
   try{const {Viewer}=await import('/viewer.js');
    viewer=new Viewer(this.$refs.stage,this.$refs.sky,this.$refs.three,this.$refs.labels,{hud:v=>this.hud=v,focus:()=>{},pick:p=>{viewer.selectedId=p.id;this.caption=p.name;viewer.draw();}});
    let id;
    if(personal){
     const r=await fetch('/api/replay/self',{cache:'no-store'});
     if(r.status===401){location.replace('/spectator/login?next=replay');return;}
     id=(await r.json()).runId;
     if(!id){location.replace('/replay-key');return;}
    }else{
     await this.list();id=new URLSearchParams(location.search).get('run')||this.runs[0]?.id;
    }
    if(id)await this.open(id);
   }catch(e){this.error=e.message;}
  },
  destroy(){ticket++;clearTimeout(videoTimer);clearTimeout(advance);viewer?.resize.disconnect();},
  kind(k){return kinds[k]||k;},
  async list(){
   const v=++listVersion;
   try{const r=await request('?'+new URLSearchParams({q:this.q,filter:this.filter,page:this.page}));
    if(v===listVersion){this.runs=r.items;this.more=r.more;}
   }catch(e){if(v===listVersion)this.error=e.message;}
  },
  async reload(){if(!personal)await this.list();if(this.selectedId)await this.open(this.selectedId,this.index);},
  stop(){this.playing=false;ticket++;clearTimeout(advance);},
  async open(id,initial=0){
   this.stop();const v=ticket;clearTimeout(videoTimer);frames=new Map();this.selectedId=id;this.data=null;this.current=null;this.error='';this.video={status:'none'};this.caption='';this.index=-1;
   if(this.$refs.movie){this.$refs.movie.removeAttribute('src');this.$refs.movie.load();}
   try{const a=await request('/'+encodeURIComponent(id));if(v!==ticket)return;
    this.data=a;if(!personal)history.replaceState(null,'','/archives?'+new URLSearchParams({run:id}));await this.$nextTick();
    this.pollVideo(id);
    if(a.steps.length)await this.show(Math.max(0,Math.min(initial,a.steps.length-1)));
    else{viewer.queryCone=null;viewer.selectedId=null;viewer.set('sky',[],null,null,true,'bary');this.caption='尚无观测';}
   }catch(e){if(id===this.selectedId)this.error=e.message;}
  },
  async frame(step,version){
   const id=this.selectedId,cache=frames;
   if(!cache.has(step))cache.set(step,request('/'+id+'/frames/'+step).then(stars=>stars.map(s=>({
    id:s.ref,display_name:s.name,az_deg:s.az,alt_deg:s.alt,mag_g:s.mag,number:s.number
   }))).catch(e=>{cache.delete(step);throw e;}));
   const rows=await cache.get(step);if(ticket!==version)return false;
   if(cache.size>6)cache.delete(cache.keys().next().value);
   viewer.set('sky',rows,null,null,true,'bary');return true;
  },
  async reference(ref,version){
   if(!await this.frame(ref.step,version))return;
   const original=this.data.steps.find(s=>s.step===ref.step);
   viewer.queryCone=original;viewer.selectedId=ref.ref;
   this.caption='第 '+ref.step+' 步 #'+ref.number+'　'+ref.name;
   await slew(viewer,ref.az,ref.alt,Math.min(48,viewer.fov),version);
  },
  async focusRef(ref){this.stop();try{await this.reference(ref,ticket);}catch(e){this.error=e.message;}},
  async jump(i){this.stop();await this.show(i);},
  async show(i){
   if(!this.data || i<0 || i>=this.data.steps.length)return;
   const v=++ticket,event=this.data.steps[i];this.index=i;this.current=event;this.error='';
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
      viewer.selectedId=null;viewer.queryCone=scene;
      this.caption='第 '+scene.step+' 步观测天区　'+scene.count+' 个源';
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
  described(){const e=this.current;return e?[['假设或目的',e.thought],['选择理由',e.reason],[this.kind(e.type)==='观测'?'观测备注':this.kind(e.type),e.text]].filter(x=>x[1]):[];},
  async manageWorld(){
   try{
    const r=await fetch('/api/admin/archives/'+this.selectedId+'/world',{method:'POST'});
    if(!r.ok)throw Error('无法打开管理台');
    localStorage.setItem('astro-observatory-session-v1',JSON.stringify({keys:await r.json(),t:this.current?.t||0,lat:this.current?.lat||0,lon:this.current?.lon||0}));
    location.assign('/');
   }catch(e){this.error=e.message;}
  },
  async toggleArchive(){const id=this.selectedId;try{const r=await request('/'+id,{method:'PATCH',headers:{'Content-Type':'application/json'},body:JSON.stringify({archived:!this.data.archived})});if(id===this.selectedId)this.data.archived=r.archived;await this.list();}catch(e){this.error=e.message;}},
  async pollVideo(id){
   clearTimeout(videoTimer);
   try{const job=await request('/'+id+'/video');if(id!==this.selectedId)return;
    this.video=job;
    if(job.status==='ready')this.$refs.movie.src='/api/archives/'+id+'/movie';
    if(['queued','rendering'].includes(job.status))videoTimer=setTimeout(()=>this.pollVideo(id),2200);
   }catch(e){if(id===this.selectedId)this.error=e.message;}
  },
  async videoStart(){const id=this.selectedId;try{await request('/'+id+'/video',{method:'POST'});if(id===this.selectedId)await this.pollVideo(id);}catch(e){this.error=e.message;}},
  videoMessage(){return ({none:this.data?.finished?'可生成完整运行的视频':'提交最终结论后可生成视频',queued:'已排队',rendering:'正在生成配音及画面',failed:this.video.error,ready:'已就绪 · '+(this.video.bytes/1048576).toFixed(1)+' MiB'})[this.video.status]||'';}
 }));
});
