import { Capacitor, registerPlugin } from '@capacitor/core';
window.CapacitorCore = Capacitor;
window.MusicLibrary = registerPlugin('MusicLibrary');
window.YouTubeDownload = registerPlugin('YouTubeDownload');
window.Updater = registerPlugin('Updater');
