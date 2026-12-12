// Playback between archived skies. All frames use the same projection and drawing code as the web viewer.
export async function createReplayCanvas(api, width, height, fontUrl) {
  const latin = new FontFace('Replay Saira', 'url('+fontUrl+')', {
    variationSettings: '"wght" 450, "wdth" 112', featureSettings: '"tnum" 1'
  });
  document.fonts.add(await latin.load());
  const fontFamily = '"Replay Saira","HarmonyOS Sans SC","Noto Sans CJK SC",sans-serif';
  document.documentElement.lang = 'zh-CN';
  const makeCanvas = () => {
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    return canvas;
  };
  const canvas = makeCanvas(), incoming = makeCanvas();
  const ctx = canvas.getContext('2d'), incomingCtx = incoming.getContext('2d');
  const skies = new Map(), empty = {stars: [], byId: new Map(), cone: null};
  let currentTransition;

  function paint(context, camera, stars, cone) {
    api.drawSky(context, width, height, {...camera, mode: 'sky', grid: true, godView: true,
      queryCone: cone, stars, names: {}, fontFamily});
  }

  // Each matched pair follows a short arc on the celestial sphere. A tangent basis also
  // handles almost opposite directions without dividing by a vanishing sin(angle).
  function path(a, b) {
    const dot = Math.max(-1, Math.min(1, a.x*b.x + a.y*b.y + a.z*b.z));
    let x = b.x - dot*a.x, y = b.y - dot*a.y, z = b.z - dot*a.z;
    let length = Math.hypot(x, y, z);
    const angle = Math.atan2(length, dot);
    if (length < 1e-10) {
      if (dot > 0) return () => a;
      if (Math.abs(a.z) < 0.9) { x = -a.y; y = a.x; z = 0; }
      else { x = 0; y = -a.z; z = a.y; }
      length = Math.hypot(x, y, z);
    }
    x /= length; y /= length; z /= length;
    return t => {
      const c = Math.cos(t * angle), s = Math.sin(t * angle);
      return {x: c*a.x + s*x, y: c*a.y + s*y, z: c*a.z + s*z};
    };
  }

  function transition(from, to) {
    // Pair by archived object identity. Observation numbers can repeat or change between exposures.
    const tracks = [], arrivals = new Map();
    const before = from.stars.map(star => {
      const next = to.byId.get(star.r.id);
      if (!next) return star;
      const departing = {...star}, arriving = {...next};
      tracks.push({at: path(star, next), departing, arriving});
      arrivals.set(next, arriving);
      return departing;
    });
    const after = to.stars.map(star => arrivals.get(star) ?? star);
    return {from, to, draw(camera, t) {
      for (const {at, departing, arriving} of tracks) {
        const {x, y, z} = at(t);
        departing.x = arriving.x = x;
        departing.y = arriving.y = y;
        departing.z = arriving.z = z;
      }
      // Both layers put matched stars at the same pixel. Only their photometry and
      // sources which enter or leave the catalogue dissolve between the two exposures.
      paint(ctx, camera, before, from.cone);
      paint(incomingCtx, camera, after, to.cone);
      ctx.save();
      ctx.globalAlpha = t;
      ctx.drawImage(incoming, 0, 0);
      ctx.restore();
    }};
  }

  // Directions in a station catalogue use north, east, up. Expressing them in
  // body-fixed axes keeps the star field coherent while the observer crosses a pole.
  function axes([latitude, longitude]) {
    const lat = latitude*Math.PI/180, lon = longitude*Math.PI/180;
    const a=Math.sin(lat), b=Math.cos(lat), c=Math.sin(lon), d=Math.cos(lon);
    return [[-a*d,-a*c,b],[-c,d,0],[b*d,b*c,a]];
  }
  function travelStars(sky, other, t, basis) {
    const visible=[];
    for (const star of sky.stars) {
      const a=star.fixed, b=other.byId.get(star.r.id)?.fixed ?? a;
      const x=a[0]+(b[0]-a[0])*t, y=a[1]+(b[1]-a[1])*t, z=a[2]+(b[2]-a[2])*t;
      const length=Math.hypot(x,y,z);
      if (!length) continue;
      const local=axis=>(x*axis[0]+y*axis[1]+z*axis[2])/length;
      const up=local(basis[2]);
      if (up < -Math.sin((star.r.angular_diameter_arcsec||0)*Math.PI/1296000)) continue;
      visible.push({...star,x:local(basis[0]),y:local(basis[1]),z:up});
    }
    return visible;
  }

  return {
    camera: cone => api.replayCamera(cone,width/height),
    load(key, cone, site) { skies.set(key, {cone, axes: site && axes(site), stars: [], byId: new Map()}); },
    append(key, rows) {
      const sky = skies.get(key);
      if (sky.axes) rows=rows.map(([ref,az,alt,mag,bp,rp,diameter,starLabel])=>({
        ref, az, alt, mag, starLabel, details:{mag_bp:bp,mag_rp:rp,angular_diameter_arcsec:diameter}
      }));
      const stars = api.prepareSkyRows(api.archiveRows(rows));
      if (sky.axes) {
        const [n,e,u]=sky.axes;
        for (const s of stars) s.fixed=[0,1,2].map(i=>n[i]*s.x+e[i]*s.y+u[i]*s.z);
      }
      for (const star of stars) if (star.r.id) sky.byId.set(star.r.id, star);
      sky.stars.push(...stars);
    },
    drop(key) { skies.delete(key); currentTransition = null; },
    project(camera, az, alt) {
      return api.skyProjection(camera, width, height).project(...api.skyVector(az, alt));
    },
    movingMarker(camera, oldKey, key, origin, target, t) {
      const vector = marker => {
        const [x, y, z] = api.skyVector(marker.az, marker.alt);
        return {x, y, z};
      };
      const a = origin ? vector(origin) : (skies.get(oldKey)?.byId.get(target.ref) ?? vector(target));
      const b = target ? vector(target) : (skies.get(key)?.byId.get(origin.ref) ?? a);
      const {x, y, z} = path(a, b)(t);
      return api.skyProjection(camera, width, height).project(x, y, z);
    },
    stationFrame(oldKey, key, camera, t, site) {
      const from=skies.get(oldKey), to=skies.get(key), basis=axes(site);
      paint(ctx,camera,travelStars(from,to,t,basis),null);
      paint(incomingCtx,camera,travelStars(to,from,1-t,basis),null);
      ctx.save(); ctx.globalAlpha=t; ctx.drawImage(incoming,0,0); ctx.restore();
      return canvas.toDataURL('image/png').split(',')[1];
    },
    frame(key, camera, oldKey, amount, targetName) {
      const to = skies.get(key) ?? empty, from = skies.get(oldKey) ?? empty;
      if (amount === 1 || to === from) paint(ctx, camera, to.stars, to.cone);
      else if (amount === 0) paint(ctx, camera, from.stars, from.cone);
      else {
        if (currentTransition?.from !== from || currentTransition.to !== to)
          currentTransition = transition(from, to);
        currentTransition.draw(camera, amount);
      }
      return {image: canvas.toDataURL('image/png').split(',')[1], targetLabel: api.compactGaiaLabel?.(targetName) ?? targetName};
    },
  };
}
