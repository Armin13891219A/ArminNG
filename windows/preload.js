'use strict';

const { contextBridge, ipcRenderer } = require('electron');

function subscribe(channel, callback) {
  if (typeof callback !== 'function') return () => {};
  const handler = (_event, payload) => callback(payload);
  ipcRenderer.on(channel, handler);
  return () => ipcRenderer.removeListener(channel, handler);
}

contextBridge.exposeInMainWorld('armin', {
  // Window & shell
  winMinimize: () => ipcRenderer.invoke('win:minimize'),
  winMaximize: () => ipcRenderer.invoke('win:maximize'),
  winClose: () => ipcRenderer.invoke('win:close'),
  openExternal: (url) => ipcRenderer.invoke('app:openExternal', url),
  openDataDir: () => ipcRenderer.invoke('app:openDataDir'),

  // State, info & settings
  getInitialState: () => ipcRenderer.invoke('state:get'),
  updateSettings: (patch) => ipcRenderer.invoke('settings:update', patch),
  getNetworkInfo: () => ipcRenderer.invoke('net:info'),
  getAppInfo: () => ipcRenderer.invoke('app:info'),

  // VPN & Xray
  connect: (configId) => ipcRenderer.invoke('vpn:connect', configId),
  disconnect: () => ipcRenderer.invoke('vpn:disconnect'),
  selectConfig: (configId) => ipcRenderer.invoke('config:select', configId),
  restoreSystemProxy: () => ipcRenderer.invoke('proxy:restore'),
  ensureXray: (forceRedownload) => ipcRenderer.invoke('xray:ensure', Boolean(forceRedownload)),

  // Sources & Configs
  addSubscription: (name, url) => ipcRenderer.invoke('source:addSub', { name, url }),
  importFile: () => ipcRenderer.invoke('source:importFile'),
  addManualConfig: (rawText) => ipcRenderer.invoke('source:addManual', rawText),
  renameSource: (sourceId, name) => ipcRenderer.invoke('source:rename', { sourceId, name }),
  refreshSource: (sourceId) => ipcRenderer.invoke('source:refresh', sourceId),
  refreshAllSources: () => ipcRenderer.invoke('source:refreshAll'),
  deleteSource: (sourceId) => ipcRenderer.invoke('source:delete', sourceId),
  deleteConfig: (configId) => ipcRenderer.invoke('config:delete', configId),
  togglePinCountry: (countryCode) => ipcRenderer.invoke('country:togglePin', countryCode),

  // Scanner
  scanAll: (filter) => ipcRenderer.invoke('scan:start', filter || null),
  scanSingle: (configId) => ipcRenderer.invoke('scan:single', configId),
  stopScan: () => ipcRenderer.invoke('scan:stop'),

  // Logs & Updates
  getLogs: () => ipcRenderer.invoke('logs:get'),
  clearLogs: () => ipcRenderer.invoke('logs:clear'),
  checkUpdates: () => ipcRenderer.invoke('app:checkUpdates'),

  // Push events
  onVpnStatus: (cb) => subscribe('event:vpnStatus', cb),
  onScanProgress: (cb) => subscribe('event:scanProgress', cb),
  onStateUpdated: (cb) => subscribe('event:stateUpdated', cb),
  onLog: (cb) => subscribe('event:log', cb),
  onXrayDownload: (cb) => subscribe('event:xrayDownload', cb),
  onSystemTheme: (cb) => subscribe('event:systemTheme', cb),
  onWindowState: (cb) => subscribe('event:windowState', cb),
});