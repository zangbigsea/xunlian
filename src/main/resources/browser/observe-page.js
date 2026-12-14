// Install once per document before page scripts execute.
if (!window.__lcHooked) {
  window.__lcHooked = true;
  window.__lcPending = 0;
  window.__lcLastChange = Date.now();
  window.__lcColumnLastChange = window.__lcLastChange;
  window.__lcReadyAt = performance.now();
  window.__lcApiUrls = [];
  window.__lcBodies = [];
  window.__lcBodyBudget = 20 * 1024 * 1024;
  window.__lcRequestTypes = {};
  function bodyKey(url, method) { return method.toUpperCase() + ' ' + new URL(url, document.baseURI).href; }
  function saveBody(url, method, type, body) {
    var key = bodyKey(url, method);
    window.__lcRequestTypes[key] = type;
    var length = Math.min(body.length, 5 * 1024 * 1024, window.__lcBodyBudget);
    if (window.__lcBodies.length < 5000 && length > 0) {
      window.__lcBodies.push({key:key, body:body.substring(0,length), partial:length<body.length});
      window.__lcBodyBudget -= length;
    }
  }
  var originalOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function(method, url) {
    this.__lcMethod = method; this.__lcUrl = new URL(url, document.baseURI).href;
    window.__lcRequestTypes[bodyKey(url, method)] = 'XHR';
    return originalOpen.apply(this, arguments);
  };
  window.__lcRequiresLoad = false;
  var originalAdd = EventTarget.prototype.addEventListener;
  EventTarget.prototype.addEventListener = function(type) {
    if (type === "load") window.__lcRequiresLoad = true;
    return originalAdd.apply(this, arguments);
  };
  function observe() {
    if (!document.documentElement || window.__lcObserver) return;
    window.__lcObserver = new MutationObserver(function(changes) {
      window.__lcLastChange = Date.now();
      var list = document.querySelector('.news-list-container:has(#news-container):has(#pageNation)');
      var tabs = list && document.querySelector('#tab-wrapper.tab-wrapper');
      if (list && changes.some(function(change) {
        return list.contains(change.target) || (tabs && tabs.contains(change.target));
      })) window.__lcColumnLastChange = window.__lcLastChange;
    });
    window.__lcObserver.observe(document.documentElement, {childList:true, subtree:true, attributes:true});
  }
  observe();
  document.addEventListener("DOMContentLoaded", function() {
    window.__lcReadyAt = performance.now();
    window.__lcLastChange = Date.now();
    window.__lcColumnLastChange = window.__lcLastChange;
    observe();
  });
  function collectUrls(obj, depth) {
    if (!obj || depth > 6) return;
    if (typeof obj === "string") {
      if (/^(https?:\/\/|\/[a-zA-Z0-9_\-\/]+\.(html|htm|shtml|jhtml|jsp|php|aspx|do|action)(\?.*)?$)/.test(obj)
          && window.__lcApiUrls.length < 2000) window.__lcApiUrls.push(obj);
    } else if (Array.isArray(obj)) {
      for (var i=0;i<obj.length;i++) collectUrls(obj[i],depth+1);
    } else if (typeof obj === "object") {
      for (var k in obj) if (Object.prototype.hasOwnProperty.call(obj,k)) {
        var v=obj[k];
        if (typeof v === "string" && /^(url|href|link|path|detailUrl|linkUrl|contentUrl|pageUrl)$/i.test(k)) {
          if (v && window.__lcApiUrls.length < 2000) window.__lcApiUrls.push(v);
        } else collectUrls(v,depth+1);
      }
    }
  }
  function settled() {
    window.__lcPending = Math.max(0, window.__lcPending-1);
    window.__lcLastChange = Date.now();
  }
  var originalSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.send = function() {
    window.__lcPending++;
    var xhr=this;
    this.addEventListener("loadend",function() {
      try {
        if (!xhr.responseType || xhr.responseType === 'text')
          saveBody(xhr.__lcUrl, xhr.__lcMethod, 'XHR', xhr.responseText || '');
        else if (xhr.responseType === 'json')
          saveBody(xhr.__lcUrl, xhr.__lcMethod, 'XHR', JSON.stringify(xhr.response));
        var ct=xhr.getResponseHeader("content-type") || "";
        if (ct.indexOf("json")>=0 || (xhr.responseText && xhr.responseText.trim().charAt(0)==="{"))
          collectUrls(JSON.parse(xhr.responseText),0);
      } catch(e) {} finally { settled(); }
    }, {once:true});
    try { return originalSend.apply(this,arguments); }
    catch(e) { settled(); throw e; }
  };
  if (window.fetch) {
    var originalFetch=window.fetch;
    window.fetch=function() {
      window.__lcPending++;
      var input=arguments[0], init=arguments[1] || {};
      var url=typeof input === 'string' || input instanceof URL ? String(input) : input.url;
      var method=init.method || input.method || 'GET';
      window.__lcRequestTypes[bodyKey(url, method)] = 'Fetch';
      try {
        return originalFetch.apply(this,arguments).then(function(resp) {
          try {
            resp.clone().text().then(function(body){
              var ct=resp.headers.get('content-type') || '';
              if (/text|json|xml|javascript/i.test(ct)) saveBody(url,method,'Fetch',body);
              try { collectUrls(JSON.parse(body),0); } catch(e) {}
            },function(){})
                .then(settled,settled);
          } catch(e) { settled(); }
          return resp;
        },function(err){settled();throw err;});
      } catch(e) { settled();throw e; }
    };
  }
}
