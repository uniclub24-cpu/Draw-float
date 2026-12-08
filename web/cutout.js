/* =====================================================================
   손그림 누끼(배경 지우기) — 브라우저 안에서만 동작 (서버로 원본 사진 안 보냄)

   1) 종이 찾기   : 밝고 색이 옅은 가장 큰 덩어리 = 종이 → 그 바깥(책상 등)은 지움
   2) 조명 평탄화 : 그늘진 종이도 '흰색'으로 보이도록 주변 밝기로 나눠서 비교
   3) 흰 배경 제거: 종이색에 가까운 픽셀은 투명, 선·색칠은 남김 (가장자리는 부드럽게)
   4) 먼지 제거   : 아주 작은 점, 종이 가장자리에 붙은 큰 그림자 덩어리 제거
   5) 잘라내기    : 그림만 남게 자르고, 얇은 흰 테두리(스티커 느낌)를 붙임
   ===================================================================== */
(function (root) {
  'use strict';

  async function loadBitmap(file) {
    // 휴대폰 사진의 회전 정보(EXIF)를 반영해서 읽기
    if (root.createImageBitmap) {
      try { return await createImageBitmap(file, { imageOrientation: 'from-image' }); } catch (e) { /* 아래로 */ }
    }
    return await new Promise((ok, no) => {
      const url = URL.createObjectURL(file), im = new Image();
      im.onload = () => { ok(im); setTimeout(() => URL.revokeObjectURL(url), 1000); };
      im.onerror = () => no(new Error('사진을 열 수 없어요'));
      im.src = url;
    });
  }

  function toCanvas(src, maxSide, rotate) {
    const w0 = src.width, h0 = src.height, s = Math.min(1, maxSide / Math.max(w0, h0));
    const w = Math.max(1, Math.round(w0 * s)), h = Math.max(1, Math.round(h0 * s));
    const rot = ((rotate || 0) % 360 + 360) % 360, swap = rot === 90 || rot === 270;
    const cv = document.createElement('canvas');
    cv.width = swap ? h : w; cv.height = swap ? w : h;
    const g = cv.getContext('2d', { willReadFrequently: true });
    g.translate(cv.width / 2, cv.height / 2); g.rotate(rot * Math.PI / 180);
    g.drawImage(src, -w / 2, -h / 2, w, h);
    return cv;
  }

  // 연결된 덩어리 찾기 (4방향). mask: Uint8Array(0/1) → labels, sizes, bbox, 테두리 접촉
  function components(mask, w, h) {
    const lab = new Int32Array(w * h), stack = new Int32Array(w * h);
    const info = [null];
    let n = 0;
    for (let i = 0; i < w * h; i++) {
      if (!mask[i] || lab[i]) continue;
      n++; let sp = 0; stack[sp++] = i; lab[i] = n;
      const c = { size: 0, x0: w, y0: h, x1: 0, y1: 0, edge: 0 };
      while (sp) {
        const p = stack[--sp], x = p % w, y = (p / w) | 0;
        c.size++;
        if (x < c.x0) c.x0 = x; if (x > c.x1) c.x1 = x; if (y < c.y0) c.y0 = y; if (y > c.y1) c.y1 = y;
        if (x === 0 || y === 0 || x === w - 1 || y === h - 1) c.edge++;
        if (x > 0 && mask[p - 1] && !lab[p - 1]) { lab[p - 1] = n; stack[sp++] = p - 1; }
        if (x < w - 1 && mask[p + 1] && !lab[p + 1]) { lab[p + 1] = n; stack[sp++] = p + 1; }
        if (y > 0 && mask[p - w] && !lab[p - w]) { lab[p - w] = n; stack[sp++] = p - w; }
        if (y < h - 1 && mask[p + w] && !lab[p + w]) { lab[p + w] = n; stack[sp++] = p + w; }
      }
      info.push(c);
    }
    return { lab, info, n };
  }

  function boxBlur(src, w, h, r) {
    const tmp = new Float32Array(w * h), out = new Float32Array(w * h);
    for (let y = 0; y < h; y++) {
      for (let x = 0; x < w; x++) {
        let s = 0, k = 0;
        for (let d = -r; d <= r; d++) { const xx = x + d; if (xx >= 0 && xx < w) { s += src[y * w + xx]; k++; } }
        tmp[y * w + x] = s / k;
      }
    }
    for (let y = 0; y < h; y++) {
      for (let x = 0; x < w; x++) {
        let s = 0, k = 0;
        for (let d = -r; d <= r; d++) { const yy = y + d; if (yy >= 0 && yy < h) { s += tmp[yy * w + x]; k++; } }
        out[y * w + x] = s / k;
      }
    }
    return out;
  }

  /**
   * opts.mode     : 'auto'(기본: 흰 배경 제거 + AnimatedDrawings 실루엣으로 잡티 제거 + 흰 비율 40%↑ 부분 잘라냄) | 'paper'
   * opts.strength : 0~1 (기본 0.5) — 클수록 연한 선까지 더 많이 지움
   * opts.rotate   : 0/90/180/270
   * opts.outline  : 흰 테두리 두께(px, 결과 크기 기준) 기본 5, 0이면 없음
   * opts.outSize  : 결과 긴 변 최대 px (기본 560)
   * 반환: { dataUrl, width, height, coverage }
   */
  async function cutout(file, opts) {
    opts = opts || {};
    const src = file.width ? file : await loadBitmap(file);
    const cv = toCanvas(src, 900, opts.rotate || 0);
    const W = cv.width, H = cv.height, N = W * H;
    const g = cv.getContext('2d', { willReadFrequently: true });
    const id = g.getImageData(0, 0, W, H), px = id.data;
    const strength = Math.min(1, Math.max(0, opts.strength == null ? 0.5 : opts.strength));

    // 밝기(V)·채도(S)
    const V = new Float32Array(N), S = new Float32Array(N);
    for (let i = 0, j = 0; i < N; i++, j += 4) {
      const r = px[j], gg = px[j + 1], b = px[j + 2];
      const mx = Math.max(r, gg, b), mn = Math.min(r, gg, b);
      V[i] = mx / 255; S[i] = mx ? (mx - mn) / mx : 0;
    }

    // ---- 1) 저해상도 격자에서 종이 영역 찾기 ----
    const CS = Math.max(4, Math.round(Math.max(W, H) / 110));      // 격자 한 칸 크기
    const gw = Math.ceil(W / CS), gh = Math.ceil(H / CS);
    const cellV = new Float32Array(gw * gh), cellS = new Float32Array(gw * gh);
    for (let cy = 0; cy < gh; cy++) for (let cx = 0; cx < gw; cx++) {
      // 칸 안에서 '밝은 쪽 80%' 값 = 그 칸의 종이 밝기 추정
      const vals = []; let ss = 0, k = 0;
      for (let y = cy * CS; y < Math.min(H, cy * CS + CS); y += 2) for (let x = cx * CS; x < Math.min(W, cx * CS + CS); x += 2) {
        const p = y * W + x; vals.push(V[p]); ss += S[p]; k++;
      }
      vals.sort((a, b) => a - b);
      cellV[cy * gw + cx] = vals[Math.floor(vals.length * 0.8)] || 0;
      cellS[cy * gw + cx] = k ? ss / k : 0;
    }
    const sortedV = Array.from(cellV).sort((a, b) => a - b);
    const brightRef = sortedV[Math.floor(sortedV.length * 0.92)] || 1;
    const paperCell = new Uint8Array(gw * gh);
    for (let i = 0; i < gw * gh; i++) paperCell[i] = (cellV[i] > brightRef * 0.72 && cellS[i] < 0.28) ? 1 : 0;
    const pc = components(paperCell, gw, gh);
    let best = 0;
    for (let k = 1; k <= pc.n; k++) if (!best || pc.info[k].size > pc.info[best].size) best = k;
    let px0 = 0, py0 = 0, px1 = W, py1 = H, paperFound = false;
    const paperMask = new Uint8Array(gw * gh);
    if (best && pc.info[best].size > gw * gh * 0.12) {
      paperFound = true;
      const c = pc.info[best];
      // 종이 덩어리의 구멍(그림 부분)까지 포함하도록 행 단위로 채우기
      for (let cy = c.y0; cy <= c.y1; cy++) {
        let a = -1, b = -1;
        for (let cx = 0; cx < gw; cx++) if (pc.lab[cy * gw + cx] === best) { if (a < 0) a = cx; b = cx; }
        if (a >= 0) for (let cx = a; cx <= b; cx++) paperMask[cy * gw + cx] = 1;
      }
      for (let cx = c.x0; cx <= c.x1; cx++) {   // 열 단위도 한 번 더
        let a = -1, b = -1;
        for (let cy = 0; cy < gh; cy++) if (pc.lab[cy * gw + cx] === best) { if (a < 0) a = cy; b = cy; }
        if (a >= 0) for (let cy = a; cy <= b; cy++) paperMask[cy * gw + cx] = 1;
      }
      // 종이 가장자리 한 칸은 책상이 섞여 있으므로 깎아내기
      const er = paperMask.slice();
      for (let cy = 0; cy < gh; cy++) for (let cx = 0; cx < gw; cx++) {
        const i = cy * gw + cx; if (!paperMask[i]) continue;
        if (cx === 0 || cy === 0 || cx === gw - 1 || cy === gh - 1) continue;   // 사진 끝까지 종이면 그대로
        if (!paperMask[i - 1] || !paperMask[i + 1] || !paperMask[i - gw] || !paperMask[i + gw]) er[i] = 0;
      }
      paperMask.set(er);
      px0 = c.x0 * CS; py0 = c.y0 * CS; px1 = Math.min(W, (c.x1 + 1) * CS); py1 = Math.min(H, (c.y1 + 1) * CS);
    }

    const mode = opts.mode === 'paper' ? 'paper' : 'auto';
    let A = null, bx0 = W, by0 = H, bx1 = -1, by1 = -1, cover = 0;
    {
    // ---- 2) 조명 지도: 종이 칸의 밝기를 퍼뜨리고 부드럽게 ----
    const bgCell = new Float32Array(gw * gh);
    {
      // 그림이 진하게 칠해진 칸은 주변 종이 칸 값으로 메우기
      const ok = new Uint8Array(gw * gh);
      for (let i = 0; i < gw * gh; i++) { ok[i] = (cellV[i] > brightRef * 0.72 && cellS[i] < 0.3) ? 1 : 0; bgCell[i] = ok[i] ? cellV[i] : 0; }
      for (let pass = 0; pass < 40; pass++) {
        let changed = false;
        for (let cy = 0; cy < gh; cy++) for (let cx = 0; cx < gw; cx++) {
          const i = cy * gw + cx; if (ok[i]) continue;
          let s = 0, k = 0;
          if (cx > 0 && ok[i - 1]) { s += bgCell[i - 1]; k++; }
          if (cx < gw - 1 && ok[i + 1]) { s += bgCell[i + 1]; k++; }
          if (cy > 0 && ok[i - gw]) { s += bgCell[i - gw]; k++; }
          if (cy < gh - 1 && ok[i + gw]) { s += bgCell[i + gw]; k++; }
          if (k) { bgCell[i] = s / k; ok[i] = 2; changed = true; }
        }
        if (!changed) break;
      }
      for (let i = 0; i < gw * gh; i++) if (!ok[i]) bgCell[i] = brightRef;
    }
    const bgS = boxBlur(bgCell, gw, gh, 2);

    // ---- 3) 픽셀별 투명도 ----
    const tV = 0.06 + 0.12 * strength;   // 종이보다 이만큼 어두우면 '선'
    const tS = 0.16 + 0.10 * strength;   // 이만큼 채도가 있으면 '색칠'
    A = new Float32Array(N);
    for (let y = 0; y < H; y++) {
      const fy = Math.min(gh - 1.001, Math.max(0, y / CS - 0.5)), y0 = fy | 0, ty = fy - y0;
      for (let x = 0; x < W; x++) {
        const p = y * W + x;
        if (paperFound && !paperMask[((y / CS) | 0) * gw + ((x / CS) | 0)]) { A[p] = 0; continue; }
        const fx = Math.min(gw - 1.001, Math.max(0, x / CS - 0.5)), x0 = fx | 0, tx = fx - x0;
        const i = y0 * gw + x0;
        const bg = (bgS[i] * (1 - tx) + bgS[i + 1] * tx) * (1 - ty) + (bgS[i + gw] * (1 - tx) + bgS[i + gw + 1] * tx) * ty || brightRef;
        const dark = 1 - V[p] / Math.max(0.05, bg);              // 종이 대비 얼마나 어두운지
        const aV = Math.min(1, Math.max(0, (dark - tV) / 0.08));
        const aS = Math.min(1, Math.max(0, (S[p] - tS) / 0.10)) * Math.min(1, V[p] * 3);
        A[p] = Math.max(aV, aS);
      }
    }

    // ---- 4) 먼지·그림자 덩어리 정리 ----
    const solid = new Uint8Array(N);
    for (let i = 0; i < N; i++) solid[i] = A[i] > 0.35 ? 1 : 0;
    const cc = components(solid, W, H);
    const minSize = Math.max(12, N * 0.00004);
    const keep = new Uint8Array(cc.n + 1);
    const pw = px1 - px0, ph = py1 - py0;
    for (let k = 1; k <= cc.n; k++) {
      const c = cc.info[k];
      let ok = c.size >= minSize;
      // 사진 가장자리/종이 가장자리에 길게 붙은 큰 덩어리 = 책상·그림자일 가능성
      const touchesPaperEdge = paperFound && (c.x0 <= px0 + 2 || c.y0 <= py0 + 2 || c.x1 >= px1 - 3 || c.y1 >= py1 - 3);
      if (ok && (c.edge > 0 || touchesPaperEdge)) {
        const spanW = (c.x1 - c.x0 + 1) / (paperFound ? pw : W), spanH = (c.y1 - c.y0 + 1) / (paperFound ? ph : H);
        const fill = c.size / ((c.x1 - c.x0 + 1) * (c.y1 - c.y0 + 1));
        if ((spanW > 0.92 || spanH > 0.92) && fill < 0.35) ok = false;   // 테두리를 따라 길고 가는 그림자
        if (c.edge > 0 && !paperFound && c.size > N * 0.5) ok = false;
      }
      keep[k] = ok ? 1 : 0;
    }
    // 부드러운 가장자리는 살리되, 버린 덩어리 주변 픽셀은 지움 (가까운 남은 덩어리가 없으면)
    const near = new Uint8Array(N);
    for (let i = 0; i < N; i++) if (cc.lab[i] && keep[cc.lab[i]]) near[i] = 1;
    // 2px 팽창
    for (let pass = 0; pass < 2; pass++) {
      const nx = near.slice();
      for (let y = 1; y < H - 1; y++) for (let x = 1; x < W - 1; x++) {
        const p = y * W + x; if (near[p]) continue;
        if (near[p - 1] || near[p + 1] || near[p - W] || near[p + W]) nx[p] = 1;
      }
      near.set(nx);
    }
    for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
      const p = y * W + x;
      if (!near[p]) { A[p] = 0; continue; }
      if (A[p] > 0.05) { cover++; if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y; }
    }
    if (bx1 < 0) throw new Error('그림을 찾지 못했어요. 그림이 화면에 크게 나오게 다시 찍어주세요');
    }
    if (mode !== 'paper') {
      // ===== 캐릭터 누끼: Meta AnimatedDrawings(MIT)의 segment() 방식을 그대로 옮김 =====
      //  ① 각 픽셀 RGB 중 가장 어두운 값  ② 가우시안 적응형 이진화(블록 115, C 8) 후 반전
      //  ③ 닫기(3×3, 2회) → 팽창(3×3, 2회)  ④ 사진 테두리에서 flood fill → 바깥만 배경, 캐릭터 안쪽 흰 부분은 채움
      //  ⑤ 가장 큰 덩어리(캐릭터)만 남김   (+ 종이 밖 책상 영역은 미리 배경으로 처리)
      const g0 = new Float32Array(N);
      for (let i = 0, j = 0; i < N; i++, j += 4) g0[i] = Math.min(px[j], px[j + 1], px[j + 2]);
      // 가우시안(σ≈17.6, OpenCV ksize 115 기본값) ≈ 박스 블러 3번
      const sigma = 0.3 * ((115 - 1) * 0.5 - 1) + 0.8;
      const bw = Math.sqrt(12 * sigma * sigma / 3 + 1), r0 = Math.max(1, Math.round((bw - 1) / 2));
      let mean = g0;
      for (let k = 0; k < 3; k++) mean = boxBlur(mean, W, H, r0);
      const C = 8 - 6 * (strength - 0.5);       // 강도 슬라이더로 C 값을 살짝 조절 (기본 8)
      let fg = new Uint8Array(N);
      for (let i = 0; i < N; i++) fg[i] = g0[i] <= mean[i] - C ? 1 : 0;
      if (paperFound) {
        for (let y = 0; y < H; y++) for (let x = 0; x < W; x++)
          if (!paperMask[((y / CS) | 0) * gw + ((x / CS) | 0)]) fg[y * W + x] = 0;
      }
      const morph = (m, dil) => {            // 3×3 사각 커널 1회
        const o = new Uint8Array(N);
        for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
          let v = dil ? 0 : 1;
          for (let dy = -1; dy <= 1 && (dil ? !v : v); dy++) for (let dx = -1; dx <= 1; dx++) {
            const xx = x + dx, yy = y + dy;
            const s = (xx < 0 || yy < 0 || xx >= W || yy >= H) ? (dil ? 0 : 1) : m[yy * W + xx];
            if (dil && s) { v = 1; break; } if (!dil && !s) { v = 0; break; }
          }
          o[y * W + x] = v;
        }
        return o;
      };
      fg = morph(morph(fg, true), true); fg = morph(morph(fg, false), false);   // close ×2
      fg = morph(morph(fg, true), true);                                         // dilate ×2
      // 테두리에서 배경 채우기
      const bg = new Uint8Array(N), st = new Int32Array(N); let sp = 0;
      const seed = p => { if (!fg[p] && !bg[p]) { bg[p] = 1; st[sp++] = p; } };
      for (let x = 0; x < W; x++) { seed(x); seed((H - 1) * W + x); }
      for (let y = 0; y < H; y++) { seed(y * W); seed(y * W + W - 1); }
      while (sp) {
        const p = st[--sp], x = p % W;
        if (x > 0) seed(p - 1); if (x < W - 1) seed(p + 1); if (p >= W) seed(p - W); if (p < N - W) seed(p + W);
      }
      const sil = new Uint8Array(N);
      for (let y = 1; y < H - 1; y++) for (let x = 1; x < W - 1; x++) sil[y * W + x] = bg[y * W + x] ? 0 : 1;
      const cc2 = components(sil, W, H);
      let big = 0;
      for (let k = 1; k <= cc2.n; k++) if (!big || cc2.info[k].size > cc2.info[big].size) big = k;
      if (!big || cc2.info[big].size < N * 0.002) throw new Error('그림을 찾지 못했어요. 그림이 화면에 크게 나오게 다시 찍어주세요');
      // 흰 배경은 무조건 제거(A = 흰 종이 제거 결과), 캐릭터 실루엣 밖 잡티도 제거.
      // 색 밀도가 높은 곳(주변 흰 비율 40% 미만)은 크레파스 틈 같은 작은 흰 점을 메워 단단하게,
      // 흰 비율 40% 이상인 곳의 흰 부분은 그대로 잘라냄.
      const minPart = cc2.info[big].size * 0.08;
      const S = new Float32Array(N);
      for (let i = 0; i < N; i++) { const l = cc2.lab[i]; if (l && cc2.info[l].size >= minPart) S[i] = 1; }
      const ink = new Float32Array(N);
      for (let i = 0; i < N; i++) ink[i] = S[i] ? Math.min(1, A[i] / 0.9) : 0;
      const rad = Math.max(4, Math.round(Math.max(W, H) * 0.012));
      const dens = boxBlur(ink, W, H, rad);
      bx0 = W; by0 = H; bx1 = -1; by1 = -1; cover = 0;
      for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) {
        const p = y * W + x;
        let a = S[p] ? A[p] : 0;
        if (S[p] && dens[p] >= 0.6) a = Math.max(a, Math.min(1, (dens[p] - 0.6) / 0.1));
        A[p] = a;
        if (a > 0.05) { cover++; if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y; }
      }
    }
    if (bx1 < 0) throw new Error('그림을 찾지 못했어요. 그림이 화면에 크게 나오게 다시 찍어주세요');

    // 알파 적용 + 색 보정(남은 종이빛을 살짝 걷어내 선명하게)
    for (let i = 0, j = 0; i < N; i++, j += 4) {
      px[j + 3] = Math.round(A[i] * 255);
    }
    g.putImageData(id, 0, 0);

    // ---- 5) 잘라내고, 줄이고, 흰 테두리 ----
    const outMax = opts.outSize || 560;
    const outline = opts.outline == null ? 5 : opts.outline;
    const cw = bx1 - bx0 + 1, ch = by1 - by0 + 1;
    const sc = Math.min(1, (outMax - outline * 2 - 4) / Math.max(cw, ch));
    const ow = Math.max(1, Math.round(cw * sc)), oh = Math.max(1, Math.round(ch * sc));
    const pad = outline + 2;
    const art = document.createElement('canvas'); art.width = ow; art.height = oh;
    const ag = art.getContext('2d'); ag.imageSmoothingQuality = 'high';
    ag.drawImage(cv, bx0, by0, cw, ch, 0, 0, ow, oh);

    const out = document.createElement('canvas'); out.width = ow + pad * 2; out.height = oh + pad * 2;
    const og = out.getContext('2d');
    if (outline > 0) {
      // 그림 실루엣을 둥글게 여러 방향으로 찍어 흰 테두리 만들기
      const sil = document.createElement('canvas'); sil.width = ow; sil.height = oh;
      const sg = sil.getContext('2d');
      sg.drawImage(art, 0, 0); sg.globalCompositeOperation = 'source-in'; sg.fillStyle = '#fff'; sg.fillRect(0, 0, ow, oh);
      const steps = 16;
      for (let r = outline; r > 0; r -= Math.max(1, outline / 2)) {
        for (let k = 0; k < steps; k++) {
          const a = k / steps * Math.PI * 2;
          og.drawImage(sil, pad + Math.cos(a) * r, pad + Math.sin(a) * r);
        }
      }
    }
    og.drawImage(art, pad, pad);

    let dataUrl = out.toDataURL('image/webp', 0.9);
    if (!/^data:image\/webp/.test(dataUrl) || dataUrl.length > 700000) dataUrl = out.toDataURL('image/png');
    if (dataUrl.length > 800000) {           // 너무 크면 한 번 더 줄이기
      const s2 = document.createElement('canvas'), f = 0.7;
      s2.width = Math.round(out.width * f); s2.height = Math.round(out.height * f);
      s2.getContext('2d').drawImage(out, 0, 0, s2.width, s2.height);
      dataUrl = s2.toDataURL('image/png');
    }
    return { dataUrl, width: out.width, height: out.height, coverage: cover / N, paperFound };
  }

  root.PeliCutout = { cutout, loadBitmap };
})(typeof window !== 'undefined' ? window : this);
