package io.github.xunlian.report;

import io.github.xunlian.model.ScanComparison;
import io.github.xunlian.storage.ScanHistoryStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * 导出自包含的扫描对比报告，保留方向、范围提示及两侧证据，转义所有用户数据。
 *
 * @author zanghaibin
 */
public final class ComparisonExporter {
    private ComparisonExporter() {}
    public static String title(ScanHistoryStore.Entry e) {
        return e.name() + " · " + java.time.Instant.ofEpochMilli(e.started()).atZone(java.time.ZoneId.of("Asia/Shanghai"))
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")) + " · " + e.id();
    }
    public static void csv(File file, ScanComparison.Result result) throws IOException {
        try (Writer w = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
            w.write("\uFEFF基准任务,本次任务,对比结论,所属站点,链接,请求方式,类型,判断依据,基准证据,本次证据,覆盖与配置提示\r\n");
            if (result.rows().isEmpty()) {
                String[] cells = {title(result.baseline()), title(result.current()), "无异常变化记录", "", "", "", "", "", "", "", String.join("\n", result.notices())};
                for (int index = 0; index < cells.length; index++) { if (index > 0) w.write(','); w.write(cell(cells[index])); }
                w.write("\r\n");
            }
            for (var row : result.rows()) {
                String[] cells = {title(result.baseline()), title(result.current()), row.outcome().label, row.site(), row.url(),
                        row.method(), row.type(), row.reason(), ScanComparison.describe(row.before()),
                        ScanComparison.describe(row.after()), String.join("\n", result.notices())};
                for (int i = 0; i < cells.length; i++) { if (i > 0) w.write(','); w.write(cell(cells[i])); }
                w.write("\r\n");
            }
        }
    }
    private static String cell(String text) {
        if (text == null) text = "";
        if (text.matches("(?s)^[\\s]*[=+@-].*") || text.startsWith("\t") || text.startsWith("\r")) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }
    public static void html(File file, ScanComparison.Result result) throws IOException {
        try (Writer w = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
            w.write("""
                    <!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
                    <title>巡链 · 扫描结果对比</title><style>
                    body{font:14px/1.65 system-ui,sans-serif;margin:0;background:#f4f6fa;color:#263547}main{max-width:1500px;margin:24px auto;padding:0 24px}
                    h1{font-size:24px}section{background:white;border:1px solid #dfe5ee;border-radius:10px;padding:20px;margin:16px 0}p{overflow-wrap:anywhere}
                    .counts{display:flex;gap:14px;flex-wrap:wrap}.count{padding:12px 22px;background:#eef3ff;border-radius:8px}.count b{display:block;font-size:25px}
                    select,input{font:inherit;padding:8px;border:1px solid #c4cede;border-radius:5px}input{width:min(400px,65vw)}.scroll{overflow:auto}
                    table{width:100%;border-collapse:collapse;table-layout:fixed}th,td{text-align:left;vertical-align:top;padding:12px;border-bottom:1px solid #e2e7ef;overflow-wrap:anywhere}th{background:#f5f7fb}
                    pre{white-space:pre-wrap;overflow-wrap:anywhere;font:inherit;background:#f7f9fc;padding:12px}.reason{color:#62748b}summary{cursor:pointer;color:#245ac8}
                    .empty{padding:24px;text-align:center;color:#62748b}[hidden]{display:none!important}button{font:inherit;padding:6px 14px;margin:8px;cursor:pointer}
                    @media print{.filters,.pager{display:none}tr[hidden]{display:table-row!important}section{border:0}main{padding:0}}
                    </style><main><h1>巡链 · 扫描结果对比</h1><section>
                    """);
            w.write("<p><b>基准：</b>" + esc(title(result.baseline())) + "</p><p><b>本次：</b>" + esc(title(result.current())) + "</p>");
            w.write("<div class=counts>");
            for (var outcome : ScanComparison.Outcome.values()) w.write("<div class=count>" + outcome.label + "<b>" + result.count(outcome) + "</b></div>");
            w.write("</div></section><section><h2>覆盖与配置说明</h2><ul>");
            for (String notice : result.notices()) w.write("<li>" + esc(notice) + "</li>");
            w.write("</ul></section><section><div class=filters><label>结论 <select id=kind><option value=''>全部结论</option>");
            for (var outcome : ScanComparison.Outcome.values()) w.write("<option value='" + outcome.name() + "'>" + outcome.label + "</option>");
            w.write("</select></label> <input id=query placeholder='搜索站点、链接、原因或人工判断' aria-label='搜索对比记录'></div><div class=scroll><table><thead><tr><th style='width:16%'>对比结论</th><th style='width:29%'>站点与链接</th><th>判断依据与两次证据</th></tr></thead><tbody id=rows>");
            for (var row : result.rows()) {
                w.write("<tr data-kind='" + row.outcome().name() + "'><td>" + row.outcome().label + "</td><td>" + esc(row.site())
                        + "<br>" + esc(row.url()) + "<br>" + esc(row.method() + " · " + row.type()) + "</td><td>" + esc(row.reason())
                        + "<details><summary>查看基准与本次证据（含人工判断）</summary><pre>" + esc(row.details()) + "</pre></details></td></tr>");
            }
            w.write("""
                    </tbody></table></div><div id=empty class=empty hidden>没有符合条件的异常变化记录。</div>
                    <div class=pager><button id=prev>上一页</button><span id=total></span><button id=next>下一页</button></div></section></main>
                    <script>
                    const rows=Array.from(document.querySelectorAll('#rows tr')), kind=document.getElementById('kind'), query=document.getElementById('query');
                    let page=0; const size=100;
                    function render(){const q=query.value.trim().toLowerCase(), selected=rows.filter(r=>(!kind.value||r.dataset.kind===kind.value)&&(!q||r.textContent.toLowerCase().includes(q)));
                    page=Math.max(0,Math.min(page,Math.ceil(selected.length/size)-1)); rows.forEach(r=>r.hidden=true); selected.slice(page*size,(page+1)*size).forEach(r=>r.hidden=false);
                    document.getElementById('empty').hidden=selected.length>0;document.getElementById('total').textContent=`共 ${selected.length} 条 · 第 ${selected.length?page+1:0} / ${Math.ceil(selected.length/size)} 页`;
                    document.getElementById('prev').disabled=page===0;document.getElementById('next').disabled=(page+1)*size>=selected.length;}
                    kind.onchange=query.oninput=()=>{page=0;render()};document.getElementById('prev').onclick=()=>{page--;render()};document.getElementById('next').onclick=()=>{page++;render()};render();
                    </script></html>
                    """);
        }
    }
    private static String esc(String text) {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }
}
