package com.halo.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.UserManager;

/** Puts the filter watch back after a reboot or an update, and runs the watch. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        // LOCKED_BOOT_COMPLETED can arrive before the user is unlocked on an encrypted TV.
        UserManager users = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (users != null && !users.isUserUnlocked()) return;
        if (intent != null && Filter.CHECK.equals(intent.getAction())) {
            Filter.wake(context);
            return;
        }
        Filter.watch(context);
        if (intent != null && (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(intent.getAction()))) {
            Guard.home(context);
        }
    }
}
