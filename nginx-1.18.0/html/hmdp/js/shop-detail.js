(() => {
  const id = new URLSearchParams(location.search).get("id");
  // Dates returned by the API are local date-times in Hangzhou.
  function timestamp(value) {
    if (!value) return NaN;
    return Date.parse(/[zZ]|[+-]\d{2}:?\d{2}$/.test(value) ? value : value + "+08:00");
  }

  new Vue({
    el: "#app",
    data: {
      publicDemo: ShopGuide.publicDemo, shop: null, photos: [], index: 0, vouchers: [], open: {}, pending: {}, accepted: {}, feedback: {},
      error: "", offerError: "", loadingOffers: false, notice: "", now: Date.now(), locationUrl: location.href
    },
    computed: {
      offers() {
        return this.vouchers.filter(v => !v.type || timestamp(v.endTime) > this.now || !timestamp(v.endTime) || this.feedback[v.id]);
      },
      ask() {
        const question = this.shop.name + (this.offers.length ? "有哪些优惠券？" : "几点营业？");
        return (this.publicDemo ? "ai.html#question=" : "ai.html?question=") + encodeURIComponent(question);
      }
    },
    created() {
      this.load();
      const tick = setInterval(() => { this.now = Date.now(); }, 1000);
      this.$once("hook:beforeDestroy", () => clearInterval(tick));
    },
    methods: {
      score: ShopGuide.score,
      rules(v) { return (v.rules || "使用规则请向商家确认").replace(/\\n/g, "\n"); },
      money(cents) { return (Number(cents) / 100).toFixed(2).replace(/\.00$/, ""); },
      toggle(v) { this.$set(this.open, v.id, !this.open[v.id]); },
      period(v) {
        return [v.beginTime, v.endTime].map(s => s && s.slice(5,16).replace("T", " ")).join(" – ");
      },
      move(delta) {
        if (this.photos.length) this.index = (this.index + delta + this.photos.length) % this.photos.length;
      },
      removePhoto(src) {
        this.photos = this.photos.filter(url => url !== src);
        if (this.index >= this.photos.length) this.index = 0;
        if (!this.photos.length && this.$refs.viewer.open) this.$refs.viewer.close();
      },
      async copy(text, subject) {
        try {
          await navigator.clipboard.writeText(text);
          this.notice = subject + "已复制";
        } catch (_) {
          this.notice = "无法自动复制，请手动复制" + subject;
        }
        clearTimeout(this.timer);
        this.timer = setTimeout(() => { this.notice = ""; }, 2200);
      },
      async load() {
        this.error = "";
        if (!/^\d+$/.test(id)) {
          this.error = "缺少有效店铺编号";
          return;
        }
        try {
          const shop = await ShopGuide.request("/shop/" + id);
          if (!shop) throw new Error("店铺不存在");
          this.shop = shop;
          this.photos = ShopGuide.photos(shop);
          document.title = shop.name + " · 黑马点评";
          this.loadOffers();
        } catch (error) {
          this.error = error.message;
        }
      },
      async loadOffers() {
        this.offerError = "";
        this.loadingOffers = true;
        try {
          this.vouchers = await ShopGuide.request("/voucher/list/" + id) || [];
        } catch (error) {
          this.offerError = this.publicDemo ? error.message : "暂时无法加载优惠";
        } finally {
          this.loadingOffers = false;
        }
      },
      blocked(v) {
        if (this.accepted[v.id]) return "已受理";
        if (this.pending[v.id]) return "提交中…";
        if (!timestamp(v.beginTime) || !timestamp(v.endTime)) return "待确认";
        if (timestamp(v.beginTime) > this.now) return "未开始";
        if (timestamp(v.endTime) <= this.now) return "已结束";
        if (!(v.stock > 0)) return "已售罄";
        return "";
      },
      async buy(v) {
        this.now = Date.now();
        if (this.publicDemo || !v.type || this.blocked(v)) return;
        this.$set(this.pending, v.id, true);
        this.$set(this.feedback, v.id, "");
        try {
          const order = await ShopGuide.request("/voucher-order/seckill/" + v.id, "POST");
          this.$set(this.accepted, v.id, true);
          this.$set(this.feedback, v.id, "请求已受理，等待确认。订单号 " + order);
        } catch (error) {
          this.$set(this.feedback, v.id, error.message);
        } finally {
          this.$set(this.pending, v.id, false);
        }
      }
    }
  });
})();
