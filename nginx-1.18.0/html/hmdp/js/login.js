(() => {
  "use strict";
  const $ = id => document.getElementById(id);
  const request = new URLSearchParams(location.search).get("returnTo") || "";
  const target = request.replace(/^\//, "");
  // Only allow known views and numeric detail IDs, never an arbitrary redirect URL.
  const allowed = /^(?:(?:ai|index|blog-edit|info|info-edit)\.html|(?:blog|shop)-detail\.html\?id=[1-9]\d*)$/;
  const destination = allowed.test(target) ? target : "index.html";
  const suffix = "?returnTo=" + encodeURIComponent(destination);
  if ($("returnToCode")) {
    $("returnToCode").href = "login.html" + suffix;
    return;
  }
  $("password").href = "login2.html" + suffix;

  const shots = [
    [$("photo").getAttribute("src"), "脆皮烤肉"],
    ["imgs/blogs/11/12/8b37d208-9414-4e78-b065-9199647bb3e3.jpg", "双蛋叉烧饭"],
    ["imgs/blogs/4/1/fa74a6d6-3026-4cb7-b0b6-35abb1e52d11.jpg", "港式西多士"]
  ];
  let frame = 0;
  function turn(direction) {
    frame = (frame + direction + shots.length) % shots.length;
    const [src, title] = shots[frame];
    const photo = $("photo");
    photo.src = src;
    photo.alt = title;
    $("caption").textContent = "0" + (frame + 1) + " / 03　" + title;
    if (photo.animate && !matchMedia("(prefers-reduced-motion: reduce)").matches) {
      photo.animate([{ opacity: .55, transform: "scale(1.04)" }, { opacity: 1, transform: "scale(1)" }],
        { duration: 500, easing: "ease-out" });
    }
  }
  $("prev").onclick = () => turn(-1);
  $("next").onclick = () => turn(1);

  const phone = $("phone");
  const code = $("code");
  const send = $("send");
  const submit = $("submit");
  const status = $("status");
  const deadlines = new Map();
  let interval;
  let busy = false;

  function message(text, invalid = false, field) {
    status.textContent = text;
    status.classList.toggle("error", invalid);
    if (field) field.focus();
  }

  function refresh() {
    const remaining = Math.ceil(((deadlines.get(phone.value) || 0) - Date.now()) / 1000);
    send.disabled = busy || remaining > 0;
    send.textContent = remaining > 0 ? remaining + " 秒后重发" : "发送验证码";
    if (remaining <= 0) clearInterval(interval);
  }

  function updateTimer() {
    clearInterval(interval);
    interval = setInterval(refresh, 1000);
    refresh();
  }

  phone.oninput = () => {
    code.value = "";
    message("");
    updateTimer();
  };
  code.oninput = () => message("");
  $("read").onchange = () => message("");

  function lock(state) {
    busy = state;
    phone.readOnly = code.readOnly = submit.disabled = state;
    refresh();
  }

  function checkPhone() {
    if (/^1[3-9]\d{9}$/.test(phone.value)) return true;
    message("请填写正确的 11 位手机号码。", true, phone);
    return false;
  }

  async function post(path, payload) {
    const abort = new AbortController();
    const timeout = setTimeout(() => abort.abort(), 12000);
    try {
      const response = await fetch("/api/user/" + path, {
        method: "POST",
        signal: abort.signal,
        headers: { "Content-Type": "application/json" },
        body: payload && JSON.stringify(payload)
      });
      if (!response.ok) throw new Error("服务暂时不可用，请稍后重试。");
      const result = await response.json();
      if (!result || !result.success) throw new Error(result?.errorMsg || "请求失败，请重试。");
      return result.data;
    } catch (error) {
      if (abort.signal.aborted) throw new Error("请求超时，请重新尝试。");
      if (error instanceof TypeError || error instanceof SyntaxError) {
        throw new Error("无法连接登录服务，请检查网络和服务状态。");
      }
      throw error;
    } finally {
      clearTimeout(timeout);
    }
  }

  send.onclick = async () => {
    if (busy || send.disabled || !checkPhone()) return;
    lock(true);
    message("");
    send.textContent = "发送中…";
    try {
      await post("code?phone=" + encodeURIComponent(phone.value));
      deadlines.set(phone.value, Date.now() + 60000);
      updateTimer();
      code.value = "";
      message("验证码已生成，2 分钟内有效。");
      code.focus();
    } catch (error) {
      message(error.message, true);
    } finally {
      lock(false);
    }
  };

  $("signIn").onsubmit = async event => {
    event.preventDefault();
    if (busy || !checkPhone()) return;
    if (!/^\d{6}$/.test(code.value)) return message("请输入 6 位数字验证码。", true, code);
    if (!$("read").checked) return message("请先阅读并同意登录与隐私说明。", true, $("read"));
    lock(true);
    submit.firstElementChild.textContent = "正在登录…";
    message("");
    try {
      const token = await post("login", { phone: phone.value, code: code.value });
      if (typeof token !== "string" || !token.trim()) throw new Error("没有收到登录凭证，请重试。");
      try {
        sessionStorage.setItem("token", token);
      } catch {
        throw new Error("浏览器禁止保存登录状态，请允许本站使用会话存储。");
      }
      location.replace(destination);
    } catch (error) {
      message(error.message, true);
      lock(false);
      submit.firstElementChild.textContent = "登录";
    }
  };

  const dialog = document.querySelector("dialog");
  function showInfo(isPrivacy) {
    $("dialogTitle").textContent = isPrivacy ? "登录与隐私说明" : "获取演示验证码";
    $("privacyInfo").hidden = !isPrivacy;
    $("codeInfo").hidden = isPrivacy;
    dialog.showModal();
  }
  $("notice").onclick = () => showInfo(true);
  $("help").onclick = () => showInfo(false);
})();
