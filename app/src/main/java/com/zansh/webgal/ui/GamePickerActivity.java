package com.zansh.webgal.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Environment;
import android.text.TextUtils;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.zansh.webgal.R;
import com.zansh.webgal.util.FileOps;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 游戏文件选择页：支持在当前目录递归搜索文件夹 / html，选中后返回根目录与入口。
 * FilePicker 9.2.5 没有搜索能力，这里用自绘页面替代添加游戏时的选择器。
 */
public class GamePickerActivity extends AppCompatActivity {

    public static final String EXTRA_START_DIR = "start_dir";
    public static final String EXTRA_ROOT = "root";
    public static final String EXTRA_ENTRY = "entry";

    private File rootLimit;
    private File currentDir;
    private File searchBase;
    private boolean showingSearch;

    private TextView txtPath;
    private EditText edtSearch;
    private ListView listView;
    private Button btnUp;
    private ArrayAdapter<String> adapter;

    private final List<File> entries = new ArrayList<>();
    private final List<String> labels = new ArrayList<>();
    private Thread searchThread;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_game_picker);

        rootLimit = Environment.getExternalStorageDirectory();
        txtPath = findViewById(R.id.txtPath);
        edtSearch = findViewById(R.id.edtSearch);
        listView = findViewById(R.id.list);
        btnUp = findViewById(R.id.btnUp);

        String start = getIntent().getStringExtra(EXTRA_START_DIR);
        File dir = start == null ? null : new File(start);
        if (dir == null || !dir.isDirectory()) dir = rootLimit;
        if (!isInsideRoot(dir)) dir = rootLimit;

        adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> onEntryClicked(entries.get(position)));

        btnUp.setOnClickListener(v -> goUp());
        findViewById(R.id.btnSearch).setOnClickListener(v -> doSearch());
        findViewById(R.id.btnPickHere).setOnClickListener(v -> pickCurrentFolder());
        findViewById(R.id.btnCancel).setOnClickListener(v -> finish());
        edtSearch.setOnEditorActionListener((v, actionId, event) -> {
            doSearch();
            return true;
        });

        showDir(dir);
    }

    @Override
    public void onBackPressed() {
        if (showingSearch) {
            showDir(searchBase);
            return;
        }
        if (!currentDir.getAbsolutePath().equals(rootLimit.getAbsolutePath())) {
            goUp();
            return;
        }
        super.onBackPressed();
    }

    private boolean isInsideRoot(File dir) {
        try {
            String base = rootLimit.getCanonicalPath();
            String path = dir.getCanonicalPath();
            return path.equals(base) || path.startsWith(base + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    private void showDir(File dir) {
        showingSearch = false;
        currentDir = dir;
        searchBase = dir;
        edtSearch.setText("");
        txtPath.setText(displayPath(dir));
        btnUp.setEnabled(!dir.getAbsolutePath().equals(rootLimit.getAbsolutePath()));

        entries.clear();
        labels.clear();
        File[] all = dir.listFiles();
        if (all != null) {
            List<File> dirs = new ArrayList<>();
            List<File> htmls = new ArrayList<>();
            for (File f : all) {
                String name = f.getName();
                if (name.startsWith(".")) continue;
                if (f.isDirectory()) {
                    dirs.add(f);
                } else if (FileOps.isHtml(name)) {
                    htmls.add(f);
                }
            }
            sortByName(dirs);
            sortByName(htmls);
            for (File f : dirs) {
                entries.add(f);
                labels.add("[目录] " + f.getName());
            }
            for (File f : htmls) {
                entries.add(f);
                labels.add("[HTML] " + f.getName());
            }
        }
        adapter.notifyDataSetChanged();
        if (entries.isEmpty()) {
            Toast.makeText(this, "这个目录里没有子文件夹或 html", Toast.LENGTH_SHORT).show();
        }
    }

    private static void sortByName(List<File> files) {
        Collections.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().toLowerCase(Locale.ROOT)
                        .compareTo(b.getName().toLowerCase(Locale.ROOT));
            }
        });
    }

    private String displayPath(File dir) {
        String full = dir.getAbsolutePath();
        String base = rootLimit.getAbsolutePath();
        if (full.equals(base)) return "内部存储";
        if (full.startsWith(base + File.separator)) {
            return "内部存储/" + full.substring(base.length() + 1);
        }
        return full;
    }

    private void goUp() {
        File parent = currentDir.getParentFile();
        if (parent == null || !isInsideRoot(parent)) return;
        showDir(parent);
    }

    private void onEntryClicked(File f) {
        if (f.isDirectory()) {
            showDir(f);
            return;
        }
        File parent = f.getParentFile();
        if (parent != null) finishWith(parent, f.getName());
    }

    private void pickCurrentFolder() {
        File index = FileOps.findIndex(currentDir);
        if (index == null) {
            Toast.makeText(this,
                    "当前目录根下没有 index.html；请进入游戏根目录，或直接点入口 html",
                    Toast.LENGTH_LONG).show();
            return;
        }
        finishWith(currentDir, FileOps.relative(currentDir, index));
    }

    private void finishWith(File root, String entry) {
        Intent data = new Intent();
        data.putExtra(EXTRA_ROOT, root.getAbsolutePath());
        data.putExtra(EXTRA_ENTRY, entry);
        setResult(Activity.RESULT_OK, data);
        finish();
    }

    private void doSearch() {
        final String q = edtSearch.getText().toString().trim();
        if (TextUtils.isEmpty(q)) {
            showDir(searchBase);
            return;
        }
        final File base = searchBase;
        txtPath.setText("正在搜索「" + q + "」…");
        listView.setEnabled(false);
        if (searchThread != null) searchThread.interrupt();

        searchThread = new Thread(() -> {
            List<File> hits = new ArrayList<>();
            for (File f : FileOps.search(base, q, 6, 800)) {
                if (f.getName().startsWith(".")) continue;
                if (f.isDirectory() || FileOps.isHtml(f.getName())) {
                    hits.add(f);
                    if (hits.size() >= 200) break;
                }
            }
            final List<File> result = hits;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                showingSearch = true;
                currentDir = base;
                entries.clear();
                labels.clear();
                for (File f : result) {
                    entries.add(f);
                    String rel = FileOps.relative(base, f);
                    labels.add((f.isDirectory() ? "[目录] " : "[HTML] ") + rel);
                }
                adapter.notifyDataSetChanged();
                listView.setEnabled(true);
                txtPath.setText("「" + q + "」的结果 " + result.size()
                        + " 条（点目录进入，点 html 选择）");
                if (result.isEmpty()) {
                    Toast.makeText(GamePickerActivity.this, "没有找到匹配项", Toast.LENGTH_SHORT).show();
                }
            });
        }, "picker-search");
        searchThread.start();
    }

    @Override
    protected void onDestroy() {
        if (searchThread != null) searchThread.interrupt();
        super.onDestroy();
    }
}
