(() => {
 'use strict';
 const root=document.documentElement;
 const media=matchMedia('(prefers-reduced-motion: reduce)');
 let running=null;
 function preference(){
  const reduced=media.matches||!!(window.AtelierWall||window.Guide)?.reducedMotion?.();
  if(reduced===root.hasAttribute('data-reduced-motion'))return;
  root.toggleAttribute('data-reduced-motion',reduced);
  if(reduced)running?.cancel();
  window.dispatchEvent(new Event('workshop-home-motion'));
 }
 preference();
 media.addListener(preference);
 window.addEventListener('focus',preference);
 document.addEventListener('visibilitychange',()=>{
  if(document.hidden)running?.cancel();else preference();
 });

 // Native WebViews handle whole-page moves. Only animate replacements inside this page.
 function reveal(node,delta){
  running?.cancel();
  if(!node?.animate||root.hasAttribute('data-reduced-motion')||document.hidden)return;
  const transition=node.animate([
   {transform:delta?'translateX('+delta+'px)':'none',opacity:delta ? .76 : .84},
   {transform:'none',opacity:1}
  ],{duration:delta?280:160,easing:'cubic-bezier(.22,1,.36,1)'});
  running=transition;
  transition.onfinish=()=>{if(running===transition)running=null};
 }
 const editor=document.querySelector('.background #editor,.homes #editor');
 if(editor){
  const catalog=document.getElementById('catalog');
  new MutationObserver(()=>{
   const show=editor.style.display!=='none';
   reveal(show?editor:catalog,show?14:-12);
  }).observe(editor,{attributes:true,attributeFilter:['style']});
 }
 const main=document.querySelector('main');
 if(main&&location.pathname.endsWith('/leaders.html')){
  let mode=main.querySelector('.ld-layout')?'edit':main.querySelector('.ld-grid')?'list':'';
  new MutationObserver(()=>{
   const panel=main.querySelector('.ld-layout,.ld-grid');
   if(!panel)return;
   const next=panel.classList.contains('ld-layout')?'edit':'list';
   if(mode&&mode!==next)reveal(panel,next==='edit'?Math.min(22,innerWidth*.025):-14);
   mode=next;
  }).observe(main,{childList:true});
 }
 const grid=document.querySelector('.library .results-pane .grid');
 if(grid){
  const panel=document.querySelector('.library .filters');
  document.getElementById('openFilters').setAttribute('aria-expanded','false');
  panel.addEventListener('change',()=>reveal(grid,0));
  document.getElementById('reset').addEventListener('click',()=>reveal(grid,0));
  document.getElementById('prev').addEventListener('click',()=>reveal(grid,-14));
  document.getElementById('next').addEventListener('click',()=>reveal(grid,22));
 }
})();
