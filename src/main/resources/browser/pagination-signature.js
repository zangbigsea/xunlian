var state = window.__xunlianPagination;
if (!state) {
    state = { dirty: true };
    state.observer = new MutationObserver(function () { state.dirty = true; });
    state.observer.observe(document, { subtree: true, childList: true,
        characterData: true, attributes: true,
        attributeFilter: ['href','src','srcset','data-src','alt','hidden','aria-hidden','id','role'] });
    window.__xunlianPagination = state;
}
if (state.observer.takeRecords().length) state.dirty = true;
if (!state.dirty) return state.signature;
var root = document.querySelector('main, [role="main"]') || document.body;
var h = 2166136261, length = 0;
function add(value) {
    length += value.length;
    for (var i = 0; i < value.length; i++)
        h = Math.imul(h ^ value.charCodeAt(i), 16777619);
    h = Math.imul(h ^ 65536, 16777619);
}
if (root) {
    var nodes = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, {
        acceptNode: function (node) {
            return node.nodeType === 1 && node.matches('script, style, template, noscript, [hidden], [aria-hidden="true"]')
                ? NodeFilter.FILTER_REJECT : NodeFilter.FILTER_ACCEPT;
        }
    });
    while (nodes.nextNode()) {
        var node = nodes.currentNode;
        if (node.nodeType === 3 && node.nodeValue.trim())
            add(node.nodeValue.trim());
    }
}
document.querySelectorAll('a[href], img, picture source').forEach(function (node) {
    add(node.tagName);
    ['href','src','srcset','data-src','alt'].forEach(function (name) {
        add(node.getAttribute(name) || '');
    });
});
state.signature = length + ':' + h;
state.dirty = false;
return state.signature;
