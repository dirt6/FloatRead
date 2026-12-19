'use strict';

const { contextBridge, ipcRenderer, webUtils } = require('electron');

contextBridge.exposeInMainWorld('floatRead', {
  getState: () => ipcRenderer.invoke('app:get-state'),
  onState: callback => {
    ipcRenderer.on('app:state', (event, state) => {
      try { callback(state); } catch (err) { console.error(err); }
    });
  },
  onPairRequest: callback => {
    ipcRenderer.on('sync:pair-request', (event, request) => {
      try { callback(request); } catch (err) { console.error(err); }
    });
  },
  onToast: callback => {
    ipcRenderer.on('app:toast', (event, message) => {
      try { callback(message); } catch (err) { console.error(err); }
    });
  },
  importFiles: () => ipcRenderer.invoke('library:import'),
  importPaths: paths => ipcRenderer.invoke('library:import-paths', paths),
  deleteFile: id => ipcRenderer.invoke('library:delete', id),
  openFile: (id, mode) => ipcRenderer.invoke('library:open', { id, mode }),
  setDefaultMode: mode => ipcRenderer.invoke('settings:set-default-mode', mode),
  setDeviceName: name => ipcRenderer.invoke('settings:set-device-name', name),
  requestPair: (host, port) => ipcRenderer.invoke('sync:request-pair', { host, port }),
  respondPair: accept => ipcRenderer.invoke('sync:respond-pair', accept),
  sendFiles: (peerId, ids) => ipcRenderer.invoke('sync:send-files', { peerId, ids }),
  sendLocalFiles: peerId => ipcRenderer.invoke('sync:send-local', peerId),
  clearTransfer: () => ipcRenderer.invoke('sync:clear-transfer'),
  getPathForFile: file => {
    try {
      return webUtils && webUtils.getPathForFile ? webUtils.getPathForFile(file) : '';
    } catch (err) {
      return '';
    }
  },
});
