document.addEventListener('alpine:init',()=>{
 // Each set of controls binds to its existing controller without creating another Alpine component.
 Alpine.directive('sky-controls',(element,{expression},{evaluate,cleanup})=>{
  cleanup(Alpine.addScopeToNode(element,evaluate(expression)));
 }).before('bind');
 Alpine.data('skyPage',()=>{
  let managementRequest,viewer,shown=null,pending=false,closed=false;
  const title=document.title, saved='astro-watch-switch';
  const watchPath=()=>location.pathname.replace(/\/$/,'').endsWith('/watch');
  const linkedObserver=()=>new URLSearchParams(location.search).get('from')==='watch';
  const urlFor=god=>new URL(god?'watch':'observe?from=watch',location.href);
  function savedView(){
   try{return JSON.parse(sessionStorage.getItem(saved)||'null');}catch{return null;}
  }
  return {
   watch:spectatorSky(),observer:observerSky(),tools:null,toolsError:'',god:watchPath(),canWatch:false,admin:false,switching:true,error:'',
   get sky(){return this.god?this.watch:this.observer;},
   get heading(){
    if(this.god && this.watch.mode==='galaxy')return '银道巡览';
    if(this.god)return this.watch.run?'实时观测':this.watch.station?this.watch.station+'星空':'正在载入星空';
    return this.observer.stationLabel==='地球'?'地球星空':'地面天球';
   },
   get hudName(){return this.sky.hudName;},
   get hudReadings(){return this.sky.hudReadings;},
   get hudExtras(){return this.sky.hudExtras;},
   get hudNote(){return this.sky.hudNote;},
   async init(){
    try{
     const {Viewer}=await import('/viewer.js');
     viewer=new Viewer(this.$refs.stage,this.$refs.sky,this.$refs.three,this.$refs.labels,{
      hud:value=>{this.sky.hud=value;},
      pick:point=>{if(!this.switching)this.sky.pick(this.god?point.id:point.row,false);},
      focus:key=>{if(this.god){this.watch.focus=key;this.watch.draw();}}
     });
     this.switching=false;await this.applyRoute();
     const url=new URL(location.href), old=url.searchParams.get('manage');
     const archive=url.searchParams.get('archive');
     if(archive||old){
      const source=archive?{type:'archive',id:archive}:{type:old,id:url.searchParams.get('id')};
      for(const key of ['archive','manage','id','lat','lon','t'])url.searchParams.delete(key);
      history.replaceState(null,'',url);
      if(this.admin && this.god)await this.openTools(source);
     }
    }catch(e){this.error=e.message;this.switching=false;}
   },
   async openTools(source){
    if(!this.admin||!this.god||this.switching||this.$refs.management.open)return;
    source=source||(this.watch.gameId?{type:'game',id:this.watch.gameId}:{type:'earth'});
    const request=new AbortController();
    managementRequest=request;
    this.toolsError='';this.$refs.management.showModal();
    try{
     const {managementTools}=await import('/management-tools.js');
     if(request.signal.aborted)return;
     this.tools=managementTools(request.signal,async game=>{
      this.closeTools(true);
      await this.watch.selectOpenedGame(game);
     });
     await this.tools.load(source);
    }catch(e){if(!request.signal.aborted)this.toolsError=e.message;}
   },
   closeTools(saved=false){
    if(this.tools?.submitting&&!saved)return;
    managementRequest?.abort();this.$refs.management.close();this.tools=null;
   },
   togglePerspective(){
    if(this.switching||!this.canWatch)return;
    history.pushState(null,'',urlFor(!this.god));return this.applyRoute();
   },
   rememberView(){
    if(shown===null||!this.canWatch)return null;
    const view=this.sky.viewContext();
    if(view)sessionStorage.setItem(saved,JSON.stringify(view));
    return view;
   },
   async applyRoute(){
    if(!viewer||closed)return;
    if(this.switching){pending=true;return;}
    this.switching=true;
    try{
     do{
      pending=false;
      let god=watchPath();
      if(shown===god)continue;
      if(!god && viewer.godView){viewer.godView=false;viewer.draw();}
      if(this.$refs.management.open)this.closeTools(true);
      const response=await fetch('/api/account/session',{cache:'no-store'});
      if(!response.ok)throw Error('无法确认当前视角权限');
      const identity=await response.json();
      this.canWatch=identity.loggedIn===true;this.admin=identity.admin===true;
      if(closed)return;
      const handoff=this.rememberView();
      // Keep the last frame visible while loading, but stop its stream and clock.
      if(shown!==null)this.sky.pause();
      if(god&&!this.canWatch){
       god=false;history.replaceState(null,'',new URL('observe',location.href));
      }
      const wantsContext=god||linkedObserver();
      const context=this.canWatch && wantsContext
       ? handoff || ((linkedObserver() || new URLSearchParams(location.search).has('resume'))?savedView():null)
       : null;
      this.error='';
      const next=god?this.watch:this.observer;
      if(shown===null && context){
       viewer.fov=context.fov;viewer.pointAt(context.az,context.alt);
      }
      viewer.godView=god && this.canWatch;
      await next.enter(viewer,context);
      if(closed)return;
      this.god=god;shown=god;
      viewer.draw();
      document.title=title+' · '+(god?'观众直播':'观测者视图');
      if(god&&new URLSearchParams(location.search).has('resume'))history.replaceState(null,'',urlFor(true));
     }while(pending||shown!==watchPath());
    }catch(e){this.error=e.message;}
    finally{this.switching=false;}
   },
   destroy(){closed=true;managementRequest?.abort();this.watch.pause();this.observer.pause();viewer?.resize.disconnect();}
  };
 });
});
