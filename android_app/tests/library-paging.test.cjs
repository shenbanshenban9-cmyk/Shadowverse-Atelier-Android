// Run with Node.js. Only synthetic cards and an in-memory WebView bridge are used.
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const vm=require('node:vm');
const html=fs.readFileSync(path.join(__dirname,'../assets/library.html'),'utf8');
const nodes=new Map();
function element(){
 return {children:[],append(...children){this.children.push(...children)},replaceChildren(){this.children=[]},
  setAttribute(key,value){this[key]=value},removeAttribute(key){delete this[key]},blur(){},
  scrollTo(x,y){this.scrollTop=y},querySelectorAll(){return []}};
}
function node(selector){
 if(!nodes.has(selector))nodes.set(selector,element());
 return nodes.get(selector);
}
const document={getElementById:node,querySelector:node,createElement:element,createTextNode:String,addEventListener(){}};
const cards=Array.from({length:73},(_,i)=>({id:i+1,name:'card-'+(i+1),image:'local',pack:'pack',alternate:i<37}));
let saved;
const Atelier={catalog:()=>JSON.stringify({connected:true,cards}),filterState:()=>'',saveFilters:value=>saved=JSON.parse(value)};
vm.runInNewContext(html.match(/<script>([\s\S]*?)<\/script>/)[1],{document,Atelier});
const input=node('pageNumber'),jump=node('jump'),error=node('pageError');
const enter=props=>input.onkeydown({key:'Enter',preventDefault(){},...props});
assert.match(html,/<input id="pageNumber"[^>]*inputmode="numeric"[^>]*enterkeyhint="go"/);
assert.equal(node('pageCount').textContent,'1 / 3');
node('.results-pane').scrollTop=500;
input.value='３';
enter({isComposing:true});enter({keyCode:229});
assert.equal(saved.page,0);
enter();
assert.equal(saved.page,2);
assert.equal(node('.results-pane').scrollTop,0);
assert.equal(node('.grid').children.length,1);
assert.equal(node('next').disabled,true);
for(const invalid of ['','0','-1','4','2.1','1e0','1a','１／２']){
 input.value=invalid;jump.onclick();
 assert.equal(saved.page,2);
 assert.ok(error.textContent);
}
input.value=' 2 ';jump.onclick();
assert.equal(saved.page,1);
assert.equal(error.textContent,'');
node('prev').onclick();assert.equal(saved.page,0);
node('next').onclick();assert.equal(saved.page,1);
node('alternate').checked=true;node('alternate').onchange();
assert.equal(node('pageCount').textContent,'1 / 2');
input.value='3';jump.onclick();assert.equal(saved.page,0);
node('query').value='card-33';node('query').oninput();
assert.equal(node('.pagination').hidden,true);
assert.equal(error.textContent,'');
console.log('PASS Android library paging with filters, IME, full-width digits and invalid input');
