function observationGuideUrl(){
 const prefix=location.pathname.replace(/\/(?:watch|observe|index\.html)\/?$/,'').replace(/\/$/,'');
 return location.origin+prefix+'/api/agent/AGENT.md';
}

function observationPrompt(apiKey,gameId){
 const url=observationGuideUrl();
 return '请通过以下 HTTP 请求获取 AGENT.md，并按手册参与本局。\nGET '+url+'\nAuthorization: Bearer '+apiKey+'\nX-Astro-Game: '+gameId;
}

function formatSeeing(value){
 if(value==null)return '';
 return value===0?'无大气视宁度贡献':Number(value).toLocaleString('zh-CN',{maximumSignificantDigits:3})+' 角秒';
}

function formatInstrumentField(scope){
 return scope.fieldWidthDeg!=null?scope.fieldWidthDeg+'° × '+scope.fieldWidthDeg+'°':'半径 '+scope.fieldRadiusDeg+'°';
}

function formatBusinessCharge(c){
 if(!c)return '';
 const source=c.siteId?'台址 '+c.siteId+' / '+c.telescope:'便携勘测';
 return source+'，支出 '+c.cost+(c.spent!=null?'，累计 '+c.spent:'')+(c.balance!=null?'，余额 '+c.balance:'');
}

function formatBusinessFunds(operations){
 if(!operations)return '';
 const funding=operations.fundingMode==='unlimited'?'无限经费':'余额 '+operations.balance;
 return funding+' · 累计支出 '+operations.spent;
}

function matchInvitation(){
 let revision=0;
 return {
  prompt:'',copied:false,inviting:false,platformKeys:[],platformKey:'',
  async loadPlatformKeys(){
   const r=await fetch('/api/account/keys',{cache:'no-store'});
   if(!r.ok)return;
   this.platformKeys=await r.json();
   if(!this.platformKeys.some(k=>k.id===this.platformKey))this.platformKey=this.platformKeys.find(k=>k.isDefault)?.id||this.platformKeys[0]?.id||'';
  },
  inviteDetails:`<template x-if="prompt"><section class="sidecard invite-card">
   <label><span x-text="'对局 '+gameId.slice(0,8)+' 的 Agent 邀请提示词'"></span>
    <textarea rows="4" id="game-invite-prompt" readonly :value="prompt" @focus="$event.target.select()"></textarea></label>
   <div class="archive-buttons">
    <button type="button" @click="clearInvitation()">收起</button>
    <p class="note" x-show="!copied">可选中上方提示词复制。</p>
   </div>
  </section></template>`,
  clearInvitation(){revision++;this.prompt='';this.copied=false;this.inviting=false;},
  async copyInvite(){
   const id=this.gameId;
   if(!id || this.inviting)return;
   this.clearInvitation();const request=revision;
   const current=()=>request===revision && this.gameId===id;
   this.inviting=true;this.error='';
   try{
    if(!this.platformKey)await this.loadPlatformKeys();
    if(!current())return;
    if(!this.platformKey)throw Error('请先在「个人账号」生成平台 API Key。');
    const response=await fetch('/api/watch/games/'+id+'/invite',{method:'POST',cache:'no-store',headers:{'Content-Type':'application/json'},body:JSON.stringify({keyId:this.platformKey})});
    if(!current())return;
    if(response.status===409)throw Error('本局已结束，无法复制邀请。');
    const invitation=await response.json();
    if(!current())return;
    if(!response.ok)throw Error(invitation.error || '无法获取本局邀请');
    this.prompt=observationPrompt(invitation.apiKey,id);
    try{
     await navigator.clipboard.writeText(this.prompt);
     if(current())this.copied=true;
    }catch{
     Alpine.nextTick(()=>{
      if(!current())return;
      const field=document.getElementById('game-invite-prompt');
      field?.focus();field?.select();
     });
    }
   }catch(e){if(current())this.error=e.message;}
   finally{if(current())this.inviting=false;}
  }
 };
}

function formatLandingScope(scope){
 if(!scope)return '';
 const kind={planet:'行星',moon:'卫星',any:'行星或卫星'}[scope.target];
 const labels=[{solar:'仅限太阳系内',extra:'仅限太阳系外',any:'所有恒星系'}[scope.area],
  kind,scope.realOnly?'仅限真实落点':'可含随机生成的'+kind];
 if(scope.catalogueStarsOnly)labels.push('恒星均有观测记录');
 return labels.join(' · ');
}

// Shared by the spectator and administrator game-creation forms. All rule values and labels come from the server.
function matchRuleForm(){
 return {
  filters:{area:'any',target:'any',realOnly:false,landing:null},matchRules:[],configuringOperations:false,businessDefaults:null,ruleLoadError:'',
  landingText:'',landingItems:[],landingMinimum:2,landingTotal:null,landingMatches:0,landingRequest:0,landingOpen:false,landingError:'',
  gameSetupInputs:`<section class="setup-group">
<div class="twocol">
<label>恒星系范围<select x-model="filters.area" @change="$nextTick(() => landingRangeChanged())"><option value="any">所有恒星系</option><option value="solar">仅限太阳系内</option><option value="extra">仅限太阳系外</option></select></label>
<label>落点类型<select x-model="filters.target" @change="$nextTick(() => landingRangeChanged())"><option value="any">行星或卫星</option><option value="planet">仅限行星</option><option value="moon">仅限卫星</option></select></label>
</div>
<label class="toggle">仅限真实落点<input type="checkbox" x-model="filters.realOnly" @change="$nextTick(() => landingRangeChanged())"></label>
<p class="note">未勾选时，落点可包含随机生成的行星或卫星。恒星和伴星均有真实观测记录。地球仅供自由浏览。</p>
<div x-html="landingInput"></div>
</section>
<div class="setup-rules-list" x-html="matchRuleInputs"></div>
<p class="note">每局从数据库中已有的系统抽取。站点位于距太阳 10 pc 以内，探测深度由测光误差决定。</p>`,
  prepareGameForm(){this.configuringOperations=false;this.landingRangeChanged();this.loadMatchRules();},
  landingLabel(l){return [l.systemName,l.parentName,l.name].filter(Boolean).join(' · ');},
  landingKey(l){return JSON.stringify([l.id.generation,l.id.hostKey,l.id.bodyKey]);},
  landingRangeChanged(){
   this.filters.landing=null;this.landingText='';this.landingOpen=false;
   this.landingTotal=null;this.landingItems=[];this.landingMinimum=2;
   this.loadLandings('');
  },
  async loadLandings(text){
   const request=++this.landingRequest;
   const {area,target,realOnly}=this.filters;
   this.landingError='';
   try{
    const params=new URLSearchParams({area,target,realOnly,q:text.trim()});
    const res=await fetch('/api/watch/landings?'+params,{cache:'no-store'});
    if(!res.ok)throw Error('无法读取开局天体列表');
    const page=await res.json();
    if(request!==this.landingRequest)return;
    this.landingItems=page.items;this.landingMinimum=page.minimumCharacters;
    this.landingMatches=page.matches;this.landingTotal=page.total;
    if(!text && page.minimumCharacters===0)this.landingOpen=true;
    if(text && page.matches===page.items.length){
     const exact=page.items.filter(l=>[l.name,l.id.bodyKey,this.landingLabel(l)].some(name=>name.toLowerCase()===text.trim().toLowerCase()));
     if(exact.length===1)this.filters.landing=exact[0].id;
    }
   }catch(e){if(request===this.landingRequest)this.landingError=e.message;}
  },
  typeLanding(value){
   this.landingRequest++;this.filters.landing=null;this.landingText=value;this.landingItems=[];
   this.landingMatches=0;this.landingOpen=true;this.landingError='';
   if(this.landingTotal===null || [...value.trim()].length>=this.landingMinimum)this.loadLandings(value);
  },
  chooseLanding(item){
   this.landingRequest++;this.filters.landing=item?.id??null;
   this.landingText=item?this.landingLabel(item):'';this.landingOpen=false;
  },
  landingValid(){return (!this.landingText.trim() || !!this.filters.landing) && this.landingTotal!==0;},
  landingInput:`
   <div @click.outside="landingOpen=false">
    <label>指定开局天体<input type="search" maxlength="200" autocomplete="off"
     :placeholder="landingMinimum?'留空随机，输入至少两个字符查找':'留空随机，选择或输入天体名称'" :value="landingText"
     @input="typeLanding($event.target.value)" @focus="landingOpen=!filters.landing" @keydown.escape.stop="landingOpen=false"
     @keydown.arrow-down.prevent="$refs.landingResults?.querySelector('button')?.focus()"
     @keydown.enter.prevent="if(landingOpen && (filters.landing || landingItems.length===1))chooseLanding(landingItems.find(l=>l.id.hostKey===filters.landing?.hostKey && l.id.bodyKey===filters.landing?.bodyKey)||landingItems[0])"></label>
    <div class="landing-results" x-ref="landingResults" x-show="landingOpen && landingItems.length">
     <template x-for="l in landingItems" :key="landingKey(l)"><button type="button" @click="chooseLanding(l)" x-text="landingLabel(l)"></button></template></div>
    <p class="note" x-show="landingTotal===0">该范围内没有可用天体。</p>
    <p class="note" x-show="landingOpen && landingMatches>landingItems.length">匹配较多，请输入更完整的名称。</p>
    <p class="note" x-show="landingOpen && landingText.trim() && [...landingText.trim()].length>=landingMinimum && !landingItems.length && !landingError">请选择匹配的天体，或清空后随机开局。</p>
    <p class="note" x-show="landingError"><span x-text="landingError"></span> <button type="button" @click="loadLandings(landingText)">重试</button></p>
   </div>`,
  async loadMatchRules(){
   if(this.matchRules.length)return;
   this.ruleLoadError='';
   try{
    const response=await fetch('/api/watch/rule-definitions',{cache:'no-store'});
    if(!response.ok)throw Error('读取对局规则失败');
    const controls=await response.json();
    const prices=await fetch('/api/watch/management-defaults',{cache:'no-store'});
    if(!prices.ok)throw Error('读取经营参数失败');
    this.businessDefaults=await prices.json();
    this.filters.management=JSON.parse(JSON.stringify(this.businessDefaults));
    for(const {field,parameter,extraParameters=[]} of controls){
     this.filters[field.key]=field.defaultValue;
     for(const p of [parameter,...extraParameters].filter(Boolean))this.filters[p.key]=p.defaultValue;
    }
    this.matchRules=controls;
   }catch(error){this.ruleLoadError=error.message;}
  },
  matchRuleInputs:`
   <template x-for="r in matchRules.filter(r=>filters.gameMode!=='management'||!r.classicOnly)" :key="r.field.key"><div class="setup-rule-item">
    <template x-if="typeof r.field.defaultValue==='boolean'"><label class="toggle"><span x-text="r.label"></span><input type="checkbox" x-model="filters[r.field.key]"></label></template>
    <template x-if="typeof r.field.defaultValue!=='boolean'"><label><span x-text="r.label"></span><select x-model="filters[r.field.key]"><template x-for="choice in r.field.choices" :key="choice"><option :value="choice" :selected="filters[r.field.key]===choice" x-text="r.choiceLabels[choice]"></option></template></select></label></template>
    <template x-for="p in [r.parameter,...(r.extraParameters||[])].filter(Boolean)" :key="p.key"><label x-show="r.field.key!=='seeingEnabled'||filters.seeingEnabled"><span x-text="p.label"></span><input type="number" step="any" required :disabled="r.field.key==='seeingEnabled'&&!filters.seeingEnabled" :min="p.min" :max="p.max" x-model.number="filters[p.key]"></label></template>
    <p class="note" x-show="r.hint" x-text="r.hint"></p>
   </div></template>
   <div x-show="ruleLoadError"><span role="alert" x-text="ruleLoadError"></span> <button type="button" @click="loadMatchRules()">重试</button></div>`
 };
}

const modelIcons=new Set(['claude','openai','gemini','gemma','deepseek','qwen','kimi','doubao','mistral','grok','meta','zai','minimax','stepfun','mimo','hunyuan']);
function modelBadge(model,family){
 const icon=family==='glm'?'zai':family;
 if(modelIcons.has(icon))return {icon};
 const name=(model||'').split('/').filter(Boolean).at(-1)||'';
 const letters=name.match(/[\p{L}\p{N}]/gu)||[];
 return {initials:letters.slice(0,2).join('').toUpperCase()||'?'};
}

function matchStage(stage){
 return ({lobby:'候场',running:'行动中',settling:'正在结算',active:'可以行动',waiting:'等候唤醒',finished:'已结束',closed:'已结束'})[stage]||'正在连接';
}
function matchLeaseText(order){
 if(!order)return '';
 const t=order.terms||{};
 return [
  order.site?'台址 '+order.site.slice(0,8)+'/'+order.site.split('/').at(-1):'',
  t.start!=null?'开拍 T+'+formatScheduleTime(t.start):'',t.seconds!=null?'曝光 '+formatDuration(t.seconds):'',
  t.az!=null?'方位 '+t.az+'°':'',t.alt!=null?'高度 '+t.alt+'°':'',t.radius!=null?'半径 '+t.radius+'°':'',t.band?t.band+' 波段':'',
  order.bid!=null?'出价 '+order.bid:'',order.price!=null?'租金 '+order.price:'',order.instrumentCost!=null?'仪器费 '+order.instrumentCost:'',
  order.expires!=null?'有效至 T+'+formatScheduleTime(order.expires):'',order.priority?'优先级 '+order.priority:''
 ].filter(Boolean).join(' · ');
}
function matchEventText(event,players=[]){
 const names=id=>players.find(player=>player.id===id)?.name||id?.slice(0,8)||'系统';
 const kinds={joined:'入场',started:'开赛',private:'私信',broadcast:'广播',request:'申请租用',quote:'报价',accept:'成交',reject:'拒绝租用',
  last_turn:'截止报告回合',expired:'报价到期',reserved:'机时已预约',paid:'租金到账',catalog:'星表已交付',image:'图像已交付',failed:'曝光失败',cancelled:'预约撤销',yield:'结束行动',
  rejected:'指令未执行',build_site:'建站',equip:'换机',finished:'提交最终报告',ended:'对局结束',note:'笔记',conclusion:'阶段结论'};
 const d=event.data||{}, route=names(event.sender)+(event.recipient&&event.sender!==event.recipient?' → '+names(event.recipient):'');
 const detail=[d.text,d.reason,d.step!=null?'第 '+d.step+' 步':'',d.start!=null?'机时 '+d.start+'–'+d.end+' s':'',
  matchLeaseText(d.order),d.rent!=null?'租金 '+d.rent:''].filter(Boolean).join(' · ');
 return 'T+'+formatScheduleTime(event.t)+' · '+route+' · '+(kinds[event.type]||event.type)+(detail?' · '+detail:'');
}
