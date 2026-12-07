package com.reboot.mobile;

import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        registerPlugin(IdentityBrowser.class);
        super.onCreate(savedInstanceState);
    }
}
