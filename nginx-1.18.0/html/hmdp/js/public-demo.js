// Only the public image inserts this script, before the regular deferred scripts.
// The backend independently enforces the public route and method allowlist.
const HmdpPublicDemo = (() => {
  "use strict";
  const get = /^\/(?:shop-type\/list|shop\/of\/(?:name|type)|shop\/\d+|voucher\/list\/\d+|blog\/hot)$/;
  const post = new Set(["/ai/shop/ask", "/ai/agent/recommend-shop"]);

  async function request(path, body) {
    const sending = body !== undefined;
    if (!(sending ? post.has(path) : get.test(path.split("?")[0]))) {
      throw new Error("公开演示仅支持浏览、问店和推荐。");
    }
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 12000);
    try {
      const response = await fetch("/api" + path, {
        method: sending ? "POST" : "GET",
        headers: sending ? { "Content-Type": "application/json" } : {},
        body: sending ? JSON.stringify(body) : undefined,
        signal: controller.signal, credentials: "omit", cache: "no-store",
        referrerPolicy: "no-referrer", redirect: "error"
      });
      if (response.status === 429) throw new Error("操作太频繁，请稍等片刻再试。");
      if ([400, 413, 422].includes(response.status)) throw new Error("请缩短输入内容或调整筛选条件。");
      if (response.status === 404) throw new Error("没有找到这条示例资料。");
      if (!response.ok) throw new Error("演示服务暂时不可用，请稍后重试。");
      const result = await response.json();
      if (!result?.success || result.data == null) throw new Error("暂时无法读取示例资料。");
      return result;
    } catch (error) {
      if (controller.signal.aborted) throw new Error("请求超时，请稍后重试。");
      if (error instanceof TypeError || error instanceof SyntaxError) {
        throw new Error("无法连接演示服务，请稍后重试。");
      }
      throw error;
    } finally {
      clearTimeout(timeout);
    }
  }

  function localImage(path) {
    if (path === "/imgs/blogs/riding.svg" || path === "imgs/blogs/riding.svg") return path;
    return /^\/?imgs\/[a-z0-9_\/-]+\.(?:jpe?g|png|webp)$/i.test(path) ? path : "";
  }

  function badge(container) {
    if (!container) return;
    const label = document.createElement("span");
    label.className = "demo-label";
    label.title = "公开演示使用示例数据，店铺和优惠信息仅供体验。";
    const lead = document.createElement("span");
    lead.textContent = "公开演示 · ";
    label.append(lead, "示例数据");
    container.append(label);
  }

  // Remove controls before tab navigation is initialized, including hidden form fields.
  document.querySelectorAll(
    "#account,#publish,#mobilePost,#mobileAccount,#profile,#like,#follow," +
    "#loginStatus,#loginNotice,#tab-copy,#tab-chat,#assistant #copy,#chatbox"
  ).forEach(node => node.remove());
  badge(document.querySelector("#masthead .utilities, .sky nav, nav[aria-label='笔记导航']"));

  const assistant = document.getElementById("assistant");
  if (assistant) {
    assistant.autocomplete = "off";
    assistant.querySelectorAll("textarea").forEach(input => { input.maxLength = 300; });
    assistant.elements.typeId.max = "10";
    document.querySelector("#tab-agent").lastChild.textContent = "规则推荐";
    document.querySelector(".hero p").textContent = "查营业时间、看优惠，或用评分和人气筛选好店。";
    const label = document.createElement("p");
    label.className = "demo-source";
    label.textContent = "本地检索 · 规则推荐，不调用大模型";
    assistant.before(label);
    document.querySelector("footer").textContent = "公开演示仅使用示例数据。每次最多输入 300 个字符，请勿填写个人信息。";
  }

  return { request, localImage, badge };
})();
