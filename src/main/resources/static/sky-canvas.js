// The interactive viewer and the movie renderer both draw this canvas in a browser.
const rad=Math.PI/180,ta=Math.PI*2;
const clamp=(v,a,b)=>Math.max(a,Math.min(b,v));
const tint=c=>!Number.isFinite(c)?'#d5e1ec':c<.2?'#adccff':c<.8?'#d4e4f9':c<1.3?'#f5e6c7':c<2?'#ffd3a5':'#ffb493';

export function skyVector(lon,lat){
  const a=lon*rad,h=lat*rad;
  return [Math.cos(h)*Math.cos(a),Math.cos(h)*Math.sin(a),Math.sin(h)];
}

export function prepareSkyRows(rows){
  return rows.map(r=>{
    const [x,y,z]=skyVector(r.az_deg??r.l_deg,r.alt_deg??r.b_deg);
    return {r,x,y,z};
  });
}

export function archiveRows(stars){
  return stars.map(s=>({id:s.ref,display_name:s.name,az_deg:s.az,alt_deg:s.alt,
    mag_g:s.mag,starLabel:s.starLabel,number:s.number,...s.details}));
}

// Horizontal field of view, in degrees, as in the interactive archive player.
export function replayCamera(cone,aspect=1){
  if(!cone)return {az:178,alt:16,fov:84};
  // Fit the whole square along the shorter dimension, leaving a margin for its outline.
  const fov=cone.fieldWidthDeg==null?clamp(cone.radius*2.6,8,130):
    2*Math.atan(1.12*Math.max(1,aspect)*Math.tan(cone.fieldWidthDeg*rad/2))/rad;
  return {az:(cone.az%360+360)%360,alt:clamp(cone.alt,-90,90),fov};
}

export function skyProjection({az,alt,fov},w,h){
  const a=az*rad,p=alt*rad,A=Math.cos(a),B=Math.sin(a),C=Math.cos(p),D=Math.sin(p);
  const f=(w/2)/Math.tan(fov*rad/2);
  const project=(x,y,z)=>{const along=x*A+y*B,depth=along*C+z*D;if(depth<.03)return null;return [w*.5+f*(-x*B+y*A)/depth,h*.5-f*(-along*D+z*C)/depth,depth];};
  // Image of a local tangent, in units of f/depth. Away from the view centre,
  // local horizontal and vertical directions turn relative to the screen.
  const tangent=(x,y,z,q)=>{
   const along=x*A+y*B,depth=along*C+z*D;
   return [-x*B+y*A-(q[0]-w/2)*depth/f,along*D-z*C-(q[1]-h/2)*depth/f];
  };
  return {project,tangent,f,p};
}

// Use the printed digits, not a JS number: Gaia source IDs exceed integer precision.
export function compactGaiaLabel(name){
  const match=/^Gaia DR3 (\d{4})\d+$/i.exec(name);
  return match ? 'Gaia DR3 '+match[1]+'...' : name;
}

// Lay out names after the stars so faint sources cannot paint over the text.
function drawLabels(c,w,h,labels,occupied,fontFamily){
  if(!labels.length)return;
  labels.sort((a,b)=>b.selected-a.selected || b.local-a.local || a.mag-b.mag || a.name.localeCompare(b.name));
  c.save();c.textAlign='left';c.textBaseline='middle';c.font='12px '+(fontFamily||'sans-serif');
  c.lineJoin='round';c.lineWidth=3;c.strokeStyle='#0a121c';c.fillStyle='#cfdddd';
  const limit=Math.min(36,Math.max(4,Math.floor(w*h/9000)));
  let count=0;
  for(const {x,y,size,name} of labels){
    const caption=compactGaiaLabel(name);
    const width=c.measureText(caption).width, gap=size+5;
    for(const [left,mid] of [[x+gap,y-6],[x-gap-width,y-6],[x+gap,y+9],[x-gap-width,y+9],
                             [x-width/2,y-gap-14],[x-width/2,y+gap+14]]){
      const box=[left-2,mid-8,left+width+2,mid+8];
      if(box[0]<2 || box[1]<2 || box[2]>w-2 || box[3]>h-2)continue;
      if(occupied.some(([l,t,r,b])=>l<box[2] && r>box[0] && t<box[3] && b>box[1]))continue;
      c.strokeText(caption,left,mid);c.fillText(caption,left,mid);
      occupied.push(box);count++;break;
    }
    if(count===limit)break;
  }
  c.restore();
}

export function drawSky(c,w,h,view){
  const {project,tangent,f,p}=skyProjection(view,w,h),points=[],labels=[];
  const occupied=[[w*.5-12,h*.5-12,w*.5+12,h*.5+12]];
  const bg=c.createLinearGradient(0,0,0,h);bg.addColorStop(0,'#080e19');bg.addColorStop(.58,'#0d1a29');bg.addColorStop(1,'#152636');c.fillStyle=bg;c.fillRect(0,0,w,h);
  const path=(start,end,step,point)=>{let pen=false;c.beginPath();for(let s=start;s<=end+.001;s+=step){const [aa,pp]=point(s),cp=Math.cos(pp*rad),q=project(cp*Math.cos(aa*rad),cp*Math.sin(aa*rad),Math.sin(pp*rad));if(!q||Math.abs(q[0])>w*6||Math.abs(q[1])>h*7){pen=false;continue;}if(!pen)c.moveTo(q[0],q[1]);else c.lineTo(q[0],q[1]);pen=true;}c.stroke();};
  if(view.grid){c.lineWidth=.65;c.strokeStyle='#53718550';for(let aa=0;aa<360;aa+=15)path(view.mode==='sky'?0:-90,90,2,s=>[aa,s]);for(let pp=view.mode==='sky'?15:-75;pp<90;pp+=15)path(0,360,2,s=>[s,pp]);}
  const hz=h*.5+f*Math.tan(p);
  if(view.mode==='sky'){if(hz<h){c.fillStyle='#111c20';c.fillRect(0,Math.max(0,hz),w,h);let grad=c.createLinearGradient(0,hz,0,hz+40);grad.addColorStop(0,'#21302c');grad.addColorStop(1,'#111c20');c.fillStyle=grad;c.fillRect(0,hz,w,Math.min(40,h-hz));}
   c.strokeStyle='#8caa91aa';c.lineWidth=1;path(0,360,.8,s=>[s,0]);c.font='11px '+(view.fontFamily||'ui-monospace,monospace');c.textAlign='center';
   for(let i=0;i<8;i++){const aa=i*Math.PI/4,q=project(Math.cos(aa),Math.sin(aa),0);if(q&&q[0]>=0&&q[0]<w&&q[1]<h-12){c.fillStyle='#a5bbb4';c.fillText(['北 N','东北','东 E','东南','南 S','西南','西 W','西北'][i],q[0],q[1]+15);occupied.push([q[0]-14,q[1]+2,q[0]+14,q[1]+18]);}}}
  const cone=view.queryCone;
  if(cone && cone.radius<179.99){
   const a=cone.az*rad,h=cone.alt*rad,R=cone.radius*rad,cs=Math.cos(R),sn=Math.sin(R);
   c.save();c.strokeStyle='#8ed9c2';c.lineWidth=1.2;c.setLineDash([5,4]);
   const half=cone.fieldWidthDeg!=null?Math.tan(cone.fieldWidthDeg*rad/2):null;
   path(0,360,half==null?2:1,theta=>{
    const x=Math.cos(theta*rad),y=Math.sin(theta*rad);
    // A square in the same tangent plane used for the exposure. Include all four corners.
    const scale=half==null?sn:half/Math.max(Math.abs(x),Math.abs(y)),depth=half==null?cs:1;
    const east=scale*x,north=scale*y;
    const flat=depth*Math.cos(h)-north*Math.sin(h),z=depth*Math.sin(h)+north*Math.cos(h);
    return [(a+Math.atan2(east,flat))/rad,Math.atan2(z,Math.hypot(east,flat))/rad];
   });c.restore();
  }
  const local=[],rest=[];for(const s of view.stars){const key=view.world?.skyKeys?.[s.r.id];if(key)local.push(s);else rest.push(s);}
  local.sort((a,b)=>(view.sceneData?.discs?.[view.world.skyKeys[b.r.id]]?.distanceKm||0)-(view.sceneData?.discs?.[view.world.skyKeys[a.r.id]]?.distanceKm||0));
  for(const s of [...rest.reverse(),...local]){const q=project(s.x,s.y,s.z);if(!q||q[0]<-40||q[0]>w+40||q[1]<-40||q[1]>h+40)continue;
   const r=s.r,b=view.names[view.world?.skyKeys?.[r.id]],col=b?b.colour:tint(r.mag_bp!=null&&r.mag_rp!=null?r.mag_bp-r.mag_rp:null);
   const mag=r.mag_g??r.mag_bp??r.mag_rp??r.mag_v??6;
   const ang=(r.angular_diameter_arcsec||0)/7200*rad;let size=Math.max(clamp(2.4-.28*mag,.53,4.8),Math.min(h*2,Math.tan(ang)*f/q[2]));
   c.globalAlpha=clamp(1.0-.085*Math.max(0,mag),.47,1);c.fillStyle=col;
   if(b&&size>3&&view.sceneData?.discs?.[b.key]){
    const style=view.sceneData.discs[b.key],texture=view.diskTexture(b,style);
    const az=Math.atan2(s.y,s.x),sa=Math.sin(az),ca=Math.cos(az);
    const right=tangent(-sa,ca,0,q),down=tangent(s.z*ca,s.z*sa,-Math.hypot(s.x,s.y),q);
    size*=style.boundScale??1;
    c.save();c.transform(...right,...down,q[0],q[1]);c.drawImage(texture,-size,-size,2*size,2*size);c.restore();
   }else{c.beginPath();c.arc(q[0],q[1],size,0,ta);c.fill();}
   if(mag<1&&(!b||b.kind==='star')&&size<12){const reach=Math.max(size*2.8,6-mag*.2),g=c.createRadialGradient(q[0],q[1],size*.4,q[0],q[1],reach);g.addColorStop(0,col+'88');g.addColorStop(1,col+'00');c.fillStyle=g;c.fillRect(q[0]-reach,q[1]-reach,reach*2,reach*2);}
   c.globalAlpha=1;
   if(view.godView===true && q[0]>=0 && q[0]<=w && q[1]>=0 && q[1]<=h && (view.mode!=='sky'||s.z>=0)){
     const name=r.starLabel || b?.name;
     if(name)labels.push({x:q[0],y:q[1],size,name,mag,local:Boolean(b),selected:r.id===view.selectedId});
   }
   if(view.selectedId===r.id){c.strokeStyle='#a8e7da';c.lineWidth=1;c.beginPath();c.arc(q[0],q[1],Math.max(7,size+3),0,ta);c.stroke();}
   points.push({x:q[0],y:q[1],size,r,name:b?.name||r.display_name||r.id});
  }
  drawLabels(c,w,h,labels,occupied,view.fontFamily);
  c.strokeStyle='#dec19bac';c.lineWidth=1;c.beginPath();for(const [dx,dy] of [[1,0],[-1,0],[0,1],[0,-1]]){c.moveTo(w*.5+dx*5,h*.5+dy*5);c.lineTo(w*.5+dx*11,h*.5+dy*11);}c.stroke();
  return points;
}
