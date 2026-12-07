/* global __dirname, process */
const path = require('node:path');
const { app, BrowserWindow, dialog, session } = require('electron');
const dotenv = require('dotenv');
const { origin, startIdentityBrowser } = require('./identity-browser');

dotenv.config({
  path: path.join(app.isPackaged ? process.resourcesPath : __dirname, '.env'),
});

const appUrl = process.env.APP_URL || (app.isPackaged ? origin : 'http://localhost:5173');
let stopIdentityBrowser;

function createWindow() {
  const win = new BrowserWindow({
    width: 1280,
    height: 720,
    title: 'REBOOT',
    autoHideMenuBar: true,
    icon: path.join(__dirname, 'assets', 'icon.png'),
    webPreferences: {
      nodeIntegration: false,
      contextIsolation: true,
      preload: path.join(__dirname, 'preload.js'),
      session: session.fromPartition('persist:reboot-session'),
    },
  });

  const target = appUrl;
  let failedTarget;

  function reportLoadError(destination, message) {
    if (destination === failedTarget) return;
    failedTarget = destination;
    dialog.showErrorBox('Load Error', `Could not load ${destination}.\n\n${message}`);
  }

  win.webContents.on('did-start-navigation', (_event, _url, isInPlace, isMainFrame) => {
    if (isMainFrame && !isInPlace) failedTarget = undefined;
  });
  win.webContents.on('did-fail-load', (_event, code, description, url, isMainFrame) => {
    if (isMainFrame && code !== -3) reportLoadError(url, description);
  });

  const load = win.loadURL(target);
  load.catch((error) => {
    if (error.code !== 'ERR_ABORTED' && failedTarget === undefined) {
      reportLoadError(target, error.message);
    }
  });
}

app.whenReady().then(async () => {
  try {
    const webRoot = app.isPackaged && appUrl === origin ? path.join(process.resourcesPath, 'web-dist') : null;
    stopIdentityBrowser = await startIdentityBrowser(webRoot, appUrl);
  } catch {
    dialog.showErrorBox('REBOOT could not start', 'Make sure localhost port 3000 is available and reopen REBOOT.');
    app.quit();
    return;
  }
  createWindow();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('before-quit', () => stopIdentityBrowser?.());

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});
