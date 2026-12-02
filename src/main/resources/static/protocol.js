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
  filters:{area:'any',target:'any',realOnly:false},matchRules:[],ruleLoadError:'',
  async loadMatchRules(){
   if(this.matchRules.length)return;
   this.ruleLoadError='';
   try{
    const response=await fetch('/api/watch/rule-definitions',{cache:'no-store'});
    if(!response.ok)throw Error('读取对局规则失败');
    const controls=await response.json();
    for(const {field} of controls)this.filters[field.key]=field.defaultValue;
    this.matchRules=controls;
   }catch(error){this.ruleLoadError=error.message;}
  },
  matchRuleInputs:`
   <template x-for="r in matchRules" :key="r.field.key"><div>
    <template x-if="typeof r.field.defaultValue==='boolean'"><label class="toggle"><span x-text="r.label"></span><input type="checkbox" x-model="filters[r.field.key]"></label></template>
    <template x-if="typeof r.field.defaultValue!=='boolean'"><label><span x-text="r.label"></span><select x-model="filters[r.field.key]"><template x-for="choice in r.field.choices" :key="choice"><option :value="choice" :selected="filters[r.field.key]===choice" x-text="r.choiceLabels[choice]"></option></template></select></label></template>
    <p class="note" x-show="r.hint" x-text="r.hint"></p>
   </div></template>
   <div x-show="ruleLoadError"><span role="alert" x-text="ruleLoadError"></span> <button type="button" @click="loadMatchRules()">重试</button></div>`
 };
}
