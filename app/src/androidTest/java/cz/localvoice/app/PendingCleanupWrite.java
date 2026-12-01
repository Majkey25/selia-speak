package cz.localvoice.app;

import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.regex.Pattern;

// The external activity runs without the target app's Kotlin runtime.
final class PendingCleanupWrite extends View.AccessibilityDelegate {
    private static final Pattern CLEANED_TEXT =
            Pattern.compile("Before cancel the appointment\\.? After", Pattern.CASE_INSENSITIVE);
    static final String RELEASE_LABEL = "Apply pending correction";
    private static final AccessibilityNodeInfo.AccessibilityAction RELEASE =
            new AccessibilityNodeInfo.AccessibilityAction(android.R.id.button2, RELEASE_LABEL);

    private Bundle accepted;
    private boolean deferred;

    @Override
    public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(host, info);
        if (accepted != null) info.addAction(RELEASE);
    }

    @Override
    public boolean performAccessibilityAction(View host, int action, Bundle args) {
        if (action == RELEASE.getId() && accepted != null) {
            Bundle write = accepted;
            accepted = null;
            if (!super.performAccessibilityAction(host, AccessibilityNodeInfo.ACTION_SET_TEXT, write)) return false;
            host.setContentDescription(ExternalEditorActivity.CLEANED_TEXT_RELEASED);
            Log.i("SeliaSpeakQA", "external_live_cleanup stage=released_pending_editor_write");
            return true;
        }
        if (!deferred && action == AccessibilityNodeInfo.ACTION_SET_TEXT && args != null) {
            CharSequence text = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE);
            if (text != null && CLEANED_TEXT.matcher(text).matches()) {
                deferred = true;
                accepted = new Bundle(args);
                host.setContentDescription(ExternalEditorActivity.CLEANED_TEXT_PENDING);
                return true;
            }
        }
        return super.performAccessibilityAction(host, action, args);
    }

}
