/* 허브 화면(index.html)·플로팅 화면(float.html) 공용: 설정 저장 + Supabase 호출 */
(function (root) {
  'use strict';
  const N = root.Native || null;
  const DEF_URL = 'https://zxehyxjjiruxgqkthotn.supabase.co';
  const DEF_WEB = 'https://uniclub24-cpu.github.io/Draw-float/';

  const store = {
    get(k) { try { return N ? N.getItem(k) : localStorage.getItem('df_' + k); } catch (e) { return null; } },
    set(k, v) { try { N ? N.setItem(k, v) : localStorage.setItem('df_' + k, v); } catch (e) { } },
    json(k, d) { try { const v = store.get(k); return v ? JSON.parse(v) : d; } catch (e) { return d; } },
    setJson(k, v) { store.set(k, JSON.stringify(v)); }
  };

  function conn() {
    const c = store.json('conn', {});
    return {
      url: (c.url || DEF_URL).trim().replace(/\/+$/, '').replace(/\/rest\/v1$/, ''),
      key: (c.key || '').trim(),
      store: (c.store || '').trim().toLowerCase(),
      table: (c.table || '').toString().trim(),
      web: (c.web || DEF_WEB).trim(),
      qrKey: c.qrKey !== false
    };
  }
  function setConn(c) { store.setJson('conn', Object.assign(store.json('conn', {}), c)); }
  const ready = () => { const c = conn(); return !!(c.url && c.key && c.store); };

  // ---- 로그인 세션 (관제앱과 같은 Supabase 계정) ----
  function sess() { return store.json('sess', null); }
  function setSess(j, email) {
    if (!j) { store.set('sess', ''); return; }
    store.setJson('sess', { token: j.access_token, refresh: j.refresh_token, exp: Date.now() + (j.expires_in || 3600) * 1000, email: email || (sess() || {}).email || '' });
  }
  async function auth(path, body) {
    const c = conn();
    const r = await fetch(c.url + '/auth/v1/token?grant_type=' + path, {
      method: 'POST', headers: { apikey: c.key, 'Content-Type': 'application/json' }, body: JSON.stringify(body)
    });
    const j = await r.json().catch(() => ({}));
    if (!r.ok) throw new Error(j.error_description || j.msg || j.message || '로그인에 실패했어요');
    return j;
  }
  async function login(email, pw) { const j = await auth('password', { email, password: pw }); setSess(j, email); return email; }
  function logout() { setSess(null); }
  async function token() {
    const s = sess();
    if (!s || !s.token) throw new Error('관리자 로그인이 필요해요 (설정 탭)');
    if (s.exp && Date.now() > s.exp - 60000 && s.refresh) {
      try { setSess(await auth('refresh_token', { refresh_token: s.refresh }), s.email); }
      catch (e) { setSess(null); throw new Error('로그인이 만료됐어요. 다시 로그인해 주세요'); }
    }
    return sess().token;
  }

  async function rpc(fn, args, admin) {
    const c = conn();
    if (!c.url || !c.key) throw new Error('서버 주소·공개 키를 먼저 넣어주세요 (설정 탭)');
    const h = { apikey: c.key, 'Content-Type': 'application/json' };
    if (admin) h.Authorization = 'Bearer ' + await token();
    else if (!/^sb_/.test(c.key)) h.Authorization = 'Bearer ' + c.key;
    const r = await fetch(c.url + '/rest/v1/rpc/' + fn, { method: 'POST', headers: h, body: JSON.stringify(args || {}) });
    const t = await r.text(); let j = null; try { j = t ? JSON.parse(t) : null; } catch (e) { }
    if (!r.ok) {
      const m = (j && (j.message || j.hint)) || ('HTTP ' + r.status);
      if (/login_required/.test(m)) throw new Error('이 계정은 관리 권한이 없거나 로그인이 필요해요');
      if (/Could not find the function|PGRST202/.test(m)) throw new Error('서버에 그림 응모 SQL(draw.sql)이 아직 설치되지 않았어요');
      throw new Error(m);
    }
    return j;
  }

  function customerUrl(table) {
    const c = conn();
    const u = new URL(c.web);
    u.searchParams.set('s', c.store);
    if (table != null && table !== '') u.searchParams.set('t', String(table));
    if (c.qrKey && c.key) u.searchParams.set('k', c.key);
    if (c.qrKey && c.url !== DEF_URL) u.searchParams.set('u', c.url);
    return u.toString();
  }

  root.DF = { N, store, conn, setConn, ready, sess, login, logout, rpc, customerUrl, DEF_URL, DEF_WEB };
})(window);
