package app.kemofure.translator;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import android.view.WindowInsets;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class TranslationOverlay extends View {
    record Line(Rect bounds, String text, int sourceLines) {}

    private record Caption(RectF box, StaticLayout layout, float horizontal, float vertical) {}

    private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private List<Line> lines = List.of();
    private List<Rect> originals = List.of();
    private List<Caption> captions = List.of();
    private int frameWidth;
    private int frameHeight;
    private int nativeWidth;
    private int nativeHeight;
    private boolean cover;

    TranslationOverlay(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
    }

    void setCover(boolean value) {
        cover = value;
        placeCaptions();
    }

    void show(int width, int height, int sourceWidth, int sourceHeight, List<Line> translated,
            List<Rect> originalBounds) {
        if (width == frameWidth && height == frameHeight && sourceWidth == nativeWidth
                && sourceHeight == nativeHeight && translated.equals(lines) && originalBounds.equals(originals)) {
            return;
        }
        frameWidth = width;
        frameHeight = height;
        nativeWidth = sourceWidth;
        nativeHeight = sourceHeight;
        lines = translated;
        originals = originalBounds;
        placeCaptions();
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        placeCaptions();
    }

    @Override public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        placeCaptions();
        return super.onApplyWindowInsets(insets);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        background.setColor(cover ? 0xFF0D1414 : 0xEE101A18);
        for (Caption caption : captions) {
            canvas.drawRoundRect(caption.box(), dp(3), dp(3), background);
            canvas.save();
            canvas.translate(caption.horizontal(), caption.vertical());
            caption.layout().draw(canvas);
            canvas.restore();
        }
    }

    private void placeCaptions() {
        captions = List.of();
        invalidate();
        int width = getWidth();
        int height = getHeight();
        if (lines.isEmpty() || width == 0 || height == 0
                || ((frameWidth > frameHeight) != (width > height))) {
            return;
        }
        RectF viewport = viewport(width, height);
        float scaleX = viewport.width() / frameWidth;
        float scaleY = viewport.height() / frameHeight;
        List<Line> ordered = new ArrayList<>(lines);
        ordered.sort(Comparator.comparingInt((Line line) -> line.bounds().top)
                .thenComparingInt(line -> line.bounds().left));
        List<RectF> sources = new ArrayList<>(originals.size());
        for (Rect origin : originals) {
            sources.add(mapBounds(origin, viewport, scaleX, scaleY));
        }
        List<Caption> placed = new ArrayList<>(ordered.size());
        for (Line line : ordered) {
            RectF source = mapBounds(line.bounds(), viewport, scaleX, scaleY);
            Caption caption = cover ? replacement(line, source, viewport)
                    : subtitle(line, source, viewport, sources, placed);
            if (caption != null) {
                placed.add(caption);
            }
        }
        captions = placed;
    }

    private static RectF mapBounds(Rect origin, RectF viewport, float scaleX, float scaleY) {
        return new RectF(viewport.left + origin.left * scaleX, viewport.top + origin.top * scaleY,
                viewport.left + origin.right * scaleX, viewport.top + origin.bottom * scaleY);
    }

    private RectF viewport(int width, int height) {
        WindowInsets rootInsets = getRootWindowInsets();
        if (rootInsets != null) {
            Insets bars = rootInsets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int availableWidth = width - bars.left - bars.right;
            int availableHeight = height - bars.top - bars.bottom;
            if (Math.abs(availableWidth - nativeWidth) <= 2 && Math.abs(availableHeight - nativeHeight) <= 2) {
                return new RectF(bars.left, bars.top, width - bars.right, height - bars.bottom);
            }
        }
        float fit = Math.min(1f, Math.min((float) width / nativeWidth, (float) height / nativeHeight));
        float left = (width - nativeWidth * fit) / 2;
        float top = (height - nativeHeight * fit) / 2;
        return new RectF(left, top, width - left, height - top);
    }

    private Caption replacement(Line line, RectF source, RectF viewport) {
        float paddingX = dp(3);
        float paddingY = dp(2);
        RectF box = new RectF(source);
        box.inset(-paddingX, -paddingY);
        if (!box.intersect(viewport) || box.width() <= paddingX * 2 || box.height() < dp(8)) {
            return null;
        }
        int textWidth = Math.max(1, (int) (box.width() - 2 * paddingX));
        float textHeight = box.height() - 2 * paddingY;
        float size = Math.min(dp(24), source.height() / Math.max(1, line.sourceLines()) * 0.9f);
        StaticLayout layout = null;
        for (; size >= dp(8); size -= dp(1)) {
            layout = layout(line.text(), size, textWidth, Integer.MAX_VALUE);
            if (layout.getHeight() <= textHeight) {
                break;
            }
        }
        if (layout == null || layout.getHeight() > textHeight) {
            float smallest = dp(8);
            int maxLines = Math.max(1, (int) (textHeight / (smallest * 1.25f)));
            layout = layout(line.text(), smallest, textWidth, maxLines);
        }
        return new Caption(box, layout, box.left + paddingX,
                box.top + Math.max(0, (box.height() - layout.getHeight()) / 2));
    }

    private Caption subtitle(Line line, RectF source, RectF viewport, List<RectF> originals,
            List<Caption> placed) {
        float paddingX = dp(5);
        float paddingY = dp(2);
        float gap = dp(2);
        float size = Math.max(dp(10), Math.min(dp(15),
                source.height() / Math.max(1, line.sourceLines()) * 0.72f));
        float textWidth = Math.max(source.width(), Math.min(dp(148), line.text().length() * size));
        float boxWidth = Math.min(viewport.width(), textWidth + 2 * paddingX);
        if (boxWidth <= 2 * paddingX) {
            return null;
        }
        float left = Math.max(viewport.left, Math.min(source.left, viewport.right - boxWidth));
        StaticLayout layout = layout(line.text(), size, (int) (boxWidth - 2 * paddingX), 4);
        float boxHeight = layout.getHeight() + 2 * paddingY;
        float below = source.bottom + gap;
        float above = source.top - gap - boxHeight;
        for (float top : new float[]{below, above}) {
            RectF box = new RectF(left, top, left + boxWidth, top + boxHeight);
            if (viewport.contains(box) && isClear(box, originals, placed)) {
                return new Caption(box, layout, left + paddingX, top + paddingY);
            }
        }
        return null;
    }

    private static boolean isClear(RectF box, List<RectF> originals, List<Caption> placed) {
        for (RectF source : originals) {
            if (RectF.intersects(source, box)) {
                return false;
            }
        }
        for (Caption caption : placed) {
            if (RectF.intersects(caption.box(), box)) {
                return false;
            }
        }
        return true;
    }

    private static StaticLayout layout(String text, float size, int width, int maxLines) {
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(0xFFF8FFF3);
        paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        paint.setTextSize(size);
        StaticLayout.Builder builder = StaticLayout.Builder.obtain(text, 0, text.length(), paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setIncludePad(false)
                .setMaxLines(maxLines);
        if (maxLines != Integer.MAX_VALUE) {
            builder.setEllipsize(TextUtils.TruncateAt.END);
        }
        return builder.build();
    }

    private float dp(float value) {
        return value * density;
    }
}
