(() => {
  "use strict";

  // Project a twisting loop of copper strands onto the header. The form also works without canvas.
  const canvas = document.getElementById("filament");
  const ctx = canvas.getContext("2d");
  if (!ctx) return;
  const button = document.getElementById("motion");
  const motion = matchMedia("(prefers-reduced-motion: reduce)");
  const tau = 2 * Math.PI;
  let width, height, mobile, last = 0, time = 0, frame = 0;
  let aimX = 0, aimY = 0, x = 0, y = 0, pulse = 0;
  let paused = motion.matches, visible = true;
  const dust = Array.from({length: 540}, () => [Math.random(), Math.random(), Math.random()]);

  function draw() {
    const phase = time * .38 + .94;
    const scale = mobile ? Math.min(width * .284, 106) : Math.min(width * .149, 224);
    const center = mobile ? width * .505 : width * .733;
    const top = mobile ? 139 : (height - 29) * .5;
    const lines = mobile ? 72 : 108;
    const steps = mobile ? 120 : 176;
    ctx.clearRect(0, 0, width, height);
    ctx.save();
    ctx.translate(center + x * 15, top + y * 9);
    ctx.scale(scale, scale * (mobile ? .83 : .93));
    ctx.rotate(-.24 + .065 * Math.sin(phase) + .08 * x);
    ctx.globalCompositeOperation = "lighter";
    ctx.fillStyle = "#ff8541";
    for (const [a,b,c] of dust) {
      const size = (.35 + 1.55 * c * c) / scale;
      ctx.globalAlpha = .07 + .58 * c * c;
      ctx.fillRect(3.8 * (a - .5) + .06 * Math.cos(phase + 30*b),
        1.64 * (b - .5) + .09 * Math.sin(phase + 20*a), size, size);
    }

    // A ring with changing depth. Adjacent strands share the same centerline.
    const spine = [];
    for (let i = 0; i <= steps; i++) {
      const u = tau * i / steps;
      const turn = 2*u + phase;
      const r = .87 + .10 * Math.cos(3*u - phase) + pulse * .06;
      const z = Math.sin(u);
      spine.push({
        x:r * Math.cos(u), y:r * z * (.42 + y * .13) + .23 * Math.sin(turn),
        nx:Math.cos(u), ny:z, z,
        twist:3*u + phase * .7 + .32 * Math.cos(turn),
        size:.285 + .081 * Math.sin(3*u + phase) + pulse * .06
      });
    }
    for (let line = 0; line < lines; line++) {
      const v = line / lines;
      const angle = v * tau;
      const spread = Math.cos(angle);
      const offset = .24 * Math.sin(angle);
      ctx.beginPath();
      for (const p of spine) {
        const twist = p.twist + offset;
        const radial = p.size * spread * Math.cos(twist);
        const depth = p.size * spread * Math.sin(twist);
        const zoom = 1 / (1.05 - .13 * (p.z + depth));
        ctx.lineTo(1.2 * (p.x + radial * p.nx) * zoom,
          (p.y + radial * p.ny * .56 + depth) * zoom);
      }
      ctx.strokeStyle = line % 8 === 0 ? "#ffbc76" : v < .5 ? "#ff5819" : "#ff3513";
      ctx.globalAlpha = (.23 + Math.pow(spread, 6) * .29) * (mobile ? .86 : 1);
      ctx.lineWidth = (line % 8 === 0 ? 1.06 : .69) / scale;
      ctx.stroke();
    }
    ctx.restore();
  }

  function tick(now) {
    frame = 0;
    if (paused || !visible || document.hidden) return;
    if (now - last > 32) {
      time += Math.min((now - last) / 1000, .08);
      last = now;
      x += (aimX - x) * .08;
      y += (aimY - y) * .08;
      pulse *= .93;
      draw();
    }
    frame = requestAnimationFrame(tick);
  }
  function sync() {
    cancelAnimationFrame(frame);
    button.hidden = false;
    button.setAttribute("aria-label", paused ? "播放动画" : "暂停动画");
    button.querySelector("path").setAttribute("d", paused ? "M7 5l11 7-11 7Z" : "M9 6v12M15 6v12");
    frame = requestAnimationFrame(tick);
  }
  function resize() {
    width = canvas.clientWidth;
    height = canvas.clientHeight;
    mobile = width <= 720;
    const ratio = Math.min(devicePixelRatio || 1, 1.75);
    canvas.width = Math.round(width * ratio);
    canvas.height = Math.round(height * ratio);
    ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
    draw();
  }

  canvas.parentElement.addEventListener("pointermove", e => {
    aimX = 2 * e.clientX / width - 1;
    aimY = 2 * (e.clientY - canvas.getBoundingClientRect().top) / height - 1;
  });
  document.querySelector("[role=tablist]").addEventListener("click", () => { if (!paused) pulse = 1; });
  button.onclick = () => { paused = !paused; sync(); };
  motion.addEventListener("change", () => { paused = motion.matches; sync(); });
  document.addEventListener("visibilitychange", sync);
  window.addEventListener("resize", resize);
  if ("IntersectionObserver" in window) {
    new IntersectionObserver(([entry]) => { visible = entry.isIntersecting; sync(); }).observe(canvas);
  }
  resize();
  sync();
})();
