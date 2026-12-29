package dev.rustglass.launcher;

import android.app.Notification;
import android.app.PendingIntent;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Android lets an app see what is playing only when it has notification access.
 * The same access lets the island notice bank messages. Their words are looked
 * at here to recognise them, and are never kept or shown.
 */
public class MediaListener extends NotificationListenerService {
    /** Bank and payment messages on screen now, and what opens each. */
    private static final Map<String, PendingIntent> bank = new LinkedHashMap<>();

    private static final Pattern MONEY = Pattern.compile(
            "debited|credited|\\ba/c\\b|\\bacct\\b|\\bupi\\b|avl\\.? ?bal|available balance|net ?banking"
                    + "|(\\brs\\.?|\\binr|₹) ?[0-9]|\\bbank\\b.*\\b(otp|card|account)\\b|\\b(otp|card|account)\\b.*\\bbank\\b");
    private static final Pattern BANK_APP = Pattern.compile("bank|paytm|phonepe|bhim|paisa|\\.upi");

    static synchronized boolean hasBankMessage() {
        return !bank.isEmpty();
    }

    /** Opens the newest one in its own app. */
    static synchronized void openBankMessage() {
        PendingIntent newest = null;
        for (PendingIntent i : bank.values()) newest = i;
        if (newest == null) return;
        try {
            newest.send();
        } catch (PendingIntent.CanceledException e) {
            // Its app withdrew it.
        }
    }

    @Override
    public void onListenerConnected() {
        StatusBarNotification[] all = getActiveNotifications();
        if (all == null) return;
        for (StatusBarNotification n : all) onNotificationPosted(n);
    }

    @Override
    public void onNotificationPosted(StatusBarNotification posted) {
        Notification n = posted.getNotification();
        if (posted.isOngoing() || posted.getPackageName().equals(getPackageName())) return;
        StringBuilder words = new StringBuilder();
        for (String key : new String[] {Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT}) {
            CharSequence part = n.extras.getCharSequence(key);
            if (part != null) words.append(part).append(' ');
        }
        boolean money = BANK_APP.matcher(posted.getPackageName()).find()
                || MONEY.matcher(words.toString().toLowerCase().replace('\n', ' ')).find();
        synchronized (MediaListener.class) {
            bank.remove(posted.getKey());
            if (money && n.contentIntent != null) bank.put(posted.getKey(), n.contentIntent);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification removed) {
        synchronized (MediaListener.class) {
            bank.remove(removed.getKey());
        }
    }
}
