function agentServiceBase(config){
 if(config.agentPublicUrl)return config.agentPublicUrl;
 const url=new URL(location.origin);
 if(config.agentPort>0)url.port=String(config.agentPort);
 return url.origin;
}
function observationPrompt(base,invitation){
 const url=base.replace(/\/+$/,'')+'/api/agent/AGENT.md';
 return '请通过以下 HTTP 请求获取 AGENT.md，并按手册参与本局。\nGET '+url+'\nAuthorization: Bearer '+invitation;
}

// Shared by the spectator and administrator game-creation forms. All rule values and labels come from the server.
function matchRuleForm(){
 return {
  filters:{area:'any',target:'any',realOnly:false,landing:null},matchRules:[],ruleLoadError:'',
  landingText:'',landingItems:[],landingMinimum:2,landingTotal:null,landingMatches:0,landingRequest:0,landingOpen:false,landingError:'',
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
    for(const {field,parameter} of controls){
     this.filters[field.key]=field.defaultValue;
     if(parameter)this.filters[parameter.key]=parameter.defaultValue;
    }
    this.matchRules=controls;
   }catch(error){this.ruleLoadError=error.message;}
  },
  matchRuleInputs:`
   <template x-for="r in matchRules" :key="r.field.key"><div>
    <template x-if="typeof r.field.defaultValue==='boolean'"><label class="toggle"><span x-text="r.label"></span><input type="checkbox" x-model="filters[r.field.key]"></label></template>
    <template x-if="typeof r.field.defaultValue!=='boolean'"><label><span x-text="r.label"></span><select x-model="filters[r.field.key]"><template x-for="choice in r.field.choices" :key="choice"><option :value="choice" :selected="filters[r.field.key]===choice" x-text="r.choiceLabels[choice]"></option></template></select></label></template>
    <template x-if="r.parameter"><label><span x-text="r.parameter.label"></span><input type="number" step="any" required :min="r.parameter.min" :max="r.parameter.max" x-model.number="filters[r.parameter.key]"></label></template>
    <p class="note" x-show="r.hint" x-text="r.hint"></p>
   </div></template>
   <div x-show="ruleLoadError"><span role="alert" x-text="ruleLoadError"></span> <button type="button" @click="loadMatchRules()">重试</button></div>`
 };
}
