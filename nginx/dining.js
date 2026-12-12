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
const orderMode = order => (order.mode === "DELIVERY" ? "外卖" : "堂食") + " · 门店 " + order.shop_id;
const itemText = item => item.name + " × " + item.quantity;
let selectedStatus;
let refreshTimer;
function orderControls(busy) {
    for (const id of ["order", "submit", "refresh"]) el(id).disabled = busy;
    el("pay").disabled = busy || selectedStatus !== "PENDING_PAYMENT";
    el("cancel").disabled = busy || !["ACCEPTED", "RESERVED", "PENDING_PAYMENT"].includes(selectedStatus);
}
el("order").value = sessionStorage.getItem("dining-last-order") || "";
function resetSelection() {
    clearTimeout(refreshTimer);
    selectedStatus = undefined;
    el("orderInfo").textContent = "";
    orderControls(false);
}
el("order").oninput = resetSelection;
function display(order) {
    el("order").value = order.id;
    selectedStatus = order.status;
    sessionStorage.setItem("dining-last-order", order.id);
    el("orderInfo").classList.remove("error");
    el("orderInfo").textContent = [
        orderMode(order) + " · " + states[order.status],
        (order.mode === "DELIVERY" ? "配送地址 " : "桌号 ") + order.destination,
        ...order.items.map(itemText), "合计 " + yuan(order.total_cents)
    ].join("\n");
}
async function submitOrder() {
    if (menuShop !== shop()) throw Error("请先加载当前门店的菜单。");
    const items = [...el("menu").querySelectorAll("input")].map(i => ({skuId:Number(i.dataset.sku), quantity:Number(i.value)})).filter(i=>i.quantity>0);
    const form = {shopId:shop(),mode:el("mode").value,destination:el("destination").value,items};
    const fingerprint = JSON.stringify(form);
    if (!checkout || checkout.fingerprint !== fingerprint) checkout = {fingerprint, requestId:crypto.randomUUID()};
    sessionStorage.setItem("dining-checkout", JSON.stringify(checkout));
    const order = await api("orders", {...form, requestId:checkout.requestId});
    sessionStorage.removeItem("dining-checkout"); checkout = null;
    el("menu").querySelectorAll("input").forEach(i=>{i.value=0;});
    return order;
}

async function orderAction(action, id = el("order").value.trim(), retries = 6) {
    if (el("order").disabled) return;
    clearTimeout(refreshTimer);
    orderControls(true);
    el("status").textContent = "";
    try {
        let order;
        if (action === "submit") {
            order = await submitOrder();
        } else {
            if (!id) throw Error("请输入订单号或从列表选择订单。");
            const path = "orders/" + encodeURIComponent(id);
            if (action !== "refresh") await api(path + "/" + action, undefined, "POST");
            order = await api(path);
        }
        const previous = selectedStatus;
        display(order);
        if (action !== "refresh" || (previous && previous !== order.status)) loadHistory();
        if (["ACCEPTED", "RESERVED"].includes(order.status)) {
            if (retries > 0) {
                refreshTimer = setTimeout(() => orderAction("refresh", order.id, retries - 1), 2000);
            } else {
                el("orderInfo").textContent += "\n订单仍在处理中，稍后可点击查询。";
            }
        }
    } catch (error) {
        selectedStatus = undefined;
        el("orderInfo").classList.add("error");
        el("orderInfo").textContent = error.message;
    } finally {
        orderControls(false);
    }
}
for (const id of ["submit","refresh","pay","cancel"]) el(id).onclick = () => orderAction(id);

function historyRow(order) {
    const row = document.createElement("li");
    const summary = document.createElement("div");
    summary.className = "summary";
    const title = document.createElement("strong");
    title.textContent = order.items.map(itemText).join("、");
    const meta = document.createElement("small");
    meta.textContent = orderMode(order) + " · " + order.created_at.replace("T", " ");
    summary.append(title, meta);
    const price = document.createElement("span");
    price.className = "price";
    price.textContent = yuan(order.total_cents);
    const state = document.createElement("span");
    state.className = "state";
    state.dataset.status = order.status;
    state.textContent = states[order.status];
    const open = document.createElement("button");
    open.textContent = "查看详情";
    open.className = "secondary";
    open.onclick = () => {
        if (el("order").disabled) return;
        el("order").value = order.id;
        resetSelection();
        selectedStatus = order.status;
        el("detailTitle").focus();
        orderAction("refresh", order.id);
    };
    row.append(summary, price, state, open);
    return row;
}

let historyRequest = 0;
let nextCursor;
async function loadHistory(cursor) {
    const current = ++historyRequest;
    const list = el("history");
    const message = el("historyStatus");
    const query = new URLSearchParams({limit: 5});
    if (el("filter").value) query.set("status", el("filter").value);
    if (cursor) query.set("cursor", cursor);
    else {
        list.replaceChildren();
        el("more").hidden = true;
    }
    message.textContent = "正在加载订单…";
    el("more").disabled = true;
    try {
        const page = await api("orders?" + query);
        // A slower page must never append to a newer filter or post-checkout refresh.
        if (current !== historyRequest) return;
        list.append(...page.orders.map(historyRow));
        nextCursor = page.nextCursor;
        el("more").hidden = !nextCursor;
        message.textContent = list.children.length ? "" : "没有符合条件的订单。";
    } catch (error) {
        if (current === historyRequest) message.textContent = error.message;
    } finally {
        if (current === historyRequest) el("more").disabled = false;
    }
}
for (const [value, label] of Object.entries(states)) el("filter").add(new Option(label, value));
el("filter").onchange = el("reload").onclick = () => loadHistory();
el("more").onclick = () => loadHistory(nextCursor);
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
if (sessionStorage.getItem("token")) loadHistory();
else el("historyStatus").textContent = "登录后可查看历史订单。";
