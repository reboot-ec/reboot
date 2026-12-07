/* global process */
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('desktopEnv', {
  isDesktop: true,
  platform: process.platform,
  authenticate: (request) => ipcRenderer.invoke('identity:authenticate', request),
});
