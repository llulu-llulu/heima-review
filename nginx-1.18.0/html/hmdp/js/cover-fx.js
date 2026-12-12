/* A decorative WebGL overlay. Keep the current <img> underneath for the fallback. */
(function () {
  "use strict";

  const vertex = `
    attribute vec2 position;
    varying vec2 uv;
    void main() {
      uv = position * .5 + .5;
      gl_Position = vec4(position, 0., 1.);
    }`;

  const fragment = `
    precision highp float;
    varying vec2 uv;
    uniform sampler2D before, after;
    uniform vec2 cropA, cropB;
    uniform float time, direction;

    void main() {
      vec2 p = uv - .5;
      if (time >= 1.) {
        gl_FragColor = texture2D(after, p * cropB + .5);
        return;
      }
      // A curved, slightly raked leading edge, entirely off screen at both ends.
      float phase = mix(time, smoothstep(0., 1., time), .54);
      float distanceToEdge = p.x * direction + .12 * p.y - .14 * p.y * p.y
                           + mix(-.82, .82, phase);
      float reveal = smoothstep(-.16, .16, distanceToEdge);
      float lens = exp(-80. * distanceToEdge * distanceToEdge);
      vec2 bend = vec2(direction, p.y * .4) * lens * .018;
      vec2 drift = vec2(direction * .032, .004);
      vec2 a = p * (1. - .09 * phase) + drift * phase + bend;
      vec2 b = p * (.91 + .09 * phase) - drift * (1. - phase) - bend;
      vec3 outgoing = texture2D(before, a * cropA + .5).rgb;
      vec3 incoming = texture2D(after, b * cropB + .5).rgb;
      // Blend in approximate linear light to retain detail in the shadows.
      vec3 color = sqrt(mix(outgoing * outgoing, incoming * incoming, reveal));
      float glint = .085 * lens + .072 * pow(lens, 9.);
      color += (1. - color) * vec3(1., .75, .48) * glint;
      gl_FragColor = vec4(color, 1.);
    }`;

  function mount(canvas) {
    if (!canvas || !canvas.getContext) return null;
    canvas.setAttribute("aria-hidden", "true");
    Object.assign(canvas.style, {
      position: "absolute", inset: "0", width: "100%", height: "100%",
      pointerEvents: "none", visibility: "hidden"
    });
    const motion = window.matchMedia("(prefers-reduced-motion: reduce)");
    if (motion.matches) return null;

    let gl, program, buffer, resize, density, first, second;
    let frame = 0, started = 0, sign = 1, source = "", dead = false;
    const locations = {};

    function destroy() {
      if (dead) return;
      dead = true;
      cancelAnimationFrame(frame);
      canvas.style.visibility = "hidden";
      if (resize) resize.disconnect();
      if (density) density.removeEventListener("change", fit);
      window.removeEventListener("resize", fit);
      canvas.removeEventListener("webglcontextlost", destroy);
      if (!gl || gl.isContextLost()) return;
      if (first) gl.deleteTexture(first.texture);
      if (second) gl.deleteTexture(second.texture);
      if (buffer) gl.deleteBuffer(buffer);
      gl.useProgram(null);
      if (program) gl.deleteProgram(program);
    }

    function attach(type, text) {
      const shader = gl.createShader(type);
      gl.shaderSource(shader, text);
      gl.compileShader(shader);
      gl.attachShader(program, shader);
      gl.deleteShader(shader);
    }

    function slot() {
      const texture = gl.createTexture();
      gl.bindTexture(gl.TEXTURE_2D, texture);
      // WebGL 1 requires clamp and no mipmaps for non-power-of-two photos.
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
      gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
      return { texture, aspect: 1 };
    }

    function bind(photo, unit, crop) {
      gl.activeTexture(unit);
      gl.bindTexture(gl.TEXTURE_2D, photo.texture);
      const ratio = canvas.width / canvas.height / photo.aspect;
      gl.uniform2f(crop, Math.min(1, ratio), Math.min(1, 1 / ratio));
    }

    function draw(now) {
      if (dead || !source || !canvas.width || !canvas.height) return;
      const t = started && !motion.matches ? Math.min(1, Math.max(0, (now - started) / 800)) : 1;
      bind(t < 1 ? first : second, gl.TEXTURE0, locations.cropA);
      bind(second, gl.TEXTURE1, locations.cropB);
      gl.uniform1f(locations.direction, sign);
      gl.uniform1f(locations.time, t);
      gl.drawArrays(gl.TRIANGLES, 0, 3);
      canvas.style.visibility = "visible";
      if (t >= 1) started = 0;
    }

    function tick(now) {
      frame = 0;
      draw(now);
      if (started && !dead) frame = requestAnimationFrame(tick);
    }

    function fit() {
      if (dead) return;
      const dpr = window.devicePixelRatio || 1;
      if (!density || !density.matches) {
        if (density) density.removeEventListener("change", fit);
        density = window.matchMedia("(resolution: " + dpr + "dppx)");
        density.addEventListener("change", fit);
      }
      const w = canvas.clientWidth, h = canvas.clientHeight;
      if (w < 2 || h < 2) {
        canvas.style.visibility = "hidden";
        started = 0;
        return;
      }
      const scale = Math.min(dpr, 2, Math.sqrt(4000000 / (w * h)), 4096 / Math.max(w, h));
      const width = Math.round(w * scale), height = Math.round(h * scale);
      if (canvas.width !== width || canvas.height !== height) {
        canvas.width = width;
        canvas.height = height;
        gl.viewport(0, 0, width, height);
      }
      draw(performance.now());
    }

    function show(img, direction = 1) {
      if (dead || !img || !img.complete || !img.naturalWidth || !img.naturalHeight) {
        destroy();
        return false;
      }
      try {
        const url = img.currentSrc || img.src;
        if (source === url) return true;
        cancelAnimationFrame(frame);
        const now = performance.now();
        fit();
        if (started) {
          // A second click during a wipe starts from the visible composite.
          // fit() draws it again because the browser may discard old frames.
          gl.bindTexture(gl.TEXTURE_2D, first.texture);
          gl.copyTexImage2D(gl.TEXTURE_2D, 0, gl.RGB, 0, 0, canvas.width, canvas.height, 0);
          first.aspect = canvas.width / canvas.height;
        } else {
          [first, second] = [second, first];
        }
        gl.bindTexture(gl.TEXTURE_2D, second.texture);
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, img);
        second.aspect = img.naturalWidth / img.naturalHeight;
        if (gl.getError() !== gl.NO_ERROR || gl.isContextLost()) throw new Error();
        const visible = canvas.clientWidth > 1 && canvas.clientHeight > 1;
        started = source && visible ? now : 0;
        source = url;
        sign = direction < 0 ? -1 : 1;
        if (visible) tick(now);
        return true;
      } catch (_) {
        destroy();
        return false;
      }
    }

    try {
      gl = canvas.getContext("webgl", { alpha: false, antialias: false, depth: false });
      if (!gl) return null;
      program = gl.createProgram();
      attach(gl.VERTEX_SHADER, vertex);
      attach(gl.FRAGMENT_SHADER, fragment);
      gl.linkProgram(program);
      if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error();
      gl.useProgram(program);
      buffer = gl.createBuffer();
      gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
      const pos = gl.getAttribLocation(program, "position");
      gl.enableVertexAttribArray(pos);
      gl.vertexAttribPointer(pos, 2, gl.FLOAT, false, 0, 0);
      gl.uniform1i(gl.getUniformLocation(program, "before"), 0);
      gl.uniform1i(gl.getUniformLocation(program, "after"), 1);
      for (const name of ["time", "direction", "cropA", "cropB"]) {
        locations[name] = gl.getUniformLocation(program, name);
      }
      gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
      first = slot();
      second = slot();
      canvas.addEventListener("webglcontextlost", destroy);
      window.addEventListener("resize", fit);
      if (window.ResizeObserver) {
        resize = new ResizeObserver(fit);
        resize.observe(canvas);
      }
      fit();
      return { show, destroy };
    } catch (_) {
      destroy();
      return null;
    }
  }

  window.CoverFX = { mount };
})();
