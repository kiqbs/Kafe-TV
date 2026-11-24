package io.kafetv;

import android.graphics.Canvas;
import android.graphics.Picture;
import android.graphics.RenderNode;
import android.os.Build;

/**
 * A recorded drawing that can be replayed with an alpha and a vertical translation: a RenderNode on Android 10+, a
 * Picture on Android 9 and older (no RenderNode). Only Node touches RenderNode, so callers still verify on Android 8.
 */
abstract class Recording {
    static Recording create(String name) {
        return Build.VERSION.SDK_INT >= 29 ? new Node(name) : new Pic();
    }

    abstract Canvas beginRecording(int width, int height);
    abstract void endRecording();
    abstract void setPosition(int left, int top, int right, int bottom);
    abstract void setAlpha(float alpha);
    abstract void setTranslationY(float y);
    abstract void draw(Canvas c);

    private static final class Node extends Recording {
        private final RenderNode node;

        Node(String name) {
            node = new RenderNode(name);
        }

        @Override Canvas beginRecording(int width, int height) { return node.beginRecording(width, height); }
        @Override void endRecording() { node.endRecording(); }
        @Override void setPosition(int l, int t, int r, int b) { node.setPosition(l, t, r, b); }
        @Override void setAlpha(float alpha) { node.setAlpha(alpha); }
        @Override void setTranslationY(float y) { node.setTranslationY(y); }
        @Override void draw(Canvas c) { c.drawRenderNode(node); }
    }

    private static final class Pic extends Recording {
        private final Picture picture = new Picture();
        private float alpha = 1, ty;
        private int left, top, right, bottom;

        @Override Canvas beginRecording(int width, int height) {
            return picture.beginRecording(width, height);
        }

        @Override void endRecording() { picture.endRecording(); }

        @Override void setPosition(int l, int t, int r, int b) {
            left = l;
            top = t;
            right = r;
            bottom = b;
        }

        @Override void setAlpha(float a) { alpha = Math.max(0, Math.min(1, a)); }
        @Override void setTranslationY(float y) { ty = y; }

        @Override void draw(Canvas c) {
            if (alpha <= 0.004f) return;
            int save = alpha < 1
                    ? c.saveLayerAlpha(left, top + ty, right, bottom + ty, Math.round(alpha * 255))
                    : c.save();
            c.translate(left, top + ty);
            c.drawPicture(picture);
            c.restoreToCount(save);
        }
    }
}
