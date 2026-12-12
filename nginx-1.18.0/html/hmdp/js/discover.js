(() => {
  "use strict";
  const demo = document.querySelector('meta[name="hmdp-mode"][content="public-demo"]') ? HmdpPublicDemo : null;
  const $ = id => document.getElementById(id);
  const tag = (type, text, cls) => {
    const node = document.createElement(type);
    if (text != null) node.textContent = text;
    if (cls) node.className = cls;
    return node;
  };
  const svgNS = "http://www.w3.org/2000/svg";
  function icon(name) {
    const shape = document.createElementNS(svgNS, "svg");
    const use = document.createElementNS(svgNS, "use");
    shape.setAttribute("class", "ic ic-" + name);
    shape.setAttribute("aria-hidden", "true");
    use.setAttribute("href", "#hm-" + name);
    shape.append(use);
    return shape;
  }
  function link(text, url, cls) {
    const node = tag("a", text, cls);
    node.href = url;
    return node;
  }
  function button(name, title, fn, cls) {
    const el = tag("button", "", cls);
    el.setAttribute("aria-label", title);
    el.append(icon(name));
    el.onclick = fn;
    return el;
  }
  function image(src, alt = "") {
    const el = new Image();
    el.alt = alt;
    el.loading = "lazy";
    el.src = demo ? demo.localImage(src) || "imgs/icons/default-icon.png" : src;
    el.onerror = () => {
      el.onerror = null;
      el.src = el.closest(".byline") ? "imgs/icons/default-icon.png" : $("still").src;
    };
    return el;
  }
  const token = () => {
    if (demo) return "";
    try { return sessionStorage.getItem("token") || ""; } catch (_) { return ""; }
  };
  if (token()) {
    $("account").href = $("mobileAccount").href = "info.html";
    $("account").querySelector("span").textContent = "我的";
  } else if (!demo) {
    $("publish").href = $("mobilePost").href = "login.html?returnTo=blog-edit.html";
  }
  async function api(path, method = "GET") {
    if (demo) return demo.request(path);
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 8000);
    try {
      const headers = token() ? {authorization: token()} : {};
      const response = await fetch("/api" + path, {headers, method, signal: controller.signal});
      if (response.status === 401) {
        location.href = "login.html?returnTo=index.html";
        throw Error("请重新登录");
      }
      if (!response.ok) throw Error("暂时无法访问服务");
      const result = await response.json();
      if (!result.success) throw Error(result.errorMsg || "请求失败");
      return result;
    } finally { clearTimeout(timeout); }
  }

  let timer;
  function toast(message) {
    $("toast").textContent = message;
    $("toast").classList.add("visible");
    clearTimeout(timer);
    timer = setTimeout(() => $("toast").classList.remove("visible"), 2300);
  }

  // The covers are editorial links to the included public journal entries.
  const thumbs = Array.from(document.querySelectorAll(".thumbnails button"));
  const stories = [
    [4, "西餐", "花园里的", "战斧牛排", demo ? "在乐堤港的花园露台，等炭火和晚风一起上桌。" : "延安路的花园餐厅，藏着一顿炭火与鲜花相伴的晚餐。"],
    [5, "港式小馆", "一碗地道的", "黯然销魂饭", demo ? "两颗煎蛋、一碗叉烧，在大关吃一口老港味。" : "叉烧、溏心蛋和热米饭，在乐堤港吃一口老港味。"],
    [6, "户外体验", "这个周末", "去骑马", "换上骑靴，从马背上看杭州的周末。"]
  ].map(([id, category, a, b, text], index) => {
    const thumb = thumbs[index].firstElementChild;
    const img = thumb.getAttribute("src");
    // WebGL rasterizes an SVG at the displayed element size. Keep it independent of the tiny thumbnail.
    let photo = thumb;
    if (img.endsWith(".svg")) {
      photo = new Image();
      photo.src = thumb.src;
    }
    return { id, category, a, b, text, photo, title: a + b, img };
  });
  const motion = matchMedia("(prefers-reduced-motion: reduce)");
  const effects = !motion.matches && window.CoverFX ? CoverFX.mount($("lens")) : null;
  let current = 0, pending = 0, serial = 0, started = 0, elapsed = 0, raf = 0;
  let playing = !motion.matches, visible = true;
  const duration = 10500;
  const noteUrl = (id, sourcePage) => "blog-detail.html?id=" + encodeURIComponent(id) +
    (Number.isSafeInteger(sourcePage) && sourcePage > 1 ? "&page=" + sourcePage : "");
  const isModal = () => !!document.querySelector("dialog[open]");
  function tick(now) {
    if (started) elapsed += Math.min(120, now - started);
    started = now;
    $("elapsed").style.transform = "scaleX(" + Math.min(elapsed / duration, 1) + ")";
    if (elapsed >= duration) {
      elapsed = 0;
      change(pending + 1, 1);
    }
    raf = requestAnimationFrame(tick);
  }
  function schedule() {
    cancelAnimationFrame(raf);
    started = 0;
    $("playing").setAttribute("aria-label", playing ? "暂停轮播" : "播放轮播");
    $("playing").replaceChildren(icon(playing ? "pause" : "play"));
    if (playing && visible && !document.hidden && !isModal()) raf = requestAnimationFrame(tick);
  }
  async function change(index, direction, initial = false) {
    pending = (index + stories.length) % stories.length;
    const ticket = ++serial;
    const story = stories[pending];
    try { await story.photo.decode(); } catch (_) { /* CSS background remains available */ }
    if (ticket !== serial) return;
    if (story.photo.naturalWidth) {
      $("still").src = story.photo.src;
      if (effects) effects.show(story.photo, direction);
    }
    current = pending;
    $("elapsed").style.transform = "scaleX(0)";
    elapsed = 0;
    thumbs.forEach((el, i) => el.setAttribute("aria-pressed", i === current));
    $("read").href = noteUrl(story.id);
    $("no").textContent = "0" + (current + 1);
    $("category").textContent = story.category;
    $("lineA").textContent = story.a;
    $("lineB").textContent = story.b;
    $("summary").textContent = story.text;
    syncSaves();
    if (!initial && !motion.matches) {
      ["lineA", "lineB", "summary"].forEach((id, order) => {
        const el = $(id);
        el.getAnimations().forEach(a => a.cancel());
        el.animate([{opacity: 0, transform: "translateY(18px)", clipPath: "inset(0 0 95%)"},
          {opacity: 1, transform: "none", clipPath: "inset(0)"}],
          {duration: 600, delay: order * 65, fill: "backwards", easing: "cubic-bezier(.2,.72,.16,1)"});
      });
    }
  }
  $("playing").onclick = () => { playing = !playing; schedule(); };
  $("prev").onclick = () => change(pending - 1, -1);
  $("next").onclick = () => change(pending + 1, 1);
  thumbs.forEach((b, i) => b.onclick = () => change(i, i > current ? 1 : -1));
  let touch;
  $("cover").addEventListener("touchstart", e => {
    touch = e.touches.length === 1 ? e.touches[0] : null;
  }, {passive: true});
  $("cover").addEventListener("touchend", e => {
    if (!touch) return;
    const dx = touch.clientX - e.changedTouches[0].clientX;
    const dy = touch.clientY - e.changedTouches[0].clientY;
    if (Math.abs(dx) > Math.max(42, 1.5 * Math.abs(dy))) {
      change(pending + Math.sign(dx), Math.sign(dx));
    }
    touch = null;
  });
  motion.addEventListener("change", () => { playing = !motion.matches; schedule(); });
  document.addEventListener("visibilitychange", schedule);
  new IntersectionObserver(([entry]) => {
    visible = entry.isIntersecting;
    schedule();
  }).observe($("cover"));

  const bookmarkKey = demo ? "heima.demo.saved.v1" : "heima.saved.notes.v1";
  let saved = [];
  try {
    const stored = JSON.parse(localStorage.getItem(bookmarkKey));
    if (Array.isArray(stored)) saved = stored.filter(s => s && Number.isSafeInteger(s.id) && s.title);
  } catch (_) { /* Keep in-memory bookmarks when storage is unavailable. */ }
  function syncSaves() {
    $("favorite").dataset.save = stories[current].id;
    document.querySelectorAll("[data-save]").forEach(b => {
      const marked = saved.some(item => item.id === Number(b.dataset.save));
      b.setAttribute("aria-pressed", marked);
      b.setAttribute("aria-label", marked ? "取消收藏" : "收藏笔记");
    });
  }
  function toggleSave(item) {
    const removed = saved.some(s => s.id === item.id);
    if (removed) saved = saved.filter(s => s.id !== item.id);
    else saved.unshift({id:item.id, title:item.title, img:item.img, sourcePage:item.sourcePage});
    try { localStorage.setItem(bookmarkKey, JSON.stringify(saved)); }
    catch (_) { $("saved").querySelector("small").textContent = "当前仅在本页保留收藏"; }
    syncSaves();
    if ($("saved").open) renderSaved();
    else toast(removed ? "已取消收藏" : "已加入收藏");
  }
  $("favorite").onclick = () => toggleSave(stories[current]);
  function renderSaved() {
    const box = $("collection");
    box.replaceChildren();
    if (!saved.length) box.append(tag("p", "还没有收藏。点一下笔记上的书签，就能在这里找到它。"));
    saved.forEach(item => {
      const row = tag("div", "", "pair");
      row.append(image(item.img), link(item.title, noteUrl(item.id, item.sourcePage)), button("close", "移除收藏", () => toggleSave(item)));
      box.append(row);
    });
  }
  function openDialog(dialog) {
    dialog.showModal();
    schedule();
  }
  $("mobileSaved").onclick = $("showSaved").onclick = () => { renderSaved(); openDialog($("saved")); };
  for (const dialog of document.querySelectorAll("dialog")) {
    dialog.querySelector("[data-close]").onclick = () => dialog.close();
    dialog.onclose = schedule;
    dialog.onclick = e => {
      const rect = dialog.getBoundingClientRect();
      if (e.target === dialog && (e.clientX < rect.left || e.clientX > rect.right ||
          e.clientY < rect.top || e.clientY > rect.bottom)) dialog.close();
    };
  }
  let searchTimer, searchId = 0;
  function search() {
    const key = $("query").value.trim();
    const box = $("matches"), id = ++searchId;
    clearTimeout(searchTimer);
    const ask = demo ? "ai.html#question=" : "ai.html?question=";
    $("ask").href = key ? ask + encodeURIComponent(key) : "ai.html";
    box.replaceChildren();
    if (!key) {
      box.append(tag("p", "试试这些关键词"));
      ["茶餐厅", "火锅", "运河上街", "KTV"].forEach(word => {
        const chip = tag("button", word, "chip");
        chip.onclick = () => { $("query").value = word; search(); $("query").focus(); };
        box.append(chip);
      });
      return;
    }
    box.append(tag("p", "查找中…"));
    searchTimer = setTimeout(async () => {
      try {
        const {data} = await api("/shop/of/name?name=" + encodeURIComponent(key));
        if (id !== searchId) return;
        box.replaceChildren();
        if (!data.length) box.append(tag("p", "没有匹配的商户，换个词试试。"));
        data.slice(0, 5).forEach(shop => {
          const row = link(shop.name, "shop-detail.html?id=" + shop.id, "pair");
          row.append(tag("span", shop.area || "杭州"), icon("go"));
          box.append(row);
        });
      } catch (error) {
        if (id === searchId) box.replaceChildren(tag("p", demo ? error.message : "暂时无法加载搜索建议，按回车前往商户列表。"));
      }
    }, 230);
  }
  $("showSearch").onclick = () => { openDialog($("finder")); $("query").focus(); search(); };
  $("query").oninput = search;
  $("searchForm").onsubmit = e => {
    e.preventDefault();
    const key = $("query").value.trim();
    if (key) location.href = "shop-list.html?q=" + encodeURIComponent(key);
  };
  document.addEventListener("keydown", e => {
    if (e.metaKey || e.ctrlKey || e.altKey || isModal() || e.defaultPrevented) return;
    if (e.key === "/") { e.preventDefault(); $("showSearch").click(); }
    if (visible && e.key === "ArrowRight") $("next").click();
    if (visible && e.key === "ArrowLeft") $("prev").click();
  });
  function updateNav() {
    $("masthead").classList.toggle("compact", scrollY > 24);
    const journal = $("notes").getBoundingClientRect().top < innerHeight * .52;
    document.querySelectorAll(".top nav a").forEach(a => a.classList.toggle("active", a.hash === (journal ? "#notes" : "#cover")));
  }
  addEventListener("scroll", updateNav, {passive:true});
  updateNav();

  // Local line art is keyed by shop type, independently of the server's display order.
  const drawings = {
    1: ["M3 11h18a9 9 0 0 1-18 0ZM7 20h10M5 8h8M5 5h9", "M12 10 20 2M15 11l7-6"],
    2: ["M10 4a5 5 0 1 1 7 7 5 5 0 1 1-7-7Zm-1 5L2 19l3 3 10-10m-5-8 7 7", "M19 15v6m-3-3h6"],
    3: ["M4 3q0 8 14 13M4 21q0-8 14-13M21 6a3 3 0 1 1-6 0 3 3 0 1 1 6 0Zm0 12a3 3 0 1 1-6 0 3 3 0 1 1 6 0Z", "M9 12h2"],
    4: ["M5 6h3v12H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2Zm11 0h3a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2h-3ZM1 10v4m22-4v4", "M8 10h8m-8 4h8"],
    5: ["M8 14Q4 8 8 5q3-3 6 0t0 7q-1 2 0 5c1 6-8 6-6-3Z", "M18 2v5m-2.5-2.5h5M4 6v1M3 10v1"],
    6: ["M12 20Q2 20 2 9q8 1 10 11 2-10 10-11 0 11-10 11Z", "M8 11q0-4 4-9 4 5 4 9"],
    7: ["M5 9a3 3 0 1 1 4-4q3-1 6 0a3 3 0 1 1 4 4c8 16-22 16-14 0ZM9 11v1m6-1v1", "M11 15h2l-1 1Z"],
    8: ["M2 5h20L12 16 2 5ZM12 16v5M7 21h10", "M7 10h10m-3-2 6-6"],
    9: ["m3 21 5-14 9 9-14 5ZM6 13l5 5M15 10l3-3", "M12 6q-2-5 2-4m5 10q3-1 3 2m-2-11 1 1M3 6h1"],
    10: ["M7 9h10l1 11H6L7 9ZM10 9V3h4v6", "M20 4v5m-2.5-2.5h5M9 13v3"]
  };
  function types(data) {
    $("types").replaceChildren(...data.map(t => {
      const item = link(null, "shop-list.html?type=" + t.id + "&name=" + encodeURIComponent(t.name));
      const art = document.createElementNS(svgNS, "svg");
      art.setAttribute("viewBox", "0 0 24 24");
      art.setAttribute("aria-hidden", "true");
      (drawings[t.id] || drawings[9]).forEach((d, i) => {
        const path = document.createElementNS(svgNS, "path");
        path.setAttribute("d", d);
        if (i) path.setAttribute("class", "accent");
        art.append(path);
      });
      item.append(art, tag("span", t.name));
      return item;
    }));
  }
  types(["美食","KTV","丽人·美发","美睫·美甲","按摩·足疗","美容SPA","亲子游乐","酒吧","轰趴馆","健身运动"]
    .map((name,i) => ({name, id:[1,2,3,10,5,6,7,8,9,4][i]})));
  api("/shop-type/list").then(({data}) => { if (data?.length) types(data); }).catch(() => {});

  const notes = new Map();
  let page = 0, busy = false, ended = false, newest = false;
  async function like(post, control) {
    if (!token()) { location.href = "login.html?returnTo=index.html"; return; }
    control.disabled = true;
    try {
      await api("/blog/like/" + post.id, "PUT");
      const {data} = await api("/blog/" + post.id);
      post.isLike = data.isLike;
      post.liked = data.liked;
      control.setAttribute("aria-pressed", !!post.isLike);
      control.lastChild.textContent = post.liked;
    } catch (_) { toast("状态更新失败，请刷新后查看"); }
    finally { control.disabled = false; }
  }
  function renderNotes() {
    const rows = Array.from(notes.values());
    if (newest) rows.sort((a,b) => String(b.createTime).localeCompare(String(a.createTime)));
    if (!rows.length) return;
    $("posts").replaceChildren(...rows.map(post => {
      const card = tag("article", "", "post");
      const url = noteUrl(post.id, post.sourcePage);
      const picture = link(null, url, "picture");
      picture.append(image(post.img, post.title));
      const save = button("bookmark", "收藏笔记", () => toggleSave(post), "circle save");
      save.dataset.save = post.id;
      const meta = tag("div", "", "byline");
      meta.append(image(post.icon || "imgs/icons/default-icon.png"), tag("span", post.name || "匿名用户"));
      if (!demo) {
        const heart = button("heart", "点赞", () => like(post, heart));
        heart.setAttribute("aria-pressed", !!post.isLike);
        heart.append(tag("span", post.liked || "0"));
        meta.append(heart);
      }
      card.append(picture, save, link(post.title, url, "title"), meta);
      return card;
    }));
    syncSaves();
  }
  async function load() {
    if (busy || ended) return;
    busy = true;
    $("more").disabled = true;
    try {
      const {data, total} = await api("/blog/hot?current=" + (page + 1));
      page++;
      data.forEach(item => {
        item.sourcePage = page;
        item.img = String(item.images || "").split(",")[0] || stories[0].img;
        notes.set(item.id, item);
      });
      ended = !data.length || (total == null ? data.length < 10 : page * 10 >= total);
      $("more").hidden = ended;
      if (notes.size) renderNotes();
      else $("posts").replaceChildren(tag("p", "暂时还没有公开笔记。", "status"));
    } catch (error) {
      const line = tag("p", demo ? error.message : "笔记暂时无法加载。", "status");
      const retry = tag("button", "重新加载");
      retry.onclick = load;
      line.append(retry);
      $("posts").querySelector(".status")?.remove();
      $("posts").append(line);
    } finally {
      busy = false;
      $("more").disabled = false;
    }
  }
  $("more").onclick = load;
  const loader = new IntersectionObserver(([entry]) => {
    if (entry.isIntersecting) load();
  }, {rootMargin:"150px"});
  loader.observe($("more"));
  for (const id of ["popular", "recent"]) $(id).onclick = () => {
    newest = id === "recent";
    $("popular").setAttribute("aria-pressed", !newest);
    $("recent").setAttribute("aria-pressed", newest);
    renderNotes();
  };
  for (const id of ["grid","list"]) $(id).onclick = () => {
    $("posts").classList.toggle("list", id === "list");
    $("grid").setAttribute("aria-pressed", id === "grid");
    $("list").setAttribute("aria-pressed", id === "list");
  };
  change(0, 1, true);
  schedule();
  load();
})();
