package com.ultron.nexus;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Optional Android AccessibilityService implementing OpenUltron's Pilot mode on mobile.
 * Privacy guardrails:
 * - Never reads text from password fields (isPassword() == true)
 * - Flags screens that contain password fields so callers refuse sensitive automation
 * - Executes only when the user explicitly enables Ultron Pilot in Android Accessibility settings
 */
public final class PilotAccessibilityService extends AccessibilityService {
    private static volatile PilotAccessibilityService instance;

    public static boolean isEnabled() {
        return instance != null;
    }

    public static PilotAccessibilityService get() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Passive only — read on demand when Gemini 4 Live invokes pilot_control.
    }

    @Override
    public void onInterrupt() {}

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        instance = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        instance = null;
        super.onDestroy();
    }

    public String readScreenSummary(int maxItems) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "Screen content unavailable right now.";
        List<String> items = new ArrayList<>();
        boolean[] hasPassword = {false};
        collectNodes(root, items, hasPassword, Math.max(10, Math.min(60, maxItems)));
        if (hasPassword[0]) {
            return "[PRIVACY GUARD] Password field detected on screen — sensitive input reading skipped. Safe non-secret items: "
                    + String.join(" | ", items);
        }
        return items.isEmpty() ? "No readable labels on screen." : String.join(" | ", items);
    }

    private void collectNodes(AccessibilityNodeInfo node, List<String> out, boolean[] hasPassword, int max) {
        if (node == null || out.size() >= max) return;
        if (node.isPassword()) {
            hasPassword[0] = true;
            return; // never read password nodes
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        String label = (text != null && text.length() > 0) ? text.toString().trim()
                : (desc != null && desc.length() > 0) ? desc.toString().trim() : "";
        if (!label.isEmpty() && label.length() <= 60) {
            String tag = node.isClickable() ? "[btn] " : "";
            String entry = tag + SecurityShield.redact(label).text;
            if (!out.contains(entry)) out.add(entry);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            collectNodes(node.getChild(i), out, hasPassword, max);
        }
    }

    public boolean tapByLabel(String query) {
        if (query == null || query.trim().isEmpty()) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        String q = query.trim().toLowerCase(Locale.ROOT);
        AccessibilityNodeInfo target = findMatchingNode(root, q);
        if (target == null) return false;
        // Walk up to clickable parent if needed
        AccessibilityNodeInfo cur = target;
        for (int depth = 0; depth < 4 && cur != null; depth++) {
            if (cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true;
            }
            cur = cur.getParent();
        }
        // Fallback: dispatch tap gesture at node center
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Rect r = new Rect();
            target.getBoundsInScreen(r);
            if (!r.isEmpty()) {
                Path p = new Path();
                p.moveTo(r.centerX(), r.centerY());
                GestureDescription g = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(p, 0, 60))
                        .build();
                return dispatchGesture(g, null, null);
            }
        }
        return false;
    }

    private AccessibilityNodeInfo findMatchingNode(AccessibilityNodeInfo node, String q) {
        if (node == null || node.isPassword()) return null;
        String t = node.getText() != null ? node.getText().toString().toLowerCase(Locale.ROOT) : "";
        String d = node.getContentDescription() != null ? node.getContentDescription().toString().toLowerCase(Locale.ROOT) : "";
        if (t.contains(q) || d.contains(q)) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo hit = findMatchingNode(node.getChild(i), q);
            if (hit != null) return hit;
        }
        return null;
    }

    public boolean performScroll(boolean down) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false;
        int w = getResources().getDisplayMetrics().widthPixels;
        int h = getResources().getDisplayMetrics().heightPixels;
        Path p = new Path();
        if (down) {
            p.moveTo(w / 2f, h * 0.72f);
            p.lineTo(w / 2f, h * 0.28f);
        } else {
            p.moveTo(w / 2f, h * 0.28f);
            p.lineTo(w / 2f, h * 0.72f);
        }
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 260))
                .build();
        return dispatchGesture(g, null, null);
    }

    public boolean navAction(String kind) {
        String k = kind == null ? "" : kind.toLowerCase(Locale.ROOT);
        if (k.contains("back")) return performGlobalAction(GLOBAL_ACTION_BACK);
        if (k.contains("home")) return performGlobalAction(GLOBAL_ACTION_HOME);
        if (k.contains("recent")) return performGlobalAction(GLOBAL_ACTION_RECENTS);
        if (k.contains("notif")) return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
        return false;
    }
}
