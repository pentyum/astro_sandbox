// Adapted from the werewolf_agent video frontend search picker.
// All picker data is bound through x-text; only this static template is inserted as HTML.
const searchPickerMarkup = `
  <input x-ref="field" type="text" role="combobox" aria-autocomplete="list" autocomplete="off" spellcheck="false"
    :disabled="disabled" :aria-label="label" :aria-expanded="open" :aria-controls="listId"
    :aria-activedescendant="open && options[active] ? listId+'-'+active : null"
    :placeholder="selectionLabel || placeholder" :value="open ? query : selectionLabel"
    @focus="begin()" @blur="open=false; query=''; groups=[]; options=[]"
    @input="query=$event.target.value; active=0; scrollActive()"
    @keydown="onKey($event)">
  <div class="preset-menu" :class="{up}" x-show="open" :id="listId" role="listbox"
       x-effect="if (open) updateResults()">
    <template x-for="(group, groupIndex) in groups" :key="groupIndex"><div>
      <div class="preset-group" x-show="group.label" x-text="group.label"></div>
      <template x-for="item in group.items" :key="item.index">
        <div class="preset-option" role="option" :id="listId+'-'+item.index"
             :aria-selected="selected === item.id" :class="{on: selected === item.id, active: active === item.index}"
             @mousemove="active=item.index" @mousedown.prevent @click="pick(item)" x-text="item.name"></div>
      </template>
    </div></template>
    <div class="preset-empty muted" x-show="!options.length">没有匹配项</div>
  </div>`;

function filterPickerGroups(groups, query) {
  const normalize = text => String(text ?? '').replace(/[\s·•・.]/g, '').toLowerCase();
  const term = normalize(query);
  return groups.map(group => ({
    label: group.label,
    items: !term || normalize(group.label).includes(term) ? group.items
      : group.items.filter(item => normalize(item.name).includes(term) || normalize(item.id).includes(term)),
  })).filter(group => group.items.length);
}

let searchPickerId = 0;
function searchPicker(config) {
  return {
    markup: searchPickerMarkup, label: config.label, placeholder: config.placeholder || '',
    listId: 'picker-list-' + (++searchPickerId),
    open: false, up: false, query: '', active: 0, groups: [], options: [],
    get disabled() { return !!config.disabled?.(); },
    get selected() { return config.value?.() ?? null; },
    get selectionLabel() {
      const id = this.selected;
      if (id === null) return '';
      if (id === '') return config.empty ?? '';
      if (config.display) return config.display(id);
      for (const group of config.groups()) {
        const item = group.items.find(item => item.id === id);
        if (item) return item.name;
      }
      return '';
    },
    updateResults() {
      const source = config.groups();
      const groups = config.empty === undefined ? source : [{label:'', items:[{id:'', name:config.empty}]}, ...source];
      const options = [];
      this.groups = filterPickerGroups(groups, this.query).map(group => ({
        label: group.label, items: group.items.map(item => {
          const option = {id:item.id, name:item.name, index:options.length};
          options.push(option);
          return option;
        }),
      }));
      this.options = options;
    },
    begin() {
      const field = this.$refs.field;
      const rect = field.getBoundingClientRect();
      const panel = field.closest('.panel')?.getBoundingClientRect();
      this.up = Math.min(panel?.bottom ?? innerHeight, innerHeight) - rect.bottom < 290
        && rect.top - Math.max(panel?.top ?? 0, 0) >= 290;
      this.query = '';
      this.open = true;
      this.$nextTick(() => {
        this.active = Math.max(0, this.options.findIndex(item => item.id === this.selected));
        this.scrollActive();
      });
    },
    scrollActive() {
      this.$nextTick(() => {
        const option = document.getElementById(this.listId+'-'+this.active);
        const menu = option?.closest('.preset-menu');
        if (!menu) return;
        if (option.offsetTop < menu.scrollTop) menu.scrollTop = option.offsetTop - 4;
        else if (option.offsetTop + option.offsetHeight > menu.scrollTop + menu.clientHeight)
          menu.scrollTop = option.offsetTop + option.offsetHeight - menu.clientHeight + 4;
      });
    },
    onKey(event) {
      if (event.isComposing || event.keyCode === 229) return;
      switch (event.key) {
        case 'ArrowDown': this.active = Math.max(0, Math.min(this.active+1, this.options.length-1)); break;
        case 'ArrowUp': this.active = Math.max(0, this.active-1); break;
        case 'Enter': event.preventDefault(); this.pick(this.options[this.active]); return;
        case 'Escape': event.preventDefault(); event.stopPropagation(); this.$refs.field.blur(); return;
        default: return;
      }
      event.preventDefault();
      this.scrollActive();
    },
    pick(item) {
      if (item && !this.$refs.field.matches(':disabled')) this.$dispatch('picker-select', item.id);
      this.$refs.field.blur();
    },
  };
}
