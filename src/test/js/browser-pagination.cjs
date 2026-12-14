// Execute the production pagination script against small DOM fixtures; no npm packages required.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const script = fs.readFileSync(
  path.join(__dirname, "../../main/resources/browser/click-next.js"),
  "utf8",
);
const clickNext = new Function("document", "window", "mode", "previous", "return (function(){" + script + "}).call(null, mode, previous);");
function element(text, options = {}) {
  return {
    innerText: text,
    textContent: text,
    className: options.className || "",
    parentElement: { className: options.parentClass || "" },
    disabled: options.disabled || false,
    isConnected: !options.detached,
    matches: () => false,
    getAttribute: (name) => options[name] || null,
    getBoundingClientRect: () => ({
      width: options.hidden ? 0 : 100,
      height: options.hidden ? 0 : 30,
    }),
    click:
      options.click ||
      (() => {
        throw new Error("Unexpected click");
      }),
  };
}
function run(elements, mode = false, previous = null) {
  return clickNext(
    {
      querySelectorAll: (selector) =>
        selector === "a, button, span, li" ? elements : [],
    },
    {
      getComputedStyle: () => ({
        display: "block",
        visibility: "visible",
        opacity: "1",
      }),
    },
    mode,
    previous,
  );
}
let pages = 0,
  articles = [];
while (
  run([
    element(pages < 3 ? "加载更多>>" : "没有更多...", {
      click: () => {
        pages++;
        articles.push("article-" + pages);
      },
    }),
  ])
) {
  assert.ok(pages <= 3);
}
assert.equal(pages, 3);
assert.equal(articles.length, 3);
assert.equal(run([element("加载更多", { hidden: true })]), false);
assert.equal(run([element("加载更多", { disabled: true })]), false);
assert.equal(run([element("加载更多", { "aria-busy": "true" })]), false);
assert.equal(run([element("加载更多", { parentClass: "is-loading" })]), false);
assert.equal(
  run([element("加载更多", { href: "https://other.test/" })]),
  false,
);
let probeClicks = 0;
assert.equal(run([element("下一页", { click: () => probeClicks++ })], true), true);
assert.equal(probeClicks, 0);
assert.equal(run([], true), false);
assert.equal(run([element("下一页", { disabled: true })], true), false);
let next = 0;
assert.equal(run([element("下一页", { click: () => next++ })]), true);
assert.equal(next, 1);
let secondTab = 0;
assert.equal(
  run([
    element("加载更多>>", { hidden: true }),
    element("加载更多 >>", { click: () => secondTab++ }),
  ]),
  true,
);
assert.equal(secondTab, 1);
let reused = 0;
const control = element("加载更多", { click: () => reused++ });
assert.equal(run([control], "locate"), control);
assert.equal(reused, 0);
assert.equal(run([], "click", control), true);
assert.equal(reused, 1);
const replacement = element("加载更多", { click: () => reused++ });
assert.equal(run([replacement], "click", element("加载更多", { detached: true })), true);
assert.equal(run([replacement], "click", element("加载更多", { href: "https://other.test/" })), true);
assert.equal(reused, 3);
console.log(
  "PASS: pagination append/end, hidden tabs, disabled/loading controls, navigation guard and next-page compatibility",
);
const signatureScript = fs.readFileSync(
  path.join(__dirname, "../../main/resources/browser/pagination-signature.js"),
  "utf8",
);
const signature = new Function("document", "window", "MutationObserver", "NodeFilter", signatureScript);
const content = { nodeType: 3, nodeValue: "第一批正文" };
const links = Array.from({ length: 31 }, (_, index) => ({
  tagName: "A",
  href: "/article/" + index,
  getAttribute(name) { return this[name] || null; },
}));
let notifications = [];
let walks = 0;
const windowState = {};
const documentFixture = {
  querySelector: () => ({}),
  querySelectorAll: () => links,
  createTreeWalker() {
    walks++;
    let first = true;
    return {
      currentNode: content,
      nextNode() {
        const available = first;
        first = false;
        return available;
      },
    };
  },
};
class ObserverFixture {
  observe() {}
  takeRecords() { return notifications.splice(0); }
}
const digest = () => signature(documentFixture, windowState, ObserverFixture, { SHOW_ELEMENT: 1, SHOW_TEXT: 4 });
const initial = digest();
assert.equal(digest(), initial);
assert.equal(walks, 1);
content.nodeValue = "第二批正文";
notifications.push({ type: "characterData" });
const textChanged = digest();
assert.notEqual(textChanged, initial);
links[30].href = "/article/new";
notifications.push({ type: "attributes", attributeName: "href" });
assert.notEqual(digest(), textChanged);
console.log("PASS: pagination recognizes text-only and 31st-link-only changes");
