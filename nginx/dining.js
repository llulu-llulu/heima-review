"use strict";
const el = id => document.getElementById(id);
const yuan = cents => "¥" + (Number(cents) / 100).toFixed(2);
const shop = () => Number(el("shop").value);
const sessionId = sessionStorage.getItem("dining-session") || crypto.randomUUID();
sessionStorage.setItem("dining-session", sessionId);
let menuShop;
let checkout = JSON.parse(sessionStorage.getItem("dining-checkout") || "null");
const states = {ACCEPTED:"已受理", RESERVED:"已预留库存", PENDING_PAYMENT:"待支付", PAID:"已支付", CANCELLED:"已取消", REJECTED:"库存不足"};
async function api(path, body, method) {
    const response = await fetch("/api/dining/" + path, {
        method: method || (body === undefined ? "GET" : "POST"),
        headers: {"Content-Type":"application/json", authorization:sessionStorage.getItem("token") || ""},
        body:body === undefined ? undefined : JSON.stringify(body)
    });
    if (response.status === 401) throw Error("请先用页面右上角的入口登录，再返回点餐页。");
    if (!response.ok) throw Error("请求失败，HTTP " + response.status);
    const result = await response.json();
    if (!result.success) throw Error(result.errorMsg);
    return result.data;
}
function button(id, action) {
    el(id).addEventListener("click", async () => {
        el(id).disabled = true;
        el("status").textContent = "";
        try { await action(); }
        catch (error) { el("status").textContent = error.message; }
        finally { el(id).disabled = false; }
    });
}
button("load", async () => {
    const id = shop();
    const rows = await api("shops/" + id + "/menu");
    menuShop = id;
    el("menu").replaceChildren();
    rows.forEach(row => {
        const article = document.createElement("article");
        const label = document.createElement("div");
        const name = document.createElement("strong");
        name.textContent = row.name + "　" + yuan(row.price_cents);
        label.append(name, document.createTextNode(row.description));
        const qty = document.createElement("input");
        qty.type = "number"; qty.min = 0; qty.max = 99; qty.value = 0; qty.dataset.sku = row.id;
        qty.setAttribute("aria-label", row.name + "份数");
        article.append(label, qty); el("menu").append(article);
    });
    if (!rows.length) el("menu").textContent = "这家店还没有上架菜品。";
});
el("mode").onchange = () => { el("destinationLabel").textContent = el("mode").value === "DINE_IN" ? "桌号" : "配送地址"; };
function display(order) {
    el("order").value = order.id;
    sessionStorage.setItem("dining-last-order", order.id);
    el("orderInfo").textContent = [states[order.status] || order.status, ...order.items.map(i => i.name + " × " + i.quantity),
        "合计 " + yuan(order.total_cents)].join("\n");
}
button("submit", async () => {
    if (menuShop !== shop()) throw Error("请先加载当前门店的菜单。");
    const items = [...el("menu").querySelectorAll("input")].map(i => ({skuId:Number(i.dataset.sku), quantity:Number(i.value)})).filter(i=>i.quantity>0);
    const form = {shopId:shop(),mode:el("mode").value,destination:el("destination").value,items};
    const fingerprint = JSON.stringify(form);
    if (!checkout || checkout.fingerprint !== fingerprint) checkout = {fingerprint, requestId:crypto.randomUUID()};
    sessionStorage.setItem("dining-checkout", JSON.stringify(checkout));
    display(await api("orders", {...form, requestId:checkout.requestId}));
    sessionStorage.removeItem("dining-checkout"); checkout = null;
    el("menu").querySelectorAll("input").forEach(i=>{i.value=0;});
});
el("order").value = sessionStorage.getItem("dining-last-order") || "";
const orderPath = () => "orders/" + encodeURIComponent(el("order").value.trim());
button("refresh", async()=>display(await api(orderPath())));
for (const id of ["pay","cancel"]) button(id,async()=>{
    await api(orderPath() + "/" + id, undefined, "POST"); display(await api(orderPath()));
});
function evidence(rows) { return rows.map(i=>i.text + " [" + i.documentId + "]").join("\n"); }
button("search", async()=>{
    const data = await api("support/search?" + new URLSearchParams({shopId:shop(),query:el("question").value}));
    el("answer").textContent = evidence(data.references) || "没有匹配的资料。";
});
button("chat",async()=>{
    const data = await api("support/chat", {shopId:shop(),sessionId,question:el("question").value});
    el("answer").textContent = [data.answer, evidence(data.references)].filter(Boolean).join("\n\n");
    el("confirmations").replaceChildren();
    for (const proposal of data.pendingReservations) {
        const b = document.createElement("button");
        b.textContent = "确认预约 " + proposal.details.slot + " · " + proposal.details.guests + " 人";
        b.onclick = async()=>{
            b.disabled = true;
            try {const booking = await api("support/reservations/" + proposal.token + "/confirm", undefined, "POST");
                 el("status").textContent = "预约成功，编号 " + booking.id;}
            catch (error) {el("status").textContent = error.message; b.disabled=false;}
        };
        el("confirmations").append(b);
    }
});
el("load").click();
