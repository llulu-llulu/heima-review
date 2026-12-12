/* Shared, shop-only components. The old mobile views keep their own styles and API client. */
const ShopGuide = (() => {
  const demo = document.querySelector('meta[name="hmdp-mode"][content="public-demo"]') ? HmdpPublicDemo : null;
  const icons = {
    back: "M20 12H4m7-7-7 7 7 7",
    arrow: "M4 12h16m-7-7 7 7-7 7",
    diagonal: "M5 19 19 5M6 5h13v13",
    pin: "M20 10c0 6-8 12-8 12S4 16 4 10a8 8 0 1 1 16 0Zm-5 0a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z",
    time: "M21.5 12a9.5 9.5 0 1 1-19 0 9.5 9.5 0 0 1 19 0ZM12 7v5l3.5 2",
    search: "M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0ZM16 16l5 5",
    copy: "M8 8h12v13H8ZM4 16V3h12",
    plus: "M12 4v16M4 12h16",
    close: "M5 5l14 14M5 19 19 5",
    expand: "M4 9V4h5m6 0h5v5M4 15v5h5m6 0h5v-5",
    check: "m4 12 5 5L20 6",
    star: "M12 2l3 6 7 1-5 5 1 7-6-3-6 3 1-7-5-5 7-1Z",
    spark: "M10 3q1 8 9 9-8 1-9 9-1-8-9-9 8-1 9-9Zm9 0v6m-3-3h6",
    grid: "M3 3h7v7H3Zm11 0h7v7h-7ZM3 14h7v7H3Zm11 0h7v7h-7Z",
    list: "M3 5h2m4 0h12M3 12h2m4 0h12M3 19h2m4 0h12",
    ticket: "M2 5h20v5a2 2 0 0 0 0 4v5H2v-5a2 2 0 0 0 0-4Zm13 0v2m0 4v2m0 4v2"
  };
  Vue.component("guide-icon", {
    props: ["name"],
    data: () => ({ icons }),
    template: '<svg class="glyph" viewBox="0 0 24 24" aria-hidden="true"><path :d="icons[name]"/></svg>'
  });
  Vue.component("guide-bar", {
    props: ["section"],
    mounted() {
      if (demo) demo.badge(this.$el.querySelector(".bar"));
    },
    template: `
    <header><div class="wrap bar">
      <a class="brand" href="index.html">
        <svg aria-hidden="true" viewBox="0 0 32 36" width="28" height="32">
          <path fill="#f45428" d="M16 36C13 33 1 23 1 15a15 15 0 1 1 30 0c0 8-12 18-15 21Z"/>
          <path fill="#fff" d="M16 5.5c1.5 6.2 2.8 7.5 9 9-6.2 1.5-7.5 2.8-9 9-1.5-6.2-2.8-7.5-9-9 6.2-1.5 7.5-2.8 9-9Z"/>
        </svg>黑马点评
      </a>
      <span class="section">{{section}}</span>
      <a class="return" href="index.html" @click="back"><guide-icon name="back"></guide-icon>返回</a>
      <a class="assistant" href="ai.html"><guide-icon name="spark"></guide-icon>AI 助手</a>
    </div></header>`,
    methods: {
      back(event) {
        if (document.referrer && new URL(document.referrer).origin === location.origin && history.length > 1) {
          event.preventDefault();
          history.back();
        }
      }
    }
  });

  // These photographs belong to the sample blog entries, not the shops' remote albums.
  const localPhotos = {
    "103茶餐厅": [
      "11/12/8b37d208-9414-4e78-b065-9199647bb3e3", "4/1/fa74a6d6-3026-4cb7-b0b6-35abb1e52d11",
      "9/12/ac2ce2fb-0605-4f14-82cc-c962b8c86688", "15/9/cea51d9b-ac15-49f6-b9f1-9cf81e9b9c85"
    ],
    "Mamala(杭州远洋乐堤港店)": [
      "10/7/7e97f47d-eb49-4dc9-a583-95faa7aed287", "7/14/4771fefb-1a87-4252-816c-9f7ec41ffa4a",
      "2/6/b0756279-65da-4f2d-b62a-33f74b06454a", "1/2/4a7b496b-2a08-4af7-aa95-df2c3bd0ef97"
    ]
  };
  function photos(shop) {
    const samples = (localPhotos[shop.name] || []).map(path => "imgs/blogs/" + path + ".jpg");
    const gallery = (shop.images || "").split(",").map(url => url.trim())
      .filter(url => demo ? demo.localImage(url) : /^(?:https?:\/\/|\/imgs\/)/i.test(url));
    return Array.from(new Set([...samples, ...gallery]));
  }

  // A print-inspired cover is visible while loading and remains when an external photo is unavailable.
  Vue.component("shop-cover", {
    props: ["shop", "src"],
    computed: {
      stamp() {
        const simple = (this.shop.name || "").replace(/[（(].*/, "").trim();
        return Array.from(simple).slice(0, 2).join("");
      }
    },
    template: `
      <div class="art" :class="'ink-' + ((shop.id || 0) % 6)">
        <div class="poster" aria-hidden="true"><b>{{ stamp }}</b><span>杭州</span></div>
        <img v-if="src" :src="src" :key="src" alt="" referrerpolicy="no-referrer"
             @load="$event.target.classList.add('ready')" @error="$emit('broken', src)">
        <small v-if="src && src.startsWith('imgs/blogs/')" class="source">探店配图</small>
      </div>`
  });

  function login() {
    const here = location.pathname.split("/").pop() + location.search;
    location.assign("login.html?returnTo=" + encodeURIComponent(here));
  }

  async function request(path, method = "GET") {
    if (demo) return (await demo.request(path)).data;
    const headers = {};
    let token;
    try { token = sessionStorage.getItem("token"); } catch (_) {}
    if (method === "POST" && !token) {
      login();
      throw new Error("请先登录");
    }
    if (token) headers.authorization = token;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 10000);
    try {
      const response = await fetch("/api" + path, { headers, method, signal: controller.signal });
      if (response.status === 401) {
        login();
        throw new Error("请重新登录");
      }
      if (!response.ok) throw new Error("服务暂时不可用，请稍后重试");
      // A Java long order ID can exceed JavaScript's safe integer range.
      const raw = await response.text();
      const result = JSON.parse(method === "POST"
        ? raw.replace(/("data"\s*:\s*)(\d{16,})(?=\s*[,}])/, '$1"$2"')
        : raw);
      if (!result.success) throw new Error(result.errorMsg || "请求未成功");
      return result.data;
    } catch (error) {
      if (error instanceof TypeError || error instanceof SyntaxError || controller.signal.aborted) {
        throw new Error("暂时无法连接服务，请检查网络后重试");
      }
      throw error;
    } finally {
      clearTimeout(timer);
    }
  }
  const score = shop => shop.score ? (Number(shop.score) / 10).toFixed(1) : "暂无评分";
  return { photos, request, score, publicDemo: !!demo };
})();
