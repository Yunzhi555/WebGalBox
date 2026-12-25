package com.zansh.webgal.ui;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.developer.filepicker.model.DialogConfigs;
import com.developer.filepicker.model.DialogProperties;
import com.developer.filepicker.view.FilePickerDialog;
import com.zansh.webgal.R;
import com.zansh.webgal.data.DiagLog;
import com.zansh.webgal.data.EnginePrefs;
import com.zansh.webgal.data.GameStore;
import com.zansh.webgal.data.StateStore;
import com.zansh.webgal.model.Game;
import com.zansh.webgal.util.FileOps;
import com.zansh.webgal.util.FilePickerSupport;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 游戏库首页：FilePicker 选择目录、添加游戏、管理汉化/内核/文件工具。
 */
public class MainActivity extends AppCompatActivity {

    private static final int REQ_STORAGE = 1001;
    private static final int REQ_EXPORT = 1101;
    private static final int REQ_GAME_PICKER = 1201;

    private static final int ACTION_NONE = 0;
    private static final int ACTION_ADD = 1;
    private static final int ACTION_TOOLS = 2;
    private static final int ACTION_SEARCH = 3;

    private int pendingAction = ACTION_NONE;

    private GameStore store;
    private StateStore states;
    private ListView listView;
    private View emptyView;
    private GameAdapter adapter;
    private final List<Game> items = new ArrayList<>();
    private Game pendingExport;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        DiagLog.get(this);
        store = GameStore.get(this);
        states = new StateStore(this);
        listView = findViewById(R.id.list);
        emptyView = findViewById(R.id.empty);
        adapter = new GameAdapter();
        listView.setAdapter(adapter);

        listView.setOnItemClickListener((parent, view, position, id) -> openGame(items.get(position)));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            showGameMenu(view, items.get(position));
            return true;
        });

        Button btnAdd = findViewById(R.id.btnAdd);
        btnAdd.setOnClickListener(v -> startAction(ACTION_ADD));
        findViewById(R.id.btnSearch).setOnClickListener(v -> startAction(ACTION_SEARCH));
        findViewById(R.id.btnPacks).setOnClickListener(v -> chooseGameForPacks());
        findViewById(R.id.btnKernel).setOnClickListener(v ->
                startActivity(new Intent(MainActivity.this, KernelActivity.class)));
        findViewById(R.id.btnTools).setOnClickListener(v -> startAction(ACTION_TOOLS));
    }

    @Override
    protected void onResume() {
        super.onResume();
        reload();
        // 从「所有文件访问」设置页返回后自动继续
        if (pendingAction != ACTION_NONE && hasStorageAccess()) {
            int action = pendingAction;
            pendingAction = ACTION_NONE;
            performAction(action);
        }
    }

    private void startAction(int action) {
        pendingAction = action;
        if (ensureStorageAccess()) {
            pendingAction = ACTION_NONE;
            performAction(action);
        }
    }

    private void performAction(int action) {
        if (action == ACTION_ADD) {
            pickGameFolder();
        } else if (action == ACTION_SEARCH) {
            searchGames();
        } else if (action == ACTION_TOOLS) {
            startActivity(new Intent(MainActivity.this, FileToolsActivity.class));
        }
    }

    private void reload() {
        items.clear();
        items.addAll(store.list());
        adapter.notifyDataSetChanged();
        emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        listView.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------------ 权限

    private boolean ensureStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            showAllFilesDialog();
            return false;
        }
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 33
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_STORAGE);
            return false;
        }
        return true;
    }

    /** 不做任何弹窗的权限检查 */
    private boolean hasStorageAccess() {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) return false;
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 33
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    private void showAllFilesDialog() {
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("需要文件访问权限")
                .setMessage("本应用需要读取你手机里的游戏文件夹（路径式浏览）。\n请在设置里允许「所有文件访问」。")
                .setNegativeButton("取消", null)
                .setPositiveButton("去授权", (d, w) -> openAllFilesSettings())
                .show();
    }

    private void openAllFilesSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception e2) {
                toast("无法打开系统设置，请手动授予文件权限");
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE) {
            if (hasStorageAccess()) {
                int action = pendingAction;
                pendingAction = ACTION_NONE;
                if (action != ACTION_NONE) performAction(action);
            } else {
                toast("权限未授予，无法浏览游戏目录");
            }
        }
    }

    // ------------------------------------------------------------------ 添加游戏

    /** 自绘选择页：FilePicker 没有搜索，这里换成可搜索的 GamePickerActivity */
    private void pickGameFolder() {
        Intent i = new Intent(this, GamePickerActivity.class);
        i.putExtra(GamePickerActivity.EXTRA_START_DIR, DialogConfigs.DEFAULT_DIR);
        startActivityForResult(i, REQ_GAME_PICKER);
    }

    /** 按名称搜索已添加的游戏（不扫描存储） */
    private void searchGames() {
        if (items.isEmpty()) {
            toast("游戏库还是空的，先点「添加游戏文件夹」导入游戏");
            return;
        }
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("已添加游戏的名称");
        FrameLayout wrapper = new FrameLayout(this);
        int pad = (int) (getResources().getDisplayMetrics().density * 20);
        wrapper.setPadding(pad, pad / 2, pad, 0);
        wrapper.addView(input);
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("搜索已添加的游戏")
                .setMessage("只在游戏库（" + items.size() + " 个游戏）中按名称查找")
                .setView(wrapper)
                .setNegativeButton("取消", null)
                .setPositiveButton("搜索", (d, w) -> {
                    String q = input.getText().toString().trim();
                    if (q.isEmpty()) {
                        toast("请输入游戏名关键字");
                        return;
                    }
                    showGameMatches(q);
                })
                .show();
    }

    private void showGameMatches(String keyword) {
        String q = keyword.toLowerCase(Locale.ROOT);
        final List<Game> hits = new ArrayList<>();
        for (Game g : items) {
            if (g.name != null && g.name.toLowerCase(Locale.ROOT).contains(q)) hits.add(g);
        }
        if (hits.isEmpty()) {
            toast("游戏库里没有名称包含「" + keyword + "」的游戏");
            return;
        }
        String[] names = new String[hits.size()];
        for (int i = 0; i < hits.size(); i++) names[i] = hits.get(i).name;
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("找到 " + hits.size() + " 个游戏")
                .setItems(names, (d, w) -> openGame(hits.get(w)))
                .setNegativeButton("关闭", null)
                .show();
    }

    private void askNameAndAdd(final File dir, final String entryPath) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        String dn = dir.getName();
        if (dn == null || dn.trim().isEmpty()) dn = "网页游戏";
        final String def = dn;
        input.setText(def);
        input.setSelection(input.getText().length());
        FrameLayout wrapper = new FrameLayout(this);
        int pad = (int) (getResources().getDisplayMetrics().density * 20);
        wrapper.setPadding(pad, pad / 2, pad, 0);
        wrapper.addView(input);
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("游戏名称")
                .setMessage("入口：" + entryPath)
                .setView(wrapper)
                .setNegativeButton("取消", null)
                .setPositiveButton("添加", (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = def;
                    if (store.exists(dir.getAbsolutePath(), entryPath)) {
                        toast("这个入口已经添加过了");
                        return;
                    }
                    Game g = new Game(name, dir.getAbsolutePath(), entryPath);
                    store.add(g);
                    reload();
                    toast("已添加，固定端口 " + g.port);
                })
                .show();
    }

    // ------------------------------------------------------------------ 游戏操作

    private void openGame(Game game) {
        Intent i = new Intent(this, GameActivity.class);
        i.putExtra(GameActivity.EXTRA_GAME_ID, game.id);
        startActivity(i);
    }

    private void showGameMenu(View anchor, final Game game) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, "重新命名");
        menu.getMenu().add(0, 2, 1, "更换入口 html");
        menu.getMenu().add(0, 3, 2, "导出存档备份");
        menu.getMenu().add(0, 4, 3, "从库中移除");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    renameGame(game);
                    return true;
                case 2:
                    pickEntry(game);
                    return true;
                case 3:
                    exportSave(game);
                    return true;
                case 4:
                    removeGame(game);
                    return true;
            }
            return false;
        });
        menu.show();
    }

    private void renameGame(final Game game) {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setText(game.name);
        input.setSelection(input.getText().length());
        FrameLayout wrapper = new FrameLayout(this);
        int pad = (int) (getResources().getDisplayMetrics().density * 20);
        wrapper.setPadding(pad, pad / 2, pad, 0);
        wrapper.addView(input);
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("游戏名称")
                .setView(wrapper)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", (dialog, which) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = game.name;
                    game.name = name;
                    store.update(game);
                    reload();
                })
                .show();
    }

    private void pickEntry(final Game game) {
        File start = new File(game.rootPath);
        DialogProperties p = baseProperties(DialogConfigs.FILE_SELECT, start,
                new String[]{"html", "htm", "xhtml"});
        FilePickerDialog dialog = new FilePickerDialog(this, FilePickerSupport.context(this), p);
        dialog.setTitle("选择入口 html");
        dialog.setPositiveBtnName("使用");
        dialog.setNegativeBtnName("取消");
        dialog.setDialogSelectionListener(paths -> {
            if (paths == null || paths.length == 0) return;
            File picked = new File(paths[0]);
            if (!FileOps.isInside(start, picked)) {
                toast("请选择游戏目录内的文件");
                return;
            }
            game.entryPath = FileOps.relative(start, picked);
            store.update(game);
            reload();
            toast("入口已更新为 " + game.entryPath);
        });
        dialog.show();
    }

    private void exportSave(final Game game) {
        if (!states.exists(game.id)) {
            toast("还没有生成存档（进入游戏玩一会儿后会自动保存）");
            return;
        }
        pendingExport = game;
        String name = game.name == null ? "galgame" : game.name.replaceAll("[\\\\/:*?\"<>|]", "_");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, name + "-存档-" + System.currentTimeMillis() + ".json");
        try {
            startActivityForResult(intent, REQ_EXPORT);
        } catch (Exception e) {
            toast("系统没有可用的文件保存器");
        }
    }

    private void removeGame(final Game game) {
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("移除游戏")
                .setMessage("只是从游戏库中移除，手机里的游戏文件和存档都不会被删除。\n\n" + game.name)
                .setNegativeButton("取消", null)
                .setPositiveButton("移除", (dialog, which) -> {
                    store.remove(game.id);
                    reload();
                })
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_GAME_PICKER && resultCode == Activity.RESULT_OK && data != null) {
            String root = data.getStringExtra(GamePickerActivity.EXTRA_ROOT);
            String entry = data.getStringExtra(GamePickerActivity.EXTRA_ENTRY);
            if (root != null && entry != null) askNameAndAdd(new File(root), entry);
            return;
        }
        if (requestCode == REQ_EXPORT && resultCode == Activity.RESULT_OK
                && data != null && data.getData() != null && pendingExport != null) {
            OutputStream out = null;
            try {
                out = getContentResolver().openOutputStream(data.getData());
                if (out != null && states.exportTo(pendingExport.id, out)) {
                    toast("存档已导出");
                } else {
                    toast("导出失败");
                }
            } catch (Exception e) {
                toast("导出失败：" + e.getMessage());
            } finally {
                if (out != null) {
                    try {
                        out.close();
                    } catch (IOException ignored) {
                    }
                }
                pendingExport = null;
            }
        }
    }

    private DialogProperties baseProperties(int selectionType, File start, String[] extensions) {
        DialogProperties p = new DialogProperties();
        p.selection_mode = DialogConfigs.SINGLE_MODE;
        p.selection_type = selectionType;
        p.root = start;
        p.offset = start;
        p.error_dir = start;
        p.extensions = extensions;
        p.show_hidden_files = false;
        return p;
    }

    /** 汉化库按游戏隔离，入口先让用户选游戏 */
    private void chooseGameForPacks() {
        List<Game> games = GameStore.get(this).list();
        if (games.isEmpty()) {
            toast("先添加一个游戏，再为它导入汉化");
            return;
        }
        if (games.size() == 1) {
            openPacks(games.get(0));
            return;
        }
        String[] names = new String[games.size()];
        for (int i = 0; i < games.size(); i++) names[i] = games.get(i).name;
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("为哪个游戏管理汉化？")
                .setItems(names, (dialog, which) -> openPacks(games.get(which)))
                .setNegativeButton("取消", null)
                .show();
    }

    private void openPacks(Game g) {
        startActivity(new Intent(this, PackActivity.class)
                .putExtra(PackActivity.EXTRA_GAME_ID, g.id)
                .putExtra(PackActivity.EXTRA_GAME_NAME, g.name));
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ 列表

    private class GameAdapter extends BaseAdapter {
        private final SimpleDateFormat fmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View v = convertView;
            if (v == null) {
                v = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_game, parent, false);
            }
            final Game g = items.get(position);
            TextView name = v.findViewById(R.id.name);
            TextView meta = v.findViewById(R.id.meta);
            name.setText(g.name);
            StringBuilder sb = new StringBuilder();
            sb.append(g.entryPath);
            sb.append("  ·  ").append(EnginePrefs.shortName(MainActivity.this));
            if (g.lastPlayed > 0) {
                sb.append("  ·  ").append(fmt.format(new Date(g.lastPlayed)));
            }
            meta.setText(sb.toString());
            View more = v.findViewById(R.id.more);
            more.setOnClickListener(view -> showGameMenu(view, g));
            return v;
        }
    }
}
