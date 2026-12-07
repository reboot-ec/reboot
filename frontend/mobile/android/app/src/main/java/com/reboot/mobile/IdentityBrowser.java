package com.reboot.mobile;

import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "IdentityBrowser")
public class IdentityBrowser extends Plugin {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PluginCall pending;
    private String expectedState;
    private final Runnable timeout = () -> rejectPending("Keycloak did not return to REBOOT.");

    @PluginMethod
    public void authenticate(PluginCall call) {
        String url = call.getString("url", "");
        String state = call.getString("state", "");
        Uri uri = Uri.parse(url);
        String path = uri.getPath();
        if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || path == null || !path.matches(".*/realms/[^/]+/protocol/openid-connect/(auth|logout)")
                || state.isEmpty() || !state.equals(uri.getQueryParameter("state"))) {
            call.reject("Invalid Keycloak request.");
            return;
        }
        String redirect = uri.getQueryParameter(path.endsWith("/auth") ? "redirect_uri" : "post_logout_redirect_uri");
        if (!"com.reboot.mobile://oauth/callback".equals(redirect)) {
            call.reject("Invalid Keycloak callback.");
            return;
        }
        handler.post(() -> {
            rejectPending("Authentication was replaced by a new request.");
            pending = call;
            expectedState = state;
            handler.postDelayed(timeout, 300_000);
            try {
                getActivity().startActivity(new Intent(Intent.ACTION_VIEW, uri)
                        .addCategory(Intent.CATEGORY_BROWSABLE));
            } catch (RuntimeException ex) {
                rejectPending("Could not open the system browser.");
            }
        });
    }

    @Override
    protected void handleOnNewIntent(Intent intent) {
        Uri result = intent.getData();
        if (pending == null || result == null || !"com.reboot.mobile".equals(result.getScheme())
                || !"oauth".equals(result.getAuthority()) || !"/callback".equals(result.getPath())
                || !expectedState.equals(result.getQueryParameter("state"))) {
            return;
        }
        PluginCall call = pending;
        clearPending();
        call.resolve(new JSObject().put("url", result.toString()));
    }

    @Override
    protected void handleOnDestroy() {
        rejectPending("The authentication window was closed.");
    }

    private void rejectPending(String message) {
        if (pending != null) {
            PluginCall call = pending;
            clearPending();
            call.reject(message);
        }
    }

    private void clearPending() {
        handler.removeCallbacks(timeout);
        pending = null;
        expectedState = null;
    }
}
