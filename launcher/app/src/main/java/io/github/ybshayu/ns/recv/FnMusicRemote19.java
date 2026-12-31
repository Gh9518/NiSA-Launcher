package io.github.ybshayu.ns.recv;

import android.annotation.TargetApi;
import android.content.Context;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.media.RemoteController;
import android.media.RemoteControlClient;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.util.Log;

/**
 * Android 4.4 (API 19) RemoteController wrapper for the installed official
 * FnMusic app. Kept in its own class so API 16/17 never has to resolve
 * {@link RemoteController} during verification.
 *
 * <p>The {@code Context} passed in MUST be the {@code NotificationListenerService}
 * instance: Android only grants metadata/control access when the listener is
 * enabled in Settings - Security - Notification access.
 */
@TargetApi(Build.VERSION_CODES.KITKAT)
final class FnMusicRemote19 implements RemoteController.OnClientUpdateListener {

    private static final String TAG = "FnMusicRemote19";
    private static final int KEY_PLAY_PAUSE = 85;   // KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
    private static final int KEY_PREV = 88;         // KeyEvent.KEYCODE_MEDIA_PREVIOUS
    private static final int KEY_NEXT = 87;         // KeyEvent.KEYCODE_MEDIA_NEXT

    private final RemoteController controller;

    FnMusicRemote19(Context listenerService) {
        RemoteController rc = null;
        try {
            AudioManager am = (AudioManager) listenerService.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                rc = new RemoteController(listenerService, this);
                rc.setArtworkConfiguration(320, 320);
                boolean ok = am.registerRemoteController(rc);
                Log.i(TAG, "registerRemoteController -> " + ok);
            }
        } catch (Throwable t) {
            Log.w(TAG, "register failed: " + t);
            rc = null;
        }
        controller = rc;
    }

    boolean sendKey(int cmd) {
        if (controller == null) return false;
        int code;
        if (cmd == FnMusicBridge.CMD_PREV) code = KEY_PREV;
        else if (cmd == FnMusicBridge.CMD_NEXT) code = KEY_NEXT;
        else code = KEY_PLAY_PAUSE;
        try {
            android.view.KeyEvent down = new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_DOWN, code);
            android.view.KeyEvent up = new android.view.KeyEvent(
                    android.view.KeyEvent.ACTION_UP, code);
            boolean a = controller.sendMediaKeyEvent(down);
            boolean b = controller.sendMediaKeyEvent(up);
            Log.i(TAG, "sendMediaKeyEvent code=" + code + " -> " + a + "/" + b);
            return a && b;
        } catch (Throwable t) {
            Log.w(TAG, "sendKey failed: " + t);
            return false;
        }
    }

    @Override
    public void onClientChange(boolean clearing) {
        if (clearing) FnMusicBridge.onRemoteCleared();
    }

    @Override
    public void onClientPlaybackStateUpdate(int state) {
        boolean playing = state == RemoteControlClient.PLAYSTATE_PLAYING;
        FnMusicBridge.onRemotePlayback(playing, -1L);
    }

    @Override
    public void onClientPlaybackStateUpdate(int state, long stateChangeTimeMs,
                                            long currentPosMs, float speed) {
        boolean playing = state == RemoteControlClient.PLAYSTATE_PLAYING;
        FnMusicBridge.onRemotePlayback(playing, currentPosMs);
    }

    @Override
    public void onClientTransportControlUpdate(int transportControlFlags) {
        // no-op: action availability varies by player, notification actions are primary
    }

    @Override
    public void onClientMetadataUpdate(RemoteController.MetadataEditor editor) {
        if (editor == null) return;
        String title = editor.getString(MediaMetadataRetriever.METADATA_KEY_TITLE, "");
        String artist = editor.getString(MediaMetadataRetriever.METADATA_KEY_ARTIST,
                editor.getString(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST, ""));
        String album = editor.getString(MediaMetadataRetriever.METADATA_KEY_ALBUM, "");
        long duration = editor.getLong(MediaMetadataRetriever.METADATA_KEY_DURATION, -1L);
        Bitmap art = editor.getBitmap(RemoteController.MetadataEditor.BITMAP_KEY_ARTWORK, null);
        FnMusicBridge.onRemoteMetadata(title, artist, album, duration, art);
    }

    void close(Context listenerService) {
        if (controller == null) return;
        try {
            AudioManager am = (AudioManager) listenerService.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) am.unregisterRemoteController(controller);
        } catch (Throwable ignored) {
        }
    }
}
