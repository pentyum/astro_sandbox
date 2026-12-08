// Orthographic surface view. The camera turns in presentation time; the lights belong to the recorded simulation time.
(() => {
 const rad=Math.PI/180, turn=2*Math.PI;
 const activities={observation:"观测",rented_exposure:"租入曝光",opening:'开局',survey:'便携勘测',build_site:'建立台址',equip:'更换设备',exposure:'台址曝光',note:'笔记',conclusion:'阶段结论',final:'最终结论',game_end:'对局结束'};
 function xyz(lat,lon){
  const a=lat*rad,b=lon*rad;
  return [Math.cos(a)*Math.cos(b),Math.cos(a)*Math.sin(b),Math.sin(a)];
 }
 const dot=(a,b)=>a[0]*b[0]+a[1]*b[1]+a[2]*b[2];
 const cross=(a,b)=>[a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]];
 const unit=v=>{const length=Math.hypot(...v);return v.map(x=>x/length);};
 function smooth(t){t=Math.max(0,Math.min(1,t));return t*t*(3-2*t);}
 function overview(angle){
  const a=angle*rad,front=xyz(14,angle),right=[-Math.sin(a),Math.cos(a),0];
  return {front,right,up:cross(front,right)};
 }
 function rotate(v,axis,angle){
  const c=Math.cos(angle),s=Math.sin(angle),w=cross(axis,v),d=dot(axis,v)*(1-c);
  return v.map((x,i)=>x*c+w[i]*s+axis[i]*d);
 }
 // Swing the sightline over the shortest arc, then align the screen axes about it.
 function turnView(from,to,t){
  if(t<=0)return from;if(t>=1)return to;
  const arc=cross(from.front,to.front),length=Math.hypot(...arc);
  const axis=length>1e-10?unit(arc):from.up,angle=Math.atan2(length,dot(from.front,to.front));
  const endRight=rotate(from.right,axis,angle);
  const roll=Math.atan2(dot(to.front,cross(endRight,to.right)),dot(endRight,to.right));
  const front=rotate(from.front,axis,t*angle);
  const right=rotate(rotate(from.right,axis,t*angle),front,t*roll);
  return {front,right,up:cross(front,right)};
 }
 function surfaceRoute(journey){
  const {u,v,shape}=journey.track,axes=[1,shape.bKm/shape.aKm,shape.cKm/shape.aKm];
  const origin=[u.x,u.y,u.z],tangent=[v.x,v.y,v.z],pole=cross(origin,tangent);
  const vector=t=>origin.map((x,i)=>x*Math.cos(t)+tangent[i]*Math.sin(t));
  const normal=t=>unit(vector(t).map((x,i)=>x/axes[i]));
  const span=Math.min(turn,journey.travelAngle);
  const segments=Math.max(4,Math.ceil(span/(2*rad)));
  const path=Array.from({length:segments+1},(_,i)=>normal(span*i/segments));
  return {journey,span,path,normal,focus(phase){
   const w=vector(phase);
   // Looking just above the plane of travel gives the arc depth while keeping east/west and polar routes equally legible.
   const front=unit(w.map((x,i)=>axes[i]*(x+.15*pole[i])));
   const along=vector(phase+Math.PI/2).map((x,i)=>axes[i]*x);
   const up=unit(cross(front,along));
   return {view:{front,right:cross(up,front),up},anchor:normal(phase)};
  }};
 }
 function journeyPose(route,now,clock,overviewAngle){
  const {first,depart,arrive,last}=clock;
  const progress=smooth((now-depart)/(arrive-depart));
  const {travelAngle,finalPhase,start,end}=route.journey;
  const phase=progress===1?finalPhase:(travelAngle*progress)%turn;
  const endArc=finalPhase>Math.PI?finalPhase-turn:finalPhase;
  let center=endArc/2;
  if(travelAngle>Math.PI*.8){
   // For long arcs and whole laps, follow the traveller between the two endpoint overviews.
   center=phase+center*(smooth(1-travelAngle*progress/(Math.PI/3))-smooth(1-travelAngle*(1-progress)/(Math.PI/3)));
  }
  const focus=route.focus(center);
  const entering=now<depart,leaving=now>arrive;
  const amount=entering?smooth((now-first)/(depart-first)):leaving?1-smooth((now-arrive)/(last-arrive)):1;
  const view=entering?turnView(overview(overviewAngle),focus.view,amount):
             leaving?turnView(focus.view,overview(overviewAngle),1-amount):focus.view;
  const scale=Math.max(1,Math.min(8,.8/route.span))**amount;
  const n=route.normal(phase);
  const site=progress===0?[start.lat,start.lon]:progress===1?[end.lat,end.lon]:
             [Math.atan2(n[2],Math.hypot(n[0],n[1]))/rad,Math.atan2(n[1],n[0])/rad];
  return {view,scale,anchor:focus.anchor,amount,progress,site,route};
 }
 function drawRoute(g,project,pose){
  const {route,progress,amount}=pose,points=route.path.map(project);
  const travelled=Math.min(route.span,route.journey.travelAngle*progress),last=points.length-1;
  function trace(to,color,dashed){
   const index=to/route.span*last;
   g.beginPath();let pen=false;
   for(let i=0;i<Math.ceil(index);i++){
    const a=points[i],b=i+1<=index?points[i+1]:project(route.normal(to));
    if(a[2]<=0&&b[2]<=0){pen=false;continue;}
    const edge=a[2]/(a[2]-b[2]);
    const cut=(k)=>a[k]+(b[k]-a[k])*edge;
    if(!pen)g.moveTo(a[2]>=0?a[0]:cut(0),a[2]>=0?a[1]:cut(1));
    g.lineTo(b[2]>=0?b[0]:cut(0),b[2]>=0?b[1]:cut(1));pen=b[2]>=0;
   }
   g.strokeStyle=color;g.lineWidth=dashed?2:2.8;g.setLineDash(dashed?[4,3]:[]);g.stroke();
  }
  g.save();g.globalAlpha=amount;g.lineJoin='round';
  trace(route.span,'#a7ede4',true);trace(travelled,'#ffdf63',false);g.setLineDash([]);
  const start=points[0];
  if(start[2]>=0){
   g.beginPath();g.arc(start[0],start[1],3,0,turn);g.fillStyle='#15212c';g.fill();
   g.strokeStyle='#a7ede4';g.lineWidth=1.5;g.stroke();
  }
  function arrow(phase,color,tip){
   const [x,y,z]=project(route.normal(phase)),ahead=project(route.normal(phase+.001));
   if(z<0)return;
   g.save();g.translate(x,y);g.rotate(Math.atan2(ahead[1]-y,ahead[0]-x));
   g.beginPath();
   if(tip){
    g.moveTo(0,0);g.lineTo(-9,-4.5);g.lineTo(-7,0);g.lineTo(-9,4.5);g.closePath();
    g.strokeStyle='#15212c';g.lineWidth=2.5;g.stroke();g.fillStyle=color;g.fill();
   }else{
    g.moveTo(-4,-3.5);g.lineTo(1,0);g.lineTo(-4,3.5);
    g.strokeStyle='#15212c';g.lineWidth=4;g.stroke();g.strokeStyle=color;g.lineWidth=2;g.stroke();
   }
   g.restore();
  }
  const arrows=Math.max(1,Math.ceil(route.span/(Math.PI/3)));
  for(let i=0;i<arrows;i++){
   const phase=route.span*(i+.42)/arrows;
   arrow(phase,phase<=travelled?'#ffdf63':'#a7ede4',false);
  }
  arrow(route.journey.finalPhase,progress>=1?'#ffdf63':'#a7ede4',true);
  g.restore();
 }
 const mesh=[];
 for(let lat=-60;lat<=60;lat+=30)mesh.push(Array.from({length:121},(_,i)=>xyz(lat,i*3)));
 for(let lon=0;lon<360;lon+=30)mesh.push(Array.from({length:61},(_,i)=>xyz(-90+i*3,lon)));
 // Positions are indexed by replay step, including when the simulation clock holds steady.
 function playersAt(tracks,step){
  return tracks.map(({playerNumber,positions})=>{
   let lo=0,hi=positions.length;
   while(lo+1<hi){
    const mid=Math.floor((lo+hi)/2);
    if(positions[mid].step<=step)lo=mid;else hi=mid;
   }
   return {...positions[lo],label:playerNumber==null?'当前位置':String(playerNumber)};
  });
 }
 function draw(canvas,sites,m,angle,shape,classic=false,players=[],travel=null,pose=null){
  const g=canvas.getContext('2d'),size=canvas.width,c=size/2,baseRadius=size*.446,r=baseRadius*(pose?.scale??1);
  const {front:look,right,up}=pose?.view??overview(angle);
  const axes=shape?[1,shape.bKm/shape.aKm,shape.cKm/shape.aKm]:[1,1,1];
  const stretch=v=>v.map((x,i)=>x*axes[i]),unscale=v=>v.map((x,i)=>x/axes[i]);
  const rowX=stretch(right),rowY=stretch(up).map(x=>-x),ex=unit(rowX);
  const xx=Math.hypot(...rowX),yx=dot(rowY,ex),rest=rowY.map((v,i)=>v-yx*ex[i]),yy=Math.hypot(...rest),ey=unit(rest);
  const front=unit(unscale(look));
  const camera=u=>{
   const depth=dot(front,u);
   return [dot(ex,u),dot(ey,u),Math.abs(depth)<1e-12?0:depth];
  };
  const station=n=>camera(unit(stretch(n)));
  const [ax,ay]=pose?station(pose.anchor):[0,0];
  const cx=c-(r-baseRadius)*xx*ax,cy=c-(r-baseRadius)*(yx*ax+yy*ay);
  const project=n=>{const [x,y,z]=station(n);return [cx+r*xx*x,cy+r*(yx*x+yy*y),z];};
  g.clearRect(0,0,size,size);
  g.save();g.translate(cx,cy);g.scale(r,r);g.transform(xx,yx,0,yy,0,0);
  function circle(){g.beginPath();g.arc(0,0,1,0,turn);}
  circle();g.fillStyle='#15212c';g.fill();g.save();g.clip();
  // Project the illuminated hemisphere and its great-circle terminator. Each parent star has its own hemisphere.
  for(const light of m.lights){
   const [x,y,z]=camera(unit(unscale([light.x,light.y,light.z])));
   g.save();g.rotate(Math.atan2(y,x));
   g.beginPath();g.arc(0,0,1,-Math.PI/2,Math.PI/2);
   for(let i=0;i<=72;i++){
    const t=Math.PI/2-i*Math.PI/72;g.lineTo(-z*Math.cos(t),Math.sin(t));
   }
   g.closePath();g.fillStyle='rgba(160,150,86,.42)';g.fill();
   g.beginPath();
   for(let i=0;i<=72;i++){
    const t=Math.PI/2-i*Math.PI/72,x=-z*Math.cos(t),y=Math.sin(t);
    if(i)g.lineTo(x,y);else g.moveTo(x,y);
   }
   g.lineWidth=1.6/r;g.strokeStyle='#f2df97';g.stroke();g.restore();
  }
  function grid(points){
   g.beginPath();let pen=false;
   for(const p of points){const [x,y,z]=station(p);if(z>=0){if(pen)g.lineTo(x,y);else g.moveTo(x,y);}pen=z>=0;}
   g.stroke();
  }
  g.lineWidth=.7/r;g.strokeStyle='rgba(197,222,225,.32)';
  for(const line of mesh)grid(line);
  g.restore();circle();g.lineWidth=1.35/r;g.strokeStyle='#829ca3';g.stroke();g.restore();
  if(pose && pose.amount>0)drawRoute(g,project,pose);
  const points=sites.filter(s=>s.builtAt<=m.step).map(s=>({position:station(xyz(s.lat,s.lon)),
   text:s.label||'#'+s.id,active:s.id===m.siteId}));
  if((classic || m.pointLabel) && m.lat!=null && m.lon!=null)
   points.push({position:station(xyz(m.lat,m.lon)),text:m.pointLabel||'当前位置',active:true});
  for(const p of players){
   const location=travel && p.step===m.step?xyz(travel[0],travel[1]):xyz(p.lat,p.lon);
   points.push({position:station(location),text:p.label,player:true});
  }
  // Distant sites remain locatable as hollow markers. Paint front sites last at conjunction.
  points.sort((a,b)=>a.position[2]-b.position[2]);
  const labels=[];
  for(const {position:[x,y,z],text,active,player} of points){
   const px=cx+r*xx*x,py=cy+r*(yx*x+yy*y),dot=player?6:active?5:3.4,color=player?'#fff2a6':active?'#ffea72':'#9de9e0';
   if(px<0||px>size||py<0||py>size)continue;
   g.save();g.globalAlpha=z<0?.72:1;g.beginPath();
   if(player){
    g.moveTo(px,py-2*dot);g.lineTo(px+dot,py-dot);g.lineTo(px,py);g.lineTo(px-dot,py-dot);g.closePath();
   }else g.arc(px,py,dot,0,turn);
   g.strokeStyle=z<0?color:'#111b22';g.lineWidth=z<0?1.5:2;
   if(z>=0){g.fillStyle=color;g.fill();}g.stroke();
   const fs=Math.max(11,size*.052);
   g.font='bold '+fs+'px sans-serif';g.textAlign='left';g.lineWidth=3;g.strokeStyle='#111b22';g.fillStyle=color;
   const width=g.measureText(text).width;
   const left=px-7-width,right=px+7;
   const useLeft=player?left>=2:right+width>size-2;
   const x0=Math.max(2,Math.min(size-width-2,useLeft?left:right));
   let y0=Math.max(fs+2,Math.min(size-3,py-(player?dot:4)-(pose?5*pose.amount:0)));
   // Co-located sites are common at the shared starting point. Keep their owner labels on separate lines.
   if(points.length>1){
    const fits=y=>y>=fs+2 && y<=size-3 && !labels.some(b=>x0<b.right+2 && x0+width>b.left-2 && Math.abs(y-b.y)<fs+3);
    for(let offset=1;!fits(y0)&&offset<=Math.ceil(size/(fs+3));offset++){
     const up=y0-offset*(fs+3),down=y0+offset*(fs+3);
     if(fits(up)){y0=up;break;}
     if(fits(down)){y0=down;break;}
    }
    labels.push({left:x0,right:x0+width,y:y0});
   }
   g.strokeText(text,x0,y0);g.fillText(text,x0,y0);g.restore();
  }
 }
 // The MP4 encoder requests small batches; never send the full sky or the full ledger per frame.
 function movie(size){
  const canvas=document.createElement('canvas');canvas.width=canvas.height=size;
  let film,stepKey,route;
  return {load(data){film=data;stepKey=null;},frames(step,start,n,fps,moving,positions,clock,spinOffset=0){
   if(stepKey!==step){stepKey=step;route=film.journeys?.[step]?surfaceRoute(film.journeys[step]):null;}
   const players=playersAt(film.players||[],step);
   const images=[],m=moving?{...film.moments[step],activity:"movement"}:film.moments[step];
   const angle=frame=>film.initialLon+5*(frame-spinOffset)/fps;
   for(let i=0;i<n;i++){
    const frame=start+i;
    const pose=clock&&route?journeyPose(route,frame,clock,angle(clock.first)):null;
    const travel=pose?.site??positions?.[i];
    const point=travel?{...m,lat:travel[0],lon:travel[1]}:m;
    draw(canvas,film.sites,point,angle(frame),film.shape,film.classic,players,travel,pose);
    images.push(canvas.toDataURL('image/png').split(',')[1]);
   }
   return images;
  }};
 }
 globalThis.SiteGlobe={draw,movie};
 class SiteFilmBoard extends HTMLElement {
  connectedCallback(){
   this.canvas=this.querySelector('canvas');this.slider=this.querySelector('input');this.angle=0;
   if(this.slider)this.slider.oninput=()=>this.show(Number(this.slider.value));
   if(this.slider)this.querySelector('[data-prev]').onclick=()=>this.show(this.i-1);
   if(this.slider)this.querySelector('[data-next]').onclick=()=>this.show(this.i+1);
   this.observer=new IntersectionObserver(([entry])=>{this.visible=entry.isIntersecting;this.animate();});
   this.observer.observe(this);
  }
  disconnectedCallback(){this.cancelMovement();this.observer?.disconnect();cancelAnimationFrame(this.frame);this.frame=0;}
  configure(film,index){
   if(!film)return;
   if(film===this.film){if(index!=null&&index!==this.i)this.show(index);return;}
   this.cancelMovement();this.film=film;if(this.slider)this.slider.max=film.moments.length-1;const selected=index??film.moments.length-1;this.angle=film.moments[selected]?.lon??film.initialLon;this.show(selected);
  }
  animate(){
   cancelAnimationFrame(this.frame);this.frame=0;
   if(!this.visible||!this.isConnected||!this.film)return;
   let previous=null;
   const tick=t=>{
    if(previous!==null && !this.motion)this.angle=(this.angle+Math.min(t-previous,100)*.005)%360;
    previous=t;this.paint();this.frame=requestAnimationFrame(tick);
   };
   this.frame=requestAnimationFrame(tick);
  }
  playMovement(step){
   const journey=this.film?.journeys?.[step];
   if(!journey)return;
   this.show(step);
   const route=surfaceRoute(journey),start=performance.now(),turnMs=900;
   const travelMs=2000+1500*Math.min(1,route.span/Math.PI);
   const clock={first:0,depart:turnMs,arrive:turnMs+travelMs,last:2*turnMs+travelMs};
   return new Promise(done=>{
    this.motion={route,start,clock,angle:this.angle,done};
    this.motion.timer=setTimeout(()=>this.cancelMovement(),clock.last);
    this.paint();
   });
  }
  cancelMovement(){
   const motion=this.motion;if(!motion)return;
   clearTimeout(motion.timer);this.motion=null;
   motion.done();
   if(this.isConnected && this.film.classic){
    const m=this.film.moments[this.i];
    this.querySelector('[data-count]').textContent='观测站　'+m.lat.toFixed(2)+'°, '+m.lon.toFixed(2)+'°';
   }
   if(this.isConnected)this.paint();
  }
  paint(){
   const film=this.film,m=film.moments[this.i],motion=this.motion;
   const pose=motion?journeyPose(motion.route,performance.now()-motion.start,motion.clock,motion.angle):null;
   const point=pose?{...m,activity:'movement',lat:pose.site[0],lon:pose.site[1]}:m;
   draw(this.canvas,film.sites,point,this.angle,film.shape,film.classic,this.players,pose?.site,pose);
   if(film.classic && pose)this.querySelector('[data-count]').textContent='观测站　'+pose.site[0].toFixed(2)+'°, '+pose.site[1].toFixed(2)+'°';
  }
  show(index){
   this.cancelMovement();
   const f=this.film;if(!f)return;
   this.i=Math.max(0,Math.min(index,f.moments.length-1));if(this.slider)this.slider.value=this.i;
   const m=f.moments[this.i];this.players=playersAt(f.players||[],m.step);
   const sites=f.sites.filter(s=>s.builtAt<=m.step);
   if(this.slider){
   this.querySelector('[data-prev]').disabled=this.i===0;this.querySelector('[data-next]').disabled=this.i===Number(this.slider.max);
   this.querySelector('[data-clock]').textContent=(m.step?'第 '+m.step+' 步 · '+(activities[m.activity]||'对局事件'):'开局')+' · '+(f.classic?formatObservationTime(m.t):formatScheduleTime(m.t));
   const seeing=this.querySelector('[data-seeing]');
   seeing.hidden=m.step===0 || m.seeing==null;
   seeing.textContent=seeing.hidden?'':'台址视宁度 '+formatSeeing(m.seeing);
   this.querySelector('[data-cost]').textContent=m.cost??'—';
   this.querySelector('[data-spent]').textContent=m.spent;
   this.querySelector('[data-balance]').textContent=m.balance??'无限';
   }
   const list=this.querySelector('ul');list.replaceChildren();
   for(const s of sites){
    const h=s.history.findLast(item=>item.step<=m.step);
    const li=document.createElement('li');li.classList.toggle('selected',m.siteId===s.id);
    li.textContent=(s.label||'#'+s.id)+'　'+h.telescope+'　'+s.lat.toFixed(2)+'°, '+s.lon.toFixed(2)+'°　'+(h.availableAt>m.t?'曝光中':'空闲');
    list.append(li);
   }
   this.querySelector('[data-count]').textContent=f.classic?'观测站　'+m.lat?.toFixed(2)+'°, '+m.lon?.toFixed(2)+'°':sites.length?'已建台址 · '+sites.length:'尚未建立台址';
   this.paint();if(this.visible&&!this.frame)this.animate();
  }
 }
 customElements.define('site-film-board',SiteFilmBoard);
})();
