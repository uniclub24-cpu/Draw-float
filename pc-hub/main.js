const { app, BrowserWindow, shell, session } = require('electron');
const path = require('path');
const fs = require('fs');

let win = null;

function downloadsDir() {
  const d = path.join(app.getPath('downloads'), 'DrawFloat');
  try { fs.mkdirSync(d, { recursive: true }); } catch (e) {}
  return d;
}

function createWindow() {
  win = new BrowserWindow({
    width: 1120, height: 780, minWidth: 420,
    title: 'DrawFloat 관제 허브',
    icon: path.join(__dirname, 'assets', 'icon.png'),
    autoHideMenuBar: true,
    webPreferences: { contextIsolation: true, nodeIntegration: false }
  });
  win.loadFile(path.join(__dirname, 'web', 'index.html'));

  // 외부 링크(고객 페이지 미리보기 등)는 기본 브라우저로
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:/.test(url)) { shell.openExternal(url); return { action: 'deny' }; }
    return { action: 'allow' };
  });

  // 이미지/CSV 저장: 다운로드 폴더\DrawFloat 에 자동 저장(대화상자 없이)
  session.defaultSession.on('will-download', (_e, item) => {
    try { item.setSavePath(path.join(downloadsDir(), item.getFilename())); } catch (e) {}
  });

  win.on('closed', () => { win = null; });
}

if (!app.requestSingleInstanceLock()) { app.quit(); }
app.on('second-instance', () => { if (win) { if (win.isMinimized()) win.restore(); win.focus(); } });
app.whenReady().then(() => {
  if (process.platform === 'win32') app.setAppUserModelId('com.peli.drawfloat.hubpc');
  createWindow();
  app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });
});
app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
