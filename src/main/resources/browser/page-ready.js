var state=document.readyState;
if (state !== "interactive" && state !== "complete") return false;
if (!document.body || !document.body.innerHTML.trim()) return false;
if ((window.__lcPending || 0)>0) return false;
if (performance.now()-(window.__lcReadyAt || 0)<600) return false;
// Layui 栏目列表已有内容时，页脚工具的持续更新无需阻塞列表采集。
var articleList = document.querySelector('.news-list-container:has(#pageNation) #news-container');
var lastChange = articleList && articleList.childElementCount
    ? window.__lcColumnLastChange : window.__lcLastChange;
if (Date.now()-(lastChange || 0)<350) return false;
// Preserve initialization attached to load events or unfinished async scripts.
var needsLoad=window.__lcRequiresLoad || window.onload || document.body.onload || document.querySelector("[onload]");
var scripts=document.scripts;
for (var i=0;i<scripts.length;i++) {
  // Dynamic scripts are async by default, even without an async attribute.
  if (scripts[i].async && /^https?:/.test(scripts[i].src) &&
      !performance.getEntriesByName(scripts[i].src).some(function(entry){return entry.responseEnd>0;})) return false;
}
return !needsLoad || state === "complete";
