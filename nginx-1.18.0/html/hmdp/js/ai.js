(function () {
  "use strict";
  const demo = document.querySelector('meta[name="hmdp-mode"][content="public-demo"]') ? HmdpPublicDemo : null;

  const modes = {
    ask: {
      path: "/ai/shop/ask", action: "开始问答", title: "店铺问答", filters: true,
      ideas: [
        ["商圈探店", "运河上街有哪些店？"],
        ["到店优惠", "103茶餐厅有哪些优惠券？"],
        ["本地美食", "杭州有哪些港式茶餐厅？"]
      ]
    },
    agent: {
      path: "/ai/agent/recommend-shop", action: "帮我推荐", title: "推荐清单", filters: true,
      ideas: [
        ["朋友聚餐", "有哪些适合朋友聚餐的店？"],
        ["看口碑", "推荐几家评分高、销量好的店。"],
        ["比优惠", "哪些店有优惠券？帮我比较一下。"]
      ]
    },
    copy: {
      path: "/ai/merchant/copywriting", action: "生成文案", title: "商家文案",
      ideas: [
        ["朋友圈", "写一段简短的朋友圈文案。"],
        ["新品宣传", "用一句话吸引顾客来尝鲜。"],
        ["店内海报", "拟一个短标题，附上活动说明。"]
      ]
    },
    chatbox: {
      path: "/ai/llm/chat", action: "生成回复", title: "助手回复",
      ideas: [
        ["探店笔记", "第一次写探店笔记，该怎么开头？"],
        ["美食摄影", "怎么用手机把食物拍得好看？"],
        ["聚会策划", "帮我安排一次周末朋友聚会。"]
      ]
    }
  };

  const $ = id => document.getElementById(id);
  const form = $("assistant");
  const fields = form.elements;
  const tabs = Array.from(document.querySelectorAll("[role=tab]"));
  const send = form.querySelector(".send");
  const result = $("result");
  let current;
  let expired = false;

  function element(tag, text, className) {
    const node = document.createElement(tag);
    if (text != null) node.textContent = text;
    if (className) node.className = className;
    return node;
  }

  function getToken() {
    if (demo) return "";
    try {
      return sessionStorage.getItem("token") || localStorage.getItem("token") ||
        sessionStorage.getItem("hmdp-token") || localStorage.getItem("hmdp-token") || "";
    } catch (_) {
      return "";
    }
  }

  function updateAccount() {
    if (demo) return;
    const signedIn = !!getToken() && !expired;
    $("loginStatus").href = signedIn ? "info.html" : "login.html?returnTo=ai.html";
    $("loginStatus").textContent = signedIn ? "个人中心" : "登录";
    $("loginNotice").hidden = signedIn;
    $("loginNotice").textContent = expired ? "请重新登录" : "登录后即可使用";
  }

  function selectTab(tab) {
    current = tab.getAttribute("aria-controls");
    const mode = modes[current];
    tabs.forEach(item => {
      item.setAttribute("aria-selected", String(item === tab));
      item.tabIndex = item === tab ? 0 : -1;
      const panel = $(item.getAttribute("aria-controls"));
      panel.hidden = item !== tab;
      panel.querySelectorAll("input,textarea").forEach(input => { input.disabled = panel.hidden; });
    });
    if (!demo) fields.shopId.required = current === "copy";
    $("filters").hidden = !mode.filters;
    $("fields").hidden = !mode.filters || $("filters").getAttribute("aria-expanded") !== "true";
    fields.limit.disabled = fields.typeId.disabled = !mode.filters;
    $("exampleTitle").textContent = current === "copy" ? "补充文案要求" : "你可以这样问";
    $("ideas").replaceChildren(...mode.ideas.map(([title, text]) => {
      const button = element("button");
      const label = element("span");
      label.append(element("b", title), element("small", text));
      button.append(label);
      button.onclick = () => {
        const prompt = $(current).querySelector("textarea");
        prompt.value = text;
        prompt.focus();
      };
      return button;
    }));
    render();
  }

  function toggleFilters(open) {
    $("fields").hidden = !open;
    $("filters").setAttribute("aria-expanded", String(open));
  }

  function updateFilterLabel() {
    const limit = fields.limit.value;
    const type = fields.typeId.value;
    $("filters").querySelector("span").textContent =
      (limit ? "最多 " + limit + " 条" : "筛选条件") + (type ? " · 已分类" : "");
  }

  function buildRequest() {
    const body = {};
    for (const [key, value] of new FormData(form)) {
      if (!value && key === "typeId") continue;
      const name = current === "agent" && key === "limit" ? "maxCandidates" : key;
      body[name] = fields[key].type === "number" ? Number(value) : value.trim();
    }
    return body;
  }

  async function requestAi(path, body) {
    if (demo) return demo.request(path, body);
    const token = getToken();
    if (!token || expired) throw new Error("请先登录，再使用 AI 生活助手。");
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 45000);
    try {
      const response = await fetch("/api" + path, {
        method: "POST",
        signal: controller.signal,
        headers: { "Content-Type": "application/json;charset=UTF-8", authorization: token },
        body: JSON.stringify(body)
      });
      if (response.status === 401) {
        expired = true;
        updateAccount();
        throw new Error("登录已失效，请重新登录。");
      }
      if (!response.ok) throw new Error("服务暂时不可用，请稍后重试。");
      const json = await response.json();
      if (!json || !json.success || !json.data) {
        throw new Error((json && json.errorMsg) || "暂时没有收到回答，请重试。");
      }
      return json;
    } catch (error) {
      if (controller.signal.aborted) throw new Error("等待超过 45 秒，请稍后再试。");
      if (error instanceof SyntaxError) throw new Error("无法读取回复，请检查服务配置。");
      if (error instanceof TypeError) throw new Error("无法连接服务，请检查网络后重试。");
      throw error;
    } finally {
      clearTimeout(timeout);
    }
  }

  function renderShops(shops) {
    if (!shops || !shops.length) return;
    const list = element("div", null, "shops");
    shops.forEach(shop => {
      const link = element("a");
      link.href = "shop-detail.html?id=" + encodeURIComponent(shop.id);
      const facts = [
        shop.score != null && (shop.score / 10).toFixed(1) + " 分",
        shop.avgPrice != null && "人均 ¥" + shop.avgPrice,
        shop.area
      ].filter(Boolean);
      link.append(element("b", shop.name || "查看店铺"), element("small", facts.join(" · ")));
      list.append(link);
    });
    result.append(list);
  }

  function renderReferences(references, evidence) {
    if (!references || !references.length) return;
    const details = element("details");
    details.open = references.length <= 5;
    const list = element("div", null, "references");
    const types = { shop: "店铺", blog: "探店笔记", voucher: "优惠券" };
    references.forEach(raw => {
      const match = /^(shop|blog|voucher):(\d+)(?::(.+))?$/.exec(raw);
      if (!match) {
        list.append(element("span", raw));
        return;
      }
      const [, type, id, title] = match;
      const label = types[type] + (title ? " · " + title : " #" + id);
      const excerpt = evidence && evidence[raw];
      const container = excerpt ? element("div", null, "evidence") : list;
      if (type === "voucher") {
        container.append(element("span", label));
      } else {
        const link = element("a", label + " ↗");
        link.href = type + "-detail.html?id=" + id;
        container.append(link);
      }
      if (excerpt) {
        container.append(element("small", excerpt));
        list.append(container);
      }
    });
    details.append(element("summary", "参考来源（" + references.length + "）"), list);
    result.append(details);
  }

  function renderAnswer(mode) {
    const data = mode.json.data;
    const answer = data.answer || data.content || "暂无内容";
    const heading = element("h2", data.title || mode.title);
    const copy = element("button", "复制正文", "copy");
    copy.onclick = async () => {
      try {
        await navigator.clipboard.writeText(answer);
        copy.textContent = "已复制";
      } catch (_) {
        copy.textContent = "请选中正文复制";
      }
    };
    heading.append(copy);
    result.append(heading, element("p", answer, data.success === false ? "warning" : ""));
    if (data.needMoreInfo) result.append(element("small", "试着补充店名、商圈或品类，再问一次。"));
    renderShops(data.recommendedShops || data.shops);
    if (data.sellingPoints) result.append(element("p", data.sellingPoints.join(" · ")));
    if (data.reasons) data.reasons.forEach(reason => result.append(element("small", reason)));
    if (data.riskTips) result.append(element("small", data.riskTips.join("。")));
    renderReferences(data.references, data.evidence);
    if (demo) return;
    const info = [
      data.model,
      data.latencyMs != null && data.latencyMs + " ms",
      data.estimatedTokens != null && "预计 " + data.estimatedTokens + " tokens",
      data.confidence != null && "检索置信度 " + Number(data.confidence).toFixed(2),
      data.usedTools && data.usedTools.length && "使用 " + data.usedTools.length + " 种工具"
    ].filter(Boolean);
    if (info.length) result.append(element("small", info.join(" · ")));
    const details = element("details");
    details.append(element("summary", "查看接口响应"), element("pre", JSON.stringify(mode.json, null, 2)));
    result.append(details);
  }

  function render() {
    const mode = modes[current];
    send.disabled = !!mode.busy;
    send.querySelector("span").textContent = mode.busy ? "生成中…" : mode.action;
    result.hidden = !mode.busy && !mode.error && !mode.json;
    result.replaceChildren();
    if (mode.busy) {
      result.append(element("span", "正在整理回答，请稍候…"));
    } else if (mode.error) {
      const warning = element("div", mode.error, "warning");
      if (!demo && (!getToken() || expired)) {
        const link = element("a", "去登录 →");
        link.href = "login.html?returnTo=ai.html";
        warning.append(link);
      }
      result.append(warning);
    } else if (mode.json) {
      renderAnswer(mode);
    }
  }

  tabs.forEach((tab, i) => {
    tab.onclick = () => selectTab(tab);
    tab.onkeydown = event => {
      const next = { ArrowRight: i + 1, ArrowLeft: i - 1, Home: 0, End: tabs.length - 1 }[event.key];
      if (next == null) return;
      event.preventDefault();
      const target = tabs[(next + tabs.length) % tabs.length];
      selectTab(target);
      target.focus();
    };
  });

  $("filters").onclick = () => toggleFilters($("fields").hidden);
  $("fields").oninput = updateFilterLabel;
  $("fields").addEventListener("invalid", () => toggleFilters(true), true);
  form.onkeydown = event => {
    if ((event.ctrlKey || event.metaKey) && event.key === "Enter") form.requestSubmit();
  };
  form.onsubmit = async event => {
    event.preventDefault();
    const mode = modes[current];
    if (mode.busy) return;
    const prompt = $(current).querySelector("textarea");
    if (current !== "copy" && !prompt.value.trim()) {
      prompt.setCustomValidity("请先写下你的问题。");
      prompt.reportValidity();
      prompt.setCustomValidity("");
      return;
    }
    mode.busy = true;
    mode.error = mode.json = null;
    render();
    try {
      mode.json = await requestAi(mode.path, buildRequest());
    } catch (error) {
      mode.error = error.message;
    } finally {
      mode.busy = false;
      if (mode === modes[current]) render();
    }
  };

  if (demo) {
    const question = new URLSearchParams(location.hash.slice(1)).get("question") ||
      new URLSearchParams(location.search).get("question");
    if (question) {
      $("shopQuestion").value = question.slice(0, $("shopQuestion").maxLength);
      history.replaceState(null, "", location.pathname);
    }
    selectTab(tabs[0]);
    return;
  }

  // Keep the active question across the same-tab login round trip, never auto-submit.
  const draftKey = "hmdp-assistant-draft";
  document.addEventListener("click", event => {
    if (!event.target.closest('a[href^="login.html"]')) return;
    const values = Object.fromEntries(new FormData(form));
    try {
      sessionStorage.setItem(draftKey, JSON.stringify({ current, values, time: Date.now() }));
    } catch (_) { /* Session storage can be disabled. */ }
  });
  let start = tabs[0];
  const question = new URLSearchParams(location.search).get("question");
  try {
    const draft = JSON.parse(sessionStorage.getItem(draftKey) || "null");
    sessionStorage.removeItem(draftKey);
    if (draft && !question && getToken() && Date.now() - draft.time < 15 * 60000) {
      start = tabs.find(t => t.getAttribute("aria-controls") === draft.current) || start;
      for (const input of form.querySelectorAll("input,textarea")) {
        const value = draft.values[input.name];
        if (typeof value === "string") input.value = value;
      }
    }
  } catch (_) { /* Use the default prompt. */ }
  if (question) $("shopQuestion").value = question.slice(0, $("shopQuestion").maxLength);
  updateFilterLabel();
  updateAccount();
  selectTab(start);
})();
