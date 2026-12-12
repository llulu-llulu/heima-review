(() => {
  const params = new URLSearchParams(location.search);
  const coordinates = ["x", "y"].map(k => params.get(k)?.trim());
  const customPoint = coordinates.every((v, i) => v && Math.abs(Number(v)) <= [180, 85][i]);
  const [x, y] = customPoint ? coordinates.map(Number) : [120.149993, 30.334229];
  const query = (params.get("q") || "").trim();
  const typeId = Number(params.get("type")) || 1;

  new Vue({
    el: "#app",
    data: {
      publicDemo: ShopGuide.publicDemo, query, search: query, typeId, customPoint, compact: false, busy: false, done: false, error: "", typeError: "",
      sort: !query && (params.get("near") === "1" || customPoint) ? "distance" : "default",
      shops: [], types: [], page: 1, revision: 0
    },
    computed: {
      choices() {
        const list = [{ id: "default", label: "综合" }, { id: "score", label: "评分" }, { id: "comments", label: "人气" }];
        if (!query) list.push({ id: "distance", label: "距离" });
        return list;
      },
      typeName() {
        const selected = this.types.find(type => type.id === typeId);
        return selected ? selected.name : params.get("name") || (typeId === 1 ? "美食" : "店铺");
      },
      sorted() {
        return ["score", "comments"].includes(this.sort)
          ? this.shops.slice().sort((a, b) => (b[this.sort] || 0) - (a[this.sort] || 0)) : this.shops;
      }
    },
    created() {
      this.fetchTypes();
      this.load();
    },
    mounted() {
      if ("IntersectionObserver" in window) {
        const observer = new IntersectionObserver(entries => {
          if (entries[0].isIntersecting && !this.error) this.load();
        });
        observer.observe(this.$refs.pager);
        this.$once("hook:beforeDestroy", () => observer.disconnect());
      }
    },
    methods: {
      score: ShopGuide.score,
      distance(km) {
        return km < 1 ? Math.round(km * 1000) + " m" : km.toFixed(1) + " km";
      },
      typeUrl(t) {
        const url = new URLSearchParams({ type: t.id, name: t.name });
        if (this.sort === "distance") {
          url.set("near", "1");
          if (customPoint) { url.set("x", x); url.set("y", y); }
        }
        return "shop-list.html?" + url;
      },
      async fetchTypes() {
        try {
          this.types = await ShopGuide.request("/shop-type/list") || [];
          this.typeError = "";
          document.title = (query || this.typeName) + " · 黑马点评";
          this.$nextTick(() => {
            const nav = this.$el.querySelector(".category");
            const current = nav.querySelector("[aria-current]");
            if (current) nav.scrollLeft = current.offsetLeft - 18;
          });
        } catch (_) {
          this.typeError = "分类加载失败";
        }
      },
      choose(sort) {
        if (this.sort === sort) return;
        const reset = (sort === "distance") !== (this.sort === "distance");
        this.sort = sort;
        if (reset) {
          this.revision++;
          this.shops = [];
          this.page = 1;
          this.done = this.busy = false;
          this.load();
        }
      },
      async load() {
        if (this.busy || this.done) return;
        const revision = this.revision;
        this.busy = true;
        this.error = "";
        const url = new URLSearchParams({ current: this.page });
        if (query) url.set("name", query);
        else {
          url.set("typeId", typeId);
          if (this.sort === "distance") { url.set("x", x); url.set("y", y); }
        }
        try {
          const rows = await ShopGuide.request("/shop/of/" + (query ? "name" : "type") + "?" + url) || [];
          if (revision !== this.revision) return;
          const known = new Set(this.shops.map(s => s.id));
          for (const row of rows) {
            if (known.has(row.id)) continue;
            known.add(row.id);
            this.shops.push({ ...row, photos: ShopGuide.photos(row) });
          }
          this.page++;
          this.done = rows.length < (query ? 10 : 5);
        } catch (error) {
          if (revision === this.revision) this.error = error.message;
        } finally {
          if (revision === this.revision) this.busy = false;
        }
      }
    }
  });
})();
