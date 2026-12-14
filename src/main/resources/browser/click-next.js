function isVisible(el) {
  if (!el) return false;
  var style = window.getComputedStyle(el);
  if (
    style.display === "none" ||
    style.visibility === "hidden" ||
    parseFloat(style.opacity) === 0
  )
    return false;
  var rect = el.getBoundingClientRect();
  return rect.width > 0 && rect.height > 0;
}
function isDisabled(el) {
  if (
    !el ||
    el.disabled ||
    el.getAttribute("aria-disabled") === "true" ||
    el.getAttribute("aria-busy") === "true" ||
    el.getAttribute("data-loading") === "true"
  )
    return true;
  var classes =
    (el.className || "") +
    " " +
    (el.parentElement ? el.parentElement.className || "" : "");
  return /(\bdisabled\b|\bis-disabled\b|\bis-loading\b|layui-disabled|ant-pagination-disabled)/i.test(
    classes,
  );
}
function isLoadMore(el) {
  var label = (el.innerText || el.textContent || "").replace(/\s+/g, "");
  return /^(加载更多|查看更多|loadmore|showmore)([>›»….]*)$/i.test(label);
}
function canClick(el) {
  return isVisible(el) && !isDisabled(el);
}
var mode = arguments[0];
function select(el) {
  if (mode === "locate") return el;
  if (mode !== true) el.click();
  return true;
}
var selectors = [
  ".el-pagination button.btn-next",
  ".ant-pagination-next:not(.ant-pagination-disabled)",
  ".layui-laypage-next",
  ".page-item.next a, .page-item.next button",
  ".pagination .next a, .pagination .next button, .pagination a.next, .pagination span.next",
  "a.next-page, button.next-page, .pagenav .next, .pager .next a",
];
function isGenericNext(el) {
  var text = (el.innerText || el.textContent || "").trim();
  var title = (
    el.getAttribute("title") ||
    el.getAttribute("aria-label") ||
    ""
  ).trim();
  var href = (el.getAttribute("href") || "").trim();
  return (!href || /^javascript:/i.test(href) || href === "#") && (
    isLoadMore(el) ||
    /^(下一页|下页|后一页|next\s*page|next|>|›|»)$/i.test(text) ||
    /^(下一页|下页|next)$/i.test(title)
  );
}
var previous = arguments[1];
if (mode === "click" && previous && previous.isConnected && canClick(previous) &&
    (selectors.some(function(selector) { return previous.matches(selector); }) ||
     isGenericNext(previous))) {
  return select(previous);
}
for (var i = 0; i < selectors.length; i++) {
  var list = document.querySelectorAll(selectors[i]);
  for (var j = 0; j < list.length; j++) {
    if (canClick(list[j])) {
      return select(list[j]);
    }
  }
}
var candidates = document.querySelectorAll("a, button, span, li");
for (var k = 0; k < candidates.length; k++) {
  var el = candidates[k];
  if (!canClick(el)) continue;
  if (isGenericNext(el)) return select(el);
}
return false;
