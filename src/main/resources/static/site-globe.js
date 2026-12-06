// Orthographic surface view. The camera turns in presentation time; the lights belong to the recorded simulation time.
(() => {
 const rad=Math.PI/180, turn=2*Math.PI;
 const activities={opening:'开局',survey:'便携勘测',build_site:'建立台址',equip:'更换设备',exposure:'台址曝光',note:'笔记',conclusion:'阶段结论',final:'最终结论',game_end:'对局结束'};
 function xyz(lat,lon){
  const a=lat*rad,b=lon*rad;
  return [Math.cos(a)*Math.cos(b),Math.cos(a)*Math.sin(b),Math.sin(a)];
 }
 const mesh=[];
 for(let lat=-60;lat<=60;lat+=30)mesh.push(Array.from({length:121},(_,i)=>xyz(lat,i*3)));
 for(let lon=0;lon<360;lon+=30)mesh.push(Array.from({length:61},(_,i)=>xyz(-90+i*3,lon)));
 function draw(canvas,sites,m,angle,shape){
  const g=canvas.getContext('2d'),size=canvas.width,r=size*.446,c=size/2;
  const a=angle*rad,tilt=14*rad,ca=Math.cos(a),sa=Math.sin(a),ct=Math.cos(tilt),st=Math.sin(tilt);
  // Orthographic image of D*u. Work on the auxiliary sphere, then apply the two-dimensional affine map.
  const b=shape?shape.bKm/shape.aKm:1,h=shape?shape.cKm/shape.aKm:1;
  const dot=(u,v)=>u[0]*v[0]+u[1]*v[1]+u[2]*v[2];
  const unit=u=>{const n=Math.hypot(...u);return u.map(v=>v/n);};
  const rowX=[-sa,ca*b,0],rowY=[st*ca,st*sa*b,-ct*h],ex=unit(rowX);
  const xx=Math.hypot(...rowX),yx=dot(rowY,ex),rest=rowY.map((v,i)=>v-yx*ex[i]),yy=Math.hypot(...rest),ey=unit(rest);
  const front=unit([ct*ca,ct*sa/b,st/h]);
  const camera=u=>[dot(ex,u),dot(ey,u),dot(front,u)];
  const station=n=>camera(unit([n[0],b*n[1],h*n[2]]));
  g.clearRect(0,0,size,size);
  g.save();g.translate(c,c);g.scale(r,r);g.transform(xx,yx,0,yy,0,0);
  function circle(){g.beginPath();g.arc(0,0,1,0,turn);}
  circle();g.fillStyle='#15212c';g.fill();g.save();g.clip();
  // Project the illuminated hemisphere and its great-circle terminator. Each parent star has its own hemisphere.
  for(const light of m.lights){
   const [x,y,z]=camera(unit([light.x,light.y/b,light.z/h]));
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
  const points=sites.filter(s=>s.builtAt<=m.step).map(s=>({position:station(xyz(s.lat,s.lon)),
   text:'#'+s.id,active:s.id===m.siteId}));
  if(m.activity==='survey' && m.lat!=null && m.lon!=null)points.push({position:station(xyz(m.lat,m.lon)),text:'勘',active:true});
  // Distant sites remain locatable as hollow markers. Paint front sites last at conjunction.
  points.sort((a,b)=>a.position[2]-b.position[2]);
  for(const {position:[x,y,z],text,active} of points){
   const px=c+r*xx*x,py=c+r*(yx*x+yy*y),dot=active?5:3.4,color=active?'#ffea72':'#9de9e0';
   g.save();g.globalAlpha=z<0?.72:1;g.beginPath();g.arc(px,py,dot,0,turn);
   g.strokeStyle=z<0?color:'#111b22';g.lineWidth=z<0?1.5:2;
   if(z>=0){g.fillStyle=color;g.fill();}g.stroke();
   const fs=Math.max(11,size*.052),left=px>size*.78;
   g.font='bold '+fs+'px sans-serif';g.textAlign=left?'right':'left';g.lineWidth=3;g.strokeStyle='#111b22';g.fillStyle=color;
   g.strokeText(text,px+(left?-7:7),py-4);g.fillText(text,px+(left?-7:7),py-4);g.restore();
  }
 }
 // The MP4 encoder requests small batches; never send the full sky or the full ledger per frame.
 function movie(size){
  const canvas=document.createElement('canvas');canvas.width=canvas.height=size;
  let film;
  return {load(data){film=data;},frames(step,start,n,fps,moving){
   const images=[],m=moving?{...film.moments[step],activity:"movement"}:film.moments[step];
   for(let i=0;i<n;i++){
    draw(canvas,film.sites,m,film.initialLon+5*(start+i)/fps,film.shape);
    images.push(canvas.toDataURL('image/png').split(',')[1]);
   }
   return images;
  }};
 }
 globalThis.SiteGlobe={draw,movie};
 class SiteFilmBoard extends HTMLElement {
  connectedCallback(){
   this.canvas=this.querySelector('canvas');this.slider=this.querySelector('input');this.angle=0;
   this.slider.oninput=()=>this.show(Number(this.slider.value));
   this.querySelector('[data-prev]').onclick=()=>this.show(this.i-1);
   this.querySelector('[data-next]').onclick=()=>this.show(this.i+1);
   this.observer=new IntersectionObserver(([entry])=>{this.visible=entry.isIntersecting;this.animate();});
   this.observer.observe(this);
  }
  disconnectedCallback(){this.observer?.disconnect();cancelAnimationFrame(this.frame);this.frame=0;}
  configure(film){
   if(!film||film===this.film)return;
   this.film=film;this.slider.max=film.moments.length-1;this.angle=film.moments.findLast(m=>m.lon!=null)?.lon??film.initialLon;this.show(Number(this.slider.max));
  }
  animate(){
   cancelAnimationFrame(this.frame);this.frame=0;
   if(!this.visible||!this.isConnected||!this.film)return;
   let previous=null;
   const tick=t=>{
    if(previous!==null)this.angle=(this.angle+Math.min(t-previous,100)*.005)%360;
    previous=t;this.paint();this.frame=requestAnimationFrame(tick);
   };
   this.frame=requestAnimationFrame(tick);
  }
  paint(){draw(this.canvas,this.film.sites,this.film.moments[this.i],this.angle,this.film.shape);}
  show(index){
   const f=this.film;if(!f)return;
   this.i=Math.max(0,Math.min(index,f.moments.length-1));this.slider.value=this.i;
   const m=f.moments[this.i],sites=f.sites.filter(s=>s.builtAt<=m.step);
   this.querySelector('[data-prev]').disabled=this.i===0;this.querySelector('[data-next]').disabled=this.i===Number(this.slider.max);
   this.querySelector('[data-clock]').textContent=(m.step?'第 '+m.step+' 步 · '+activities[m.activity]:'开局')+' · '+formatObservationTime(m.t);
   const seeing=this.querySelector('[data-seeing]');
   seeing.hidden=m.step===0 || m.seeing==null;
   seeing.textContent=seeing.hidden?'':'台址视宁度 '+formatSeeing(m.seeing);
   this.querySelector('[data-cost]').textContent=m.cost??'—';
   this.querySelector('[data-spent]').textContent=m.spent;
   this.querySelector('[data-balance]').textContent=m.balance??'无限';
   const list=this.querySelector('ul');list.replaceChildren();
   for(const s of sites){
    const h=s.history.findLast(item=>item.step<=m.step);
    const li=document.createElement('li');li.classList.toggle('selected',m.siteId===s.id);
    li.textContent='#'+s.id+'　'+h.telescope+'　'+s.lat.toFixed(2)+'°, '+s.lon.toFixed(2)+'°　'+(h.availableAt>m.t?'曝光中':'空闲');
    list.append(li);
   }
   this.querySelector('[data-count]').textContent=sites.length?'已建台址 · '+sites.length:'尚未建立台址';
   this.paint();if(this.visible&&!this.frame)this.animate();
  }
 }
 customElements.define('site-film-board',SiteFilmBoard);
})();
