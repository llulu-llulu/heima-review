(() => {
  "use strict";
  const demo = document.querySelector('meta[name="hmdp-mode"][content="public-demo"]') ? HmdpPublicDemo : null;
  const $ = selector => document.querySelector(selector);
  const id = new URLSearchParams(location.search).get("id");
  const validId = value => /^[1-9]\d*$/.test(value);
  const login = "login.html?returnTo=" + encodeURIComponent("blog-detail.html?id=" + id);
  const errorBox = $("#status");
  const account = $("#profile");
  const follow = $("#follow");
  const like = $("#like");
  let token = "";
  let timer;
  if (!demo) {
    try { token = sessionStorage.getItem("token") || ""; } catch (_) {}
  }

  function element(tag, text, className) {
    const node = document.createElement(tag);
    if (text != null) node.textContent = text;
    if (className) node.className = className;
    return node;
  }

  function notice(message) {
    clearTimeout(timer);
    $("#toast").textContent = message;
    $("#toast").hidden = false;
    timer = setTimeout(() => { $("#toast").hidden = true; }, 2800);
  }

  function setAccount() {
    if (demo) return;
    account.href = token ? "info.html" : login;
    account.textContent = token ? "我的" : "登录";
  }

  function fail(message, label, url) {
    errorBox.hidden = false;
    $("#status p").textContent = message;
    const link = $("#status a");
    link.hidden = false;
    link.href = url;
    link.textContent = label;
  }

  async function request(path, method = "GET") {
    if (demo) return (await demo.request(path)).data;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 10000);
    try {
      const response = await fetch("/api" + path, {
        method,
        headers: token ? { authorization: token } : {},
        signal: controller.signal
      });
      if (response.status === 401) {
        token = "";
        setAccount();
        throw new Error("登录已失效，请重新登录。");
      }
      if (!response.ok) throw new Error("暂时无法连接服务");
      const result = await response.json();
      if (!result.success) throw new Error(result.errorMsg || "暂时无法读取数据");
      return result.data;
    } catch (error) {
      if (error.name === "AbortError") throw new Error("请求超时，请稍后重试。");
      if (error instanceof TypeError || error instanceof SyntaxError) throw new Error("服务暂时不可用，请稍后重试。");
      throw error;
    } finally {
      clearTimeout(timeout);
    }
  }

  function imageUrl(path) {
    if (!path || !path.trim()) return "";
    if (demo) return demo.localImage(path.trim());
    try {
      const url = new URL(path, location.href);
      return /^https?:$/.test(url.protocol) ? url.href : "";
    } catch (_) { return ""; }
  }

  function avatar(icon, name) {
    const fallback = element("span", Array.from(name || "访")[0], "avatar");
    if (!imageUrl(icon)) return fallback;
    const image = element("img", null, "avatar");
    image.alt = "";
    image.onerror = () => image.replaceWith(fallback);
    image.src = imageUrl(icon);
    return image;
  }

  function renderGallery(images) {
    const gallery = $("#gallery");
    const photos = String(images || "").split(",").map(imageUrl).filter(Boolean);
    if (!photos.length) {
      gallery.hidden = true;
      $("article").classList.add("text-only");
      return;
    }
    const rail = $("#rail");
    const thumbs = $("#thumbs");
    const dialog = $("dialog");
    const expand = $("#expand");
    const motion = matchMedia("(prefers-reduced-motion: reduce)");
    let active = 0;
    let drag;

    function go(to, instant = false) {
      const index = (to + photos.length) % photos.length;
      rail.scrollTo({left: rail.clientWidth * index, behavior: instant || motion.matches ? "instant" : "smooth"});
    }

    function select(index) {
      active = index;
      $(".counter").textContent = [index + 1, photos.length].map(n => String(n).padStart(2, "0")).join(" / ");
      Array.from(thumbs.children).forEach((thumb, i) => thumb.setAttribute("aria-current", String(index === i)));
      const thumb = thumbs.children[index];
      thumbs.scrollLeft = thumb.offsetLeft - (thumbs.clientWidth - thumb.offsetWidth) / 2;
    }

    photos.forEach((src, index) => {
      const slide = element("div");
      const image = element("img");
      image.alt = "笔记照片 " + (index + 1);
      image.onerror = () => { slide.textContent = "这张照片暂时无法显示"; };
      image.src = src;
      slide.append(image);
      rail.append(slide);
      const thumb = element("button");
      thumb.setAttribute("aria-label", "查看第 " + (index + 1) + " 张照片");
      const preview = element("img");
      preview.alt = "";
      preview.onerror = () => { thumb.textContent = index + 1; };
      preview.src = src;
      thumb.append(preview);
      thumb.onclick = () => go(index);
      thumbs.append(thumb);
    });
    if (photos.length === 1) {
      for (const selector of [".prev", ".next", "#thumbs", ".counter"]) $(selector).hidden = true;
    }
    $(".prev").onclick = () => go(active - 1);
    $(".next").onclick = () => go(active + 1);
    rail.onscroll = () => {
      if (!rail.clientWidth) return;
      const index = Math.round(rail.scrollLeft / rail.clientWidth);
      if (index !== active && index >= 0 && index < photos.length) select(index);
    };
    gallery.onkeydown = event => {
      if (!["ArrowLeft", "ArrowRight"].includes(event.key)) return;
      event.preventDefault();
      go(active + (event.key === "ArrowRight" ? 1 : -1));
    };

    // Touch and trackpads use native scroll-snap. Mouse drag shares the same scroll offset.
    rail.onpointerdown = event => {
      if (event.pointerType !== "mouse" || event.button || photos.length < 2) return;
      drag = { x: event.clientX, left: rail.scrollLeft, index: active };
      rail.setPointerCapture(event.pointerId);
      rail.classList.add("drag");
    };
    rail.onpointermove = event => {
      if (drag) rail.scrollLeft = drag.left + drag.x - event.clientX;
    };
    rail.onlostpointercapture = () => {
      if (!drag) return;
      const delta = rail.scrollLeft - drag.left;
      const to = drag.index + (Math.abs(delta) > rail.clientWidth * .14 ? Math.sign(delta) : 0);
      drag = null;
      rail.classList.remove("drag");
      go(to);
    };

    function setExpanded(open) {
      expand.setAttribute("aria-label", open ? "收起照片" : "放大照片");
      $("#expand use").setAttribute("href", open ? "#close" : "#zoom");
      go(active, true);
      expand.focus({preventScroll: true});
    }
    expand.onclick = () => {
      if (dialog.open) return dialog.close();
      dialog.append(gallery);
      dialog.showModal();
      setExpanded(true);
    };
    dialog.onclose = () => {
      $("article").prepend(gallery);
      setExpanded(false);
    };
    new ResizeObserver(() => go(active, true)).observe(rail);
    select(0);
  }

  function renderBody(blog) {
    const title = blog.title || "探店笔记";
    document.title = title + " · 黑马点评";
    $("h1").textContent = title;
    // Only line breaks are structural. Treat all other user-authored content as plain text.
    const text = String(blog.content || "").replace(/<br\s*\/?\s*>/gi, "\n")
      .replace(/\\r\\n|\\n|\r\n?/g, "\n").replace(/-{8,}/g, "\n\n---\n\n");
    for (const block of text.split(/\n\s*\n/)) {
      if (block.trim()) $("#body").append(block.trim() === "---" ? element("hr") : element("p", block.trim()));
    }
    const name = blog.name || "探店作者";
    const byline = element("span");
    byline.append(element("strong", name));
    if (blog.createTime) {
      const date = new Date(blog.createTime);
      if (!Number.isNaN(date.getTime())) {
        byline.append(element("time", date.toLocaleDateString("zh-CN", {year: "numeric", month: "long", day: "numeric"})));
      }
    }
    $("#author").append(avatar(blog.icon, name), byline);
    if (!demo && validId(blog.userId)) $("#author").href = "other-info.html?id=" + blog.userId;
  }

  async function renderShop(shopId) {
    if (!validId(shopId)) return;
    $("#shop").href = "shop-detail.html?id=" + shopId;
    $("#shop strong").textContent = "查看店铺";
    $("aside").hidden = false;
    try {
      const shop = await request("/shop/" + shopId);
      $("#shop strong").textContent = shop.name;
      $("#shop small").textContent = [
        shop.score != null && (shop.score / 10).toFixed(1) + " 分",
        shop.avgPrice != null && "人均 ¥" + shop.avgPrice,
        shop.area
      ].filter(Boolean).join(" · ");
    } catch (error) {
      $("#shop small").textContent = demo ? error.message : "暂时无法载入店铺资料";
    }
  }

  async function renderReaders() {
    if (!token) return;
    const container = $("#readers");
    try {
      const users = await request("/blog/likes/" + id);
      container.hidden = !users?.length;
      container.replaceChildren();
      if (container.hidden) return;
      for (const user of users) {
        const person = element("a");
        person.href = "other-info.html?id=" + encodeURIComponent(user.id);
        person.setAttribute("aria-label", user.nickName || "查看读者");
        person.append(avatar(user.icon, user.nickName));
        container.append(person);
      }
      container.append(element("small", "喜欢这篇笔记"));
    } catch (_) { container.hidden = true; }
  }

  function renderLikes(blog) {
    const liked = !!blog.isLike;
    like.setAttribute("aria-pressed", String(liked));
    like.setAttribute("aria-label", liked ? "取消点赞" : "点赞");
    $("#like span").textContent = blog.liked ?? 0;
    like.hidden = false;
  }

  if (!demo) like.onclick = async () => {
    if (!token) return location.assign(login);
    like.disabled = true;
    try {
      await request("/blog/like/" + id, "PUT");
      renderLikes(await request("/blog/" + id));
      renderReaders();
    } catch (error) {
      notice(error.message);
    } finally {
      like.disabled = false;
    }
  };

  async function initFollow(userId) {
    if (!validId(userId)) return;
    let followed;
    const show = () => {
      follow.hidden = false;
      follow.textContent = followed ? "已关注" : "＋ 关注";
      follow.setAttribute("aria-pressed", String(!!followed));
    };
    if (token) {
      try {
        const me = await request("/user/me");
        if (String(userId) === String(me.id)) {
          $("#author").href = "info.html";
          return;
        }
        followed = await request("/follow/or/not/" + userId);
      } catch (_) {
        if (token) return;
      }
    }
    show();
    follow.onclick = async () => {
      if (!token) return location.assign(login);
      follow.disabled = true;
      try {
        await request("/follow/" + userId + "/" + !followed, "PUT");
        followed = !followed;
        show();
        notice(followed ? "已关注作者" : "已取消关注");
      } catch (error) {
        notice(error.message);
      } finally {
        follow.disabled = false;
      }
    };
  }

  $("#copy").onclick = async () => {
    try {
      await navigator.clipboard.writeText(location.href);
      notice("链接已复制");
    } catch (_) {
      notice("复制失败，请复制浏览器地址栏中的链接。");
    }
  };

  $("#goBack").onclick = event => {
    if (document.referrer && new URL(document.referrer).origin === location.origin &&
        !new URL(document.referrer).pathname.endsWith("/login.html") && history.length > 1) {
      event.preventDefault();
      history.back();
    }
  };

  function progress() {
    const length = document.documentElement.scrollHeight - innerHeight;
    $("#reading").style.transform = "scaleX(" + (length > 0 ? Math.min(1, Math.max(0, scrollY / length)) : 1) + ")";
  }

  async function start() {
    if (!validId(id)) return fail("笔记链接不完整。", "回到首页", "index.html");
    setAccount();
    try {
      let blog;
      if (token) {
        try { blog = await request("/blog/" + id); }
        catch (error) { if (token) throw error; }
      }
      if (!token) {
        // Keep guest access on the public feed, including cards loaded after scrolling.
        const from = Number(new URLSearchParams(location.search).get("page"));
        const page = Number.isSafeInteger(from) && from > 1 ? from : 1;
        const feed = await request("/blog/hot?current=" + page);
        blog = feed.find(item => String(item.id) === id);
        if (!demo && !blog) return fail("这篇笔记未在热门列表中，登录后可查看详情。", "登录后继续", login);
      }
      if (!blog) return fail("没有找到这篇笔记。", "回到首页", "index.html");
      errorBox.hidden = true;
      $("article").hidden = false;
      $("#copy").hidden = false;
      renderGallery(blog.images);
      renderBody(blog);
      renderShop(blog.shopId);
      if (!demo) {
        renderLikes(blog);
        renderReaders();
        initFollow(blog.userId);
      }
      new ResizeObserver(progress).observe(document.body);
      window.addEventListener("scroll", progress, { passive: true });
    } catch (error) {
      fail(error.message, "重新加载", location.href);
    }
  }
  start();
})();
