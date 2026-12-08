const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('pet', {
  getConfig: () => ipcRenderer.invoke('get-config'),
  captureScreen: () => ipcRenderer.invoke('capture-screen'),
  saveConfig: (c) => ipcRenderer.send('save-config', c),
  onConfig: (cb) => ipcRenderer.on('config-updated', (_e, c) => cb(c)),
  hover: (over) => ipcRenderer.send('pet-hover', !!over)
});
