const { app, BrowserWindow, Tray, Menu, ipcMain, screen, nativeImage, desktopCapturer } = require('electron');
const path = require('path');
const fs = require('fs');

const CFG_PATH = () => path.join(app.getPath('userData'), 'config.json');
function loadCfg() {
  try { return JSON.parse(fs.readFileSync(CFG_PATH(), 'utf8')); } catch (e) { return {}; }
}
function saveCfg(c) {
  try { fs.writeFileSync(CFG_PATH(), JSON.stringify(c, null, 2)); } catch (e) {}
}

let overlay = null;      // 투명 펫 오버레이
let cfgWin = null;       // 설정 창
let tray = null;
let paused = false;      // 일시정지(펫 숨김)
let interactive = false; // 현재 클릭을 받고 있는지

// 한 인스턴스만
if (!app.requestSingleInstanceLock()) { app.quit(); }

function createOverlay() {
  const disp = screen.getPrimaryDisplay();
  const b = disp.bounds;
  overlay = new BrowserWindow({
    x: b.x, y: b.y, width: b.width, height: b.height,
    transparent: true, frame: false, resizable: false, movable: false,
    skipTaskbar: true, focusable: true, hasShadow: false, fullscreenable: false,
    alwaysOnTop: true, show: false, type: 'toolbar',
    webPreferences: { preload: path.join(__dirname, 'preload.js'), backgroundThrottling: false }
  });
  overlay.setAlwaysOnTop(true, 'screen-saver');
  overlay.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  // 기본은 클릭 투과(아래 프로그램 그대로 사용 가능), forward로 마우스 이동만 받아 펫 위인지 판단
  overlay.setIgnoreMouseEvents(true, { forward: true });
  overlay.loadFile('overlay.html');
  overlay.once('ready-to-show', () => { if (!paused) overlay.showInactive(); });
  overlay.on('closed', () => { overlay = null; });
}

// 렌더러가 "펫 위다/아니다" 알려주면 클릭 투과를 토글
ipcMain.on('pet-hover', (_e, over) => {
  if (!overlay) return;
  if (over && !interactive) { interactive = true; overlay.setIgnoreMouseEvents(false); }
  else if (!over && interactive) { interactive = false; overlay.setIgnoreMouseEvents(true, { forward: true }); }
});
// 전체 화면 캡처 (표준 API: desktopCapturer). 바탕화면·다른 앱 + 펫까지 합성된 화면이 그대로 찍힘.
ipcMain.handle('capture-screen', async () => {
  try {
    const disp = screen.getPrimaryDisplay();
    const sf = disp.scaleFactor || 1;
    const w = Math.round(disp.size.width * sf), h = Math.round(disp.size.height * sf);
    const sources = await desktopCapturer.getSources({ types: ['screen'], thumbnailSize: { width: w, height: h } });
    let src = sources.find(s => String(s.display_id) === String(disp.id)) || sources[0];
    if (!src || src.thumbnail.isEmpty()) return null;
    return src.thumbnail.toDataURL();
  } catch (e) { return null; }
});
ipcMain.handle('get-config', () => loadCfg());
ipcMain.on('save-config', (_e, c) => {
  saveCfg(c);
  if (overlay) overlay.webContents.send('config-updated', c);
  if (cfgWin) cfgWin.close();
  if (paused) togglePause(); // 설정 저장하면 켜짐
});

function openConfig() {
  if (cfgWin) { cfgWin.focus(); return; }
  cfgWin = new BrowserWindow({
    width: 420, height: 560, resizable: false, title: 'DrawFloat Pet 설정',
    icon: path.join(__dirname, 'assets', 'icon.png'), autoHideMenuBar: true,
    webPreferences: { preload: path.join(__dirname, 'preload.js') }
  });
  cfgWin.loadFile('config.html');
  cfgWin.on('closed', () => { cfgWin = null; });
}

function togglePause() {
  paused = !paused;
  if (overlay) { paused ? overlay.hide() : overlay.showInactive(); }
  refreshTray();
}

function setAutoStart(on) {
  app.setLoginItemSettings({ openAtLogin: on });
  refreshTray();
}

function refreshTray() {
  if (!tray) return;
  const auto = app.getLoginItemSettings().openAtLogin;
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: paused ? '▶ 펫 켜기' : '⏸ 펫 끄기(숨김)', click: togglePause },
    { label: '⚙ 설정 (매장·테이블·공개키)', click: openConfig },
    { type: 'separator' },
    { label: 'Windows 시작 시 자동 실행', type: 'checkbox', checked: auto, click: () => setAutoStart(!auto) },
    { type: 'separator' },
    { label: '종료', click: () => { app.isQuitting = true; app.quit(); } }
  ]));
  tray.setToolTip('DrawFloat Pet' + (paused ? ' (꺼짐)' : ''));
}

function createTray() {
  const img = nativeImage.createFromPath(path.join(__dirname, 'assets', 'tray.png'));
  tray = new Tray(img.isEmpty() ? nativeImage.createFromPath(path.join(__dirname, 'assets', 'icon.png')) : img);
  refreshTray();
  tray.on('double-click', () => { const c = loadCfg(); (c && c.key && c.store && c.table) ? togglePause() : openConfig(); });
}

app.on('second-instance', () => { if (cfgWin) cfgWin.focus(); });
app.whenReady().then(() => {
  if (process.platform === 'win32') app.setAppUserModelId('com.peli.drawfloat.pet');
  createTray();
  createOverlay();
  const c = loadCfg();
  if (!(c && c.key && c.store && c.table)) openConfig(); // 설정 없으면 바로 설정창
});
app.on('window-all-closed', (e) => { /* 트레이 앱이라 창 다 닫혀도 유지 */ });
