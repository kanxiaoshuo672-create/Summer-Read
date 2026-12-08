package com.dsh.watchreader;

import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.content.Context;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.BaseAdapter;
import java.util.ArrayList;
import android.widget.TextView;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Full-screen search follows the library search palette, typography and round-screen insets. */
final class BookSearchDialog {
    private final MainActivity act;
    private final ReaderView reader;
    private final Book source;
    private final Dialog dialog;
    private final Handler handler = new Handler();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Future<?> task;
    private volatile int generation;
    private volatile boolean dismissed;
    private final int[] colors;
    private final float d;
    private final EditText input;
    private final TextView status;
    private final ResultAdapter results = new ResultAdapter();
    private final Runnable debounce = new Runnable() { public void run() { search(); } };

    static void show(MainActivity act, ReaderView reader, Book book) {
        BookSearchDialog search = new BookSearchDialog(act, reader, book);
        search.dialog.show();
        if (search.dialog.getWindow() != null) search.dialog.getWindow().setLayout(-1, -1);
    }

    private BookSearchDialog(MainActivity a, ReaderView r, Book b) {
        act = a; reader = r; source = b;
        colors = Ui.palette(a); d = Ui.unit(a);
        dialog = new Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(colors[Ui.C_BG]);
        int w = a.getResources().getDisplayMetrics().widthPixels;
        int h = a.getResources().getDisplayMetrics().heightPixels;
        int pad = Math.round(Math.max(24 * d, Ui.roundScreenInset(w, h, 44 * d, 4 * d)));
        root.setPadding(pad, Math.round(20 * d), pad, Math.round(26 * d));
        TextView title = label("书内搜索", 20, colors[Ui.C_ON_SURFACE]);
        title.setTypeface(Ui.TITLE_FACE);
        title.setGravity(Ui.isMiuix(a) ? Gravity.START : Gravity.CENTER);
        root.addView(title);
        input = new EditText(a);
        input.setSingleLine(true);
        input.setHint("搜索章节或正文");
        input.setHintTextColor(colors[Ui.C_ON_SURFACE_VARIANT]);
        input.setTextColor(colors[Ui.C_ON_SURFACE]);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, 13 * d);
        input.setTypeface(Ui.BODY_FACE);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        input.setPadding(Math.round(12 * d), 0, Math.round(12 * d), 0);
        input.setBackground(background(colors[Ui.C_SURFACE_HIGH], Ui.isMiuix(a) ? 11 * d : 20 * d));
        LinearLayout.LayoutParams field = new LinearLayout.LayoutParams(-1, Math.round(40 * d));
        field.topMargin = Math.round(10 * d);
        root.addView(input, field);
        LinearLayout actions = new LinearLayout(a);
        TextView back = button("返回", false);
        TextView clear = button("清空", false);
        TextView go = button("搜索", true);
        for (TextView action : new TextView[]{back, clear, go}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Math.round(34 * d), 1);
            lp.setMargins(Math.round(2 * d), Math.round(7 * d), Math.round(2 * d), 0);
            actions.addView(action, lp);
        }
        root.addView(actions);
        status = label("输入关键词，搜索当前书籍", 10.5f, colors[Ui.C_ON_SURFACE_VARIANT]);
        status.setPadding(0, Math.round(8 * d), 0, Math.round(6 * d));
        root.addView(status);
        ListView list = new ListView(a);
        list.setVerticalScrollBarEnabled(false);
        list.setDivider(null);
        list.setCacheColorHint(android.graphics.Color.TRANSPARENT);
        list.setAdapter(results);
        list.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                BookSearch.Result hit = results.items.get(position);
                Haptics.click(act);
                dialog.dismiss();
                reader.openSearchResult(hit.chapter, hit.offset, hit.length);
                act.setScreen(reader);
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { dialog.dismiss(); } });
        clear.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { input.setText(""); } });
        go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hideKeyboard(); search(); } });
        input.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int action, android.view.KeyEvent event) {
            if (action != EditorInfo.IME_ACTION_SEARCH && action != EditorInfo.IME_ACTION_DONE) return false;
            hideKeyboard(); search(); return true;
            }
        });
        input.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                generation++;
                if (task != null) task.cancel(true);
                handler.removeCallbacks(debounce);
                results.clear();
                status.setText(s.toString().trim().isEmpty() ? "输入关键词，搜索当前书籍" : "等待搜索…");
                if (!s.toString().trim().isEmpty()) handler.postDelayed(debounce, 350);
            }
        });
        dialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
            public void onDismiss(DialogInterface ignored) {
                dismissed = true; generation++;
                handler.removeCallbacksAndMessages(null);
                if (task != null) task.cancel(true);
                worker.shutdownNow();
            }
        });
        dialog.setContentView(root);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(colors[Ui.C_BG]));
            win.setLayout(-1, -1);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
    }

    private void hideKeyboard() {
        InputMethodManager manager = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (manager != null) manager.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private void search() {
        handler.removeCallbacks(debounce);
        final String query = input.getText().toString().trim();
        final int token = ++generation;
        if (task != null) task.cancel(true);
        results.clear();
        if (query.isEmpty()) { status.setText("输入关键词，搜索当前书籍"); return; }
        status.setText("正在搜索…");
        task = worker.submit(new Runnable() { public void run() {
            // Own parser/cache: searching must not mutate the reader's active chapter or images.
            Book book = null;
            try {
                if (dismissed || token != generation || Thread.currentThread().isInterrupted()) return;
                book = "EPUB".equals(source.format()) ? new EpubBook(source.file()) : new TxtBook(source.file());
                if (dismissed || token != generation || Thread.currentThread().isInterrupted()) return;
                final List<BookSearch.Result> found = BookSearch.search(book, query,
                        new BookSearch.Cancelled() { public boolean get() { return dismissed || token != generation || Thread.currentThread().isInterrupted(); } });
                handler.post(new Runnable() { public void run() {
                    if (dismissed || token != generation) return;
                    status.setText(found.isEmpty() ? "未找到匹配内容" : found.size() >= BookSearch.LIMIT
                            ? "已显示前 " + BookSearch.LIMIT + " 条，请细化关键词" : "找到 " + found.size() + " 处匹配");
                    results.items.addAll(found);
                    results.notifyDataSetChanged();
                } });
            } catch (Exception e) {
                handler.post(new Runnable() { public void run() { if (!dismissed && token == generation) status.setText("搜索失败，请重试"); } });
            } finally { if (book != null) book.close(); }
        } });
    }

    /** Only visible rows are inflated; the same cards are rebound while scrolling. */
    private final class ResultAdapter extends BaseAdapter {
        final ArrayList<BookSearch.Result> items = new ArrayList<BookSearch.Result>();
        void clear() { items.clear(); notifyDataSetChanged(); }
        public int getCount() { return items.size(); }
        public Object getItem(int position) { return items.get(position); }
        public long getItemId(int position) { return position; }
        public View getView(int position, View recycled, ViewGroup parent) {
            TextView[] labels;
            if (recycled == null) {
                LinearLayout outer = new LinearLayout(act);
                outer.setPadding(0, 0, 0, Math.round(6 * d));
                LinearLayout card = new LinearLayout(act);
                card.setOrientation(LinearLayout.VERTICAL);
                int pad = Math.round(10 * d);
                card.setPadding(pad, pad, pad, pad);
                card.setBackground(background(Ui.isMiuix(act) ? colors[Ui.C_SURFACE] : colors[Ui.C_SURFACE_LOW], Ui.cardRadius(act)));
                TextView title = label("", 12.5f, colors[Ui.C_PRIMARY]);
                title.setMaxLines(2);
                TextView snippet = label("", 11, colors[Ui.C_ON_SURFACE]);
                snippet.setMaxLines(3);
                card.addView(title); card.addView(snippet);
                outer.addView(card, new LinearLayout.LayoutParams(-1, -2));
                labels = new TextView[]{title, snippet};
                outer.setTag(labels);
                recycled = outer;
            } else labels = (TextView[]) recycled.getTag();
            BookSearch.Result hit = items.get(position);
            labels[0].setText(hit.title); labels[1].setText(hit.snippet);
            return recycled;
        }
    }

    private TextView label(String text, float size, int color) {
        TextView view = new TextView(act);
        view.setText(text); view.setTextColor(color);
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * d);
        view.setTypeface(Ui.BODY_FACE);
        return view;
    }
    private TextView button(String text, boolean primary) {
        TextView view = label(text, 12, colors[primary ? Ui.C_ON_PRIMARY : Ui.C_ON_SECONDARY_CONTAINER]);
        view.setGravity(Gravity.CENTER);
        view.setBackground(background(colors[primary ? Ui.C_PRIMARY : Ui.C_SECONDARY_CONTAINER], Ui.buttonRadius(act, 34 * d)));
        return view;
    }
    private GradientDrawable background(int color, float radius) {
        GradientDrawable bg = new GradientDrawable(); bg.setColor(color); bg.setCornerRadius(radius); return bg;
    }
}
