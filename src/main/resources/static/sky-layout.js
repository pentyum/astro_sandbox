// Install shared light-DOM templates before Alpine starts so canvas refs and controls
// belong to the page controller. Role-specific content comes from that page's slots.
(()=>{
 const layout=document.querySelector('[data-sky-layout]');
 if(layout){
  const slots=new Map([...layout.querySelectorAll(':scope > template')].map(t=>[t.dataset.slot,t.content]));
  layout.className='watch-layout';
  layout.innerHTML=`
<aside class="watch-panel" aria-label="对局信息"><span data-slot="sidebar"></span></aside>
<div class="watch-observation">
 <section class="instrument"><div class="viewport watch-sky" x-ref="stage" tabindex="0" aria-label="可拖动和缩放的天球">
 <canvas class="sky-canvas" x-ref="sky"></canvas><div class="three-layer" x-ref="three"></div><canvas class="orbit-labels" x-ref="labels"></canvas>
 <section data-target-hud></section><div class="hud-right" x-text="hud"></div>
 <div class="view-tools"><button @click="zoom(.8)" aria-label="放大">＋</button><button @click="zoom(1.25)" aria-label="缩小">−</button></div></div>
 <div class="timebar"><span x-text="status" role="status"></span><span x-text="countLabel"></span></div></section>
 <div class="watch-controls"><section class="sidecard browse-card">
 <h3 x-text="clockMode==='browse'?stationLabel+'自由浏览':'观测时间和位置'"></h3>
 <form x-ref="browseForm" @submit.prevent="applyTime()">
 <div class="twocol" x-show="showSiteFields"><label>纬度 / °<input type="number" min="-90" max="90" step="any" :required="requireSiteFields" x-model.number="lat" :disabled="siteLocked"></label><label>东经 / °<input type="number" step="any" :required="requireSiteFields" x-model.number="lon" :disabled="siteLocked"></label></div>
 <span data-slot="site-controls"></span>
 <label class="toggle" x-show="clockMode==='browse'">同步系统时间<input type="checkbox" :checked="syncTime" :disabled="!clockReady" @change="setClockSync($event.target.checked)"></label>
 <label>观测日期和时间（北京时间 UTC+8）<input type="datetime-local" step="1" required x-model="date" :disabled="syncTime || clockMode==='live'" @change="if(clockMode==='agent') applyTime()"></label>
 <div class="browse-steps" x-show="clockMode!=='live'"><button type="button" aria-label="回退一个步长" :disabled="syncTime" @click="applyTime(-stepSeconds)">回退</button><select aria-label="时间步长" :disabled="syncTime" x-model.number="stepSeconds"><option value="60">1 分钟</option><option value="3600">1 小时</option><option value="86400">1 天</option><option value="604800">1 周</option></select><button type="button" aria-label="前进一个步长" :disabled="syncTime" @click="applyTime(stepSeconds)">前进</button></div>
 <span data-slot="time-extra"></span>
 <div class="watch-actions" x-show="clockMode==='browse'"><button class="primary" :disabled="!clockReady">应用时间和地点</button><button type="button" @click="hangzhou()">杭州此刻</button></div></form></section>
 <span data-slot="controls"></span></div></div>
<section class="sidecard watch-dossier" aria-labelledby="watch-dossier-heading">
 <h2 id="watch-dossier-heading">当前天体信息</h2><header class="station-identity"><strong x-text="stationLabel"></strong><span data-slot="station-kind"></span></header><span data-slot="station-tools"></span><span data-slot="station-details"></span>
</section>`;
  for(const slot of layout.querySelectorAll('[data-slot]'))slot.replaceWith(slots.get(slot.dataset.slot)||document.createDocumentFragment());
 }
 const hud=document.querySelector('[data-target-hud]');
 if(hud){
  hud.className='target-hud measurement-card';hud.setAttribute('aria-label','选中天体的信息');
  hud.setAttribute('x-cloak','');hud.setAttribute('x-show','hudName');
  hud.innerHTML='<strong x-text="hudName"></strong>'+['hudReadings','hudExtras'].map(key=>
   '<dl x-show="'+key+'.length"><template x-for="item in '+key+'" :key="item[0]"><div><dt x-text="item[0]"></dt><dd x-text="item[1]"></dd></div></template></dl>'
  ).join('')+'<small x-show="hudNote" x-text="hudNote"></small>';
 }
})();
