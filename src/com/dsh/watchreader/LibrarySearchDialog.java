package com.dsh.watchreader;

import android.app.Dialog;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 书架搜索页：全屏圆屏安全区布局，跟随 M3E / MIUIX 色板与圆角。
 * 支持实时统计匹配数、一键清空、关键词筛选及匹配书籍直达。
 */
final class LibrarySearchDialog {

    interface Callback {
        void onApply(String query);
        void onOpenBook(File book);
    }

    private static final int PREVIEW_LIMIT = 6;

    private static final class SearchBook {
        final File file;
        final String title;
        final String normalizedTitle;
        final String format;

        SearchBook(File file) {
            this.file = file;
            String name = file.getName();
            int dot = name.lastIndexOf('.');
            this.title = dot > 0 ? name.substring(0, dot) : name;
            this.normalizedTitle = title.toLowerCase(Locale.ROOT);
            this.format = name.toLowerCase(Locale.ROOT).endsWith(".epub") ? "EPUB" : "TXT";
        }
    }

    private LibrarySearchDialog() {}

    static Dialog show(
            final MainActivity act,
            final List<File> allBooks,
            final String initialQuery,
            final Callback callback
    ) {
        final int[] t = Ui.palette(act);
        final boolean mi = Ui.isMiuix(act);
        final List<SearchBook> searchBooks = new ArrayList<SearchBook>(allBooks.size());
        for (File file : allBooks) searchBooks.add(new SearchBook(file));
        final float d = Ui.unit(act);
        final int w = act.getResources().getDisplayMetrics().widthPixels;
        final int h = act.getResources().getDisplayMetrics().heightPixels;
        final float safeInset = Math.max(22 * d,
                Ui.roundScreenInset(w > 0 ? w : Ui.FALLBACK_DIAMETER_PX,
                        h > 0 ? h : Ui.FALLBACK_DIAMETER_PX, 44 * d, 4 * d));
        final int padH = Math.round(safeInset);
        final int padTop = Math.round(16 * d);
        final int padBottom = Math.round(24 * d);

        final Dialog dialog = new Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        ScrollView scroller = new ScrollView(act);
        scroller.setFillViewport(true);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.setBackgroundColor(t[Ui.C_BG]);

        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(padH, padTop, padH, padBottom);
        scroller.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ── 顶部标题与实时匹配计数 ──
        TextView titleTv = new TextView(act);
        titleTv.setText("搜索书架");
        titleTv.setTextColor(t[Ui.C_ON_SURFACE]);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, (mi ? 19f : 20f) * d);
        titleTv.setTypeface(Ui.TITLE_FACE);
        titleTv.setGravity(mi ? Gravity.START : Gravity.CENTER_HORIZONTAL);
        root.addView(titleTv);

        final TextView subTv = new TextView(act);
        subTv.setTextColor(t[Ui.C_ON_SURFACE_VARIANT]);
        subTv.setTextSize(TypedValue.COMPLEX_UNIT_PX, 10.5f * d);
        subTv.setTypeface(Ui.LABEL_FACE);
        subTv.setGravity(mi ? Gravity.START : Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = Math.round(2 * d);
        subLp.bottomMargin = Math.round(10 * d);
        root.addView(subTv, subLp);

        // ── 圆角搜索输入框（图标 + 输入框 + 一键清空） ──
        LinearLayout inputBox = new LinearLayout(act);
        inputBox.setOrientation(LinearLayout.HORIZONTAL);
        inputBox.setGravity(Gravity.CENTER_VERTICAL);
        int inputPadH = Math.round(10 * d);
        int inputPadV = Math.round(4 * d);
        inputBox.setPadding(inputPadH, inputPadV, inputPadH, inputPadV);
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(mi ? t[Ui.C_SURFACE] : t[Ui.C_SURFACE_HIGH]);
        inputBg.setCornerRadius(mi ? 11 * d : 20 * d);
        inputBg.setStroke(Math.max(1, Math.round(1 * d)), Ui.withAlpha(t[Ui.C_PRIMARY], 130));
        inputBox.setBackground(inputBg);
        LinearLayout.LayoutParams boxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.round(40 * d));
        boxLp.bottomMargin = Math.round(10 * d);
        root.addView(inputBox, boxLp);

        View searchIcon = new View(act) {
            private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override
            protected void onDraw(Canvas canvas) {
                float cw = getWidth();
                float ch = getHeight();
                float r = Math.min(cw, ch) * 0.28f;
                float cx = cw * 0.44f;
                float cy = ch * 0.44f;
                iconPaint.setColor(t[Ui.C_PRIMARY]);
                iconPaint.setStyle(Paint.Style.STROKE);
                iconPaint.setStrokeWidth(Math.max(1.5f, 1.6f * d));
                iconPaint.setStrokeCap(Paint.Cap.ROUND);
                canvas.drawCircle(cx, cy, r, iconPaint);
                float offset = r * 0.72f;
                canvas.drawLine(cx + offset, cy + offset, cw * 0.84f, ch * 0.84f, iconPaint);
            }
        };
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(
                Math.round(18 * d), Math.round(18 * d));
        iconLp.rightMargin = Math.round(6 * d);
        inputBox.addView(searchIcon, iconLp);

        final EditText input = new EditText(act);
        input.setBackground(null);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setHint("输入书名关键词");
        input.setHintTextColor(t[Ui.C_ON_SURFACE_VARIANT]);
        input.setTextColor(t[Ui.C_ON_SURFACE]);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13 * d);
        input.setTypeface(Ui.BODY_FACE);
        input.setPadding(0, 0, 0, 0);
        String seed = initialQuery == null ? "" : initialQuery;
        input.setText(seed);
        input.setSelection(seed.length());
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inputBox.addView(input, editLp);

        final TextView clearBtn = new TextView(act);
        clearBtn.setText("✕");
        clearBtn.setTextColor(t[Ui.C_ON_SURFACE_VARIANT]);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12 * d);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setPadding(Math.round(6 * d), 0, Math.round(2 * d), 0);
        clearBtn.setVisibility(seed.isEmpty() ? View.GONE : View.VISIBLE);
        clearBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Haptics.tick(act);
                input.setText("");
            }
        });
        inputBox.addView(clearBtn);

        // ── 操作按钮行：返回 / 搜索 ──
        LinearLayout actions = new LinearLayout(act);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsLp.bottomMargin = Math.round(10 * d);
        root.addView(actions, actionsLp);

        int btnH = Math.round(36 * d);
        float btnRadius = Ui.buttonRadius(act, btnH);

        TextView cancelBtn = makePillButton(act, "返回", d, btnRadius,
                mi ? t[Ui.C_SURFACE] : t[Ui.C_SECONDARY_CONTAINER],
                mi ? t[Ui.C_ON_SURFACE] : t[Ui.C_ON_SECONDARY_CONTAINER]);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(0, btnH, 1f);
        cancelLp.rightMargin = Math.round(4 * d);
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Haptics.tick(act);
                dialog.dismiss();
            }
        });
        actions.addView(cancelBtn, cancelLp);

        final TextView searchBtn = makePillButton(act, "筛选书架", d, btnRadius,
                t[Ui.C_PRIMARY], t[Ui.C_ON_PRIMARY]);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(0, btnH, 1.35f);
        searchLp.leftMargin = Math.round(4 * d);
        searchBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Haptics.click(act);
                callback.onApply(input.getText().toString());
                dialog.dismiss();
            }
        });
        actions.addView(searchBtn, searchLp);

        // Keep six rows and update their content instead of rebuilding the view tree per keystroke.
        final LinearLayout previewList = new LinearLayout(act);
        previewList.setOrientation(LinearLayout.VERTICAL);
        final PreviewRow[] rows = new PreviewRow[PREVIEW_LIMIT];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = createPreviewRow(act, d, mi, t);
            previewList.addView(rows[i].root);
        }
        root.addView(previewList, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final Runnable refreshMatches = new Runnable() {
            @Override
            public void run() {
                String raw = input.getText().toString().trim();
                clearBtn.setVisibility(raw.isEmpty() ? View.GONE : View.VISIBLE);
                searchBtn.setText(raw.isEmpty() ? "显示全部" : "筛选书架");
                String q = raw.toLowerCase(Locale.ROOT);
                int matchCount = 0;
                int previewCount = 0;
                for (SearchBook book : searchBooks) {
                    if (!q.isEmpty() && !book.normalizedTitle.contains(q)) continue;
                    matchCount++;
                    if (!q.isEmpty() && previewCount < rows.length) {
                        rows[previewCount++].bind(book.file, book.title, book.format, act, dialog, callback);
                    }
                }
                if (q.isEmpty()) {
                    subTv.setText("共 " + allBooks.size() + " 本书");
                    subTv.setTextColor(t[Ui.C_ON_SURFACE_VARIANT]);
                } else if (matchCount == 0) {
                    subTv.setText("未找到匹配书籍");
                    subTv.setTextColor(t[Ui.C_ERROR]);
                } else {
                    subTv.setText("找到 " + matchCount + " / " + allBooks.size() + " 本");
                    subTv.setTextColor(t[Ui.C_PRIMARY]);
                }
                for (int i = 0; i < rows.length; i++) {
                    rows[i].root.setVisibility(i < previewCount ? View.VISIBLE : View.GONE);
                }
            }
        };

        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { refreshMatches.run(); }
        });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                    Haptics.click(act);
                    callback.onApply(input.getText().toString());
                    dialog.dismiss();
                    return true;
                }
                return false;
            }
        });
        refreshMatches.run();

        dialog.setContentView(scroller);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            win.setBackgroundDrawable(new ColorDrawable(t[Ui.C_BG]));
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        dialog.show();
        input.requestFocus();
        return dialog;
    }

    private static final class PreviewRow {
        final LinearLayout root;
        final TextView badge;
        final TextView title;
        final TextView progress;
        File book;

        PreviewRow(LinearLayout root, TextView badge, TextView title, TextView progress) {
            this.root = root;
            this.badge = badge;
            this.title = title;
            this.progress = progress;
        }

        void bind(File book, String title, String format, MainActivity act,
                  Dialog dialog, Callback callback) {
            this.book = book;
            this.badge.setText(format);
            this.title.setText(title);
            int percent = Math.max(0, Math.min(100, Prefs.percent(act, book.getName())));
            this.progress.setText(percent == 0 ? "未读" : percent + "%");
            this.root.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Haptics.click(act);
                    dialog.dismiss();
                    callback.onOpenBook(PreviewRow.this.book);
                }
            });
        }
    }

    private static PreviewRow createPreviewRow(MainActivity act, float d, boolean mi, int[] colors) {
        LinearLayout root = new LinearLayout(act);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        int horizontal = Math.round(10 * d);
        int vertical = Math.round(7 * d);
        root.setPadding(horizontal, vertical, horizontal, vertical);
        GradientDrawable background = new GradientDrawable();
        background.setColor(mi ? colors[Ui.C_SURFACE] : colors[Ui.C_SURFACE_LOW]);
        background.setCornerRadius(mi ? 10 * d : 14 * d);
        root.setBackground(background);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.bottomMargin = Math.round(5 * d);
        root.setLayoutParams(rowParams);

        TextView badge = new TextView(act);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_PX, 8.5f * d);
        badge.setTypeface(Ui.LABEL_FACE);
        badge.setTextColor(colors[Ui.C_PRIMARY]);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeParams.rightMargin = Math.round(6 * d);
        root.addView(badge, badgeParams);

        TextView title = new TextView(act);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12.5f * d);
        title.setTypeface(Ui.LABEL_FACE);
        title.setTextColor(colors[Ui.C_ON_SURFACE]);
        root.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView progress = new TextView(act);
        progress.setTextSize(TypedValue.COMPLEX_UNIT_PX, 10 * d);
        progress.setTypeface(Ui.LABEL_FACE);
        progress.setTextColor(colors[Ui.C_ON_SURFACE_VARIANT]);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progressParams.leftMargin = Math.round(6 * d);
        root.addView(progress, progressParams);
        return new PreviewRow(root, badge, title, progress);
    }

    private static TextView makePillButton(
            MainActivity act, String text, float d, float radius, int bgColor, int fgColor
    ) {
        TextView btn = new TextView(act);
        btn.setText(text);
        btn.setGravity(Gravity.CENTER);
        btn.setTextColor(fgColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_PX, 12.5f * d);
        btn.setTypeface(Ui.LABEL_FACE);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(radius);
        btn.setBackground(bg);
        return btn;
    }
}
