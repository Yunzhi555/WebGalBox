package com.zansh.webgal.ui;

import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.developer.filepicker.model.DialogConfigs;
import com.developer.filepicker.model.DialogProperties;
import com.developer.filepicker.view.FilePickerDialog;
import com.zansh.webgal.R;
import com.zansh.webgal.util.FileOps;
import com.zansh.webgal.util.FilePickerSupport;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 文件工具：目录选择/进退/排序由 FilePicker 完成，这里负责基础增删改查操作。
 */
public class FileToolsActivity extends AppCompatActivity {

    private File workspace;
    private TextView tvWorkspace;
    private final List<android.view.View> actions = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_filetools);

        tvWorkspace = findViewById(R.id.tvWorkspace);
        actions.add(findViewById(R.id.btnNewFolder));
        actions.add(findViewById(R.id.btnNewFile));
        actions.add(findViewById(R.id.btnRename));
        actions.add(findViewById(R.id.btnCopy));
        actions.add(findViewById(R.id.btnDelete));
        actions.add(findViewById(R.id.btnSearch));

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnPickDir).setOnClickListener(v -> pickWorkspace());
        findViewById(R.id.btnNewFolder).setOnClickListener(v -> newItem(true));
        findViewById(R.id.btnNewFile).setOnClickListener(v -> newItem(false));
        findViewById(R.id.btnRename).setOnClickListener(v -> renameItem());
        findViewById(R.id.btnCopy).setOnClickListener(v -> copyItem());
        findViewById(R.id.btnDelete).setOnClickListener(v -> deleteItem());
        findViewById(R.id.btnSearch).setOnClickListener(v -> search());

        updateEnabled();
        pickWorkspace();
    }

    private void updateEnabled() {
        boolean on = workspace != null && workspace.isDirectory();
        for (android.view.View v : actions) v.setEnabled(on);
        tvWorkspace.setText(on
                ? "工作目录：\n" + workspace.getAbsolutePath()
                : "尚未选择工作目录");
    }

    private interface PickCallback {
        void onPick(File file);
    }

    private void pick(int selectionType, File start, String[] extensions, String title, PickCallback cb) {
        DialogProperties p = new DialogProperties();
        p.selection_mode = DialogConfigs.SINGLE_MODE;
        p.selection_type = selectionType;
        p.root = start;
        p.offset = start;
        p.error_dir = start;
        p.extensions = extensions;
        p.show_hidden_files = false;
        FilePickerDialog dialog = new FilePickerDialog(this, FilePickerSupport.context(this), p);
        dialog.setTitle(title);
        dialog.setPositiveBtnName("选择");
        dialog.setNegativeBtnName("取消");
        dialog.setDialogSelectionListener(paths -> {
            if (paths != null && paths.length > 0) cb.onPick(new File(paths[0]));
        });
        dialog.show();
    }

    private void pickWorkspace() {
        pick(DialogConfigs.DIR_SELECT, new File(DialogConfigs.DEFAULT_DIR), null,
                "选择工作目录", dir -> {
                    workspace = dir;
                    updateEnabled();
                });
    }

    private void newItem(final boolean folder) {
        if (workspace == null) return;
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint(folder ? "文件夹名" : "文件名，例如 note.txt");
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle(folder ? "新建文件夹" : "新建文件")
                .setView(wrap(input))
                .setNegativeButton("取消", null)
                .setPositiveButton("创建", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty() || name.contains("/") || name.contains("\\")) {
                        toast("名称不合法");
                        return;
                    }
                    File target = new File(workspace, name);
                    if (target.exists()) {
                        toast("已存在同名文件或文件夹");
                        return;
                    }
                    boolean ok;
                    try {
                        ok = folder ? target.mkdir() : target.createNewFile();
                    } catch (Exception e) {
                        ok = false;
                    }
                    toast(ok ? "已创建 " + name : "创建失败");
                })
                .show();
    }

    private void renameItem() {
        if (workspace == null) return;
        pick(DialogConfigs.FILE_AND_DIR_SELECT, workspace, null, "选择要重命名的项目", item -> {
            if (!FileOps.isInside(workspace, item)) {
                toast("请选择工作目录内的项目");
                return;
            }
            final EditText input = new EditText(this);
            input.setInputType(InputType.TYPE_CLASS_TEXT);
            input.setText(item.getName());
            input.setSelection(input.getText().length());
            new AlertDialog.Builder(this, R.style.DialogDark)
                    .setTitle("重命名")
                    .setView(wrap(input))
                    .setNegativeButton("取消", null)
                    .setPositiveButton("保存", (d, w) -> {
                        String name = input.getText().toString().trim();
                        if (name.isEmpty() || name.contains("/") || name.contains("\\")) {
                            toast("名称不合法");
                            return;
                        }
                        File target = new File(item.getParentFile(), name);
                        if (target.exists() && !target.equals(item)) {
                            toast("已存在同名项目");
                            return;
                        }
                        toast(item.renameTo(target) ? "已重命名" : "重命名失败");
                    })
                    .show();
        });
    }

    private void copyItem() {
        if (workspace == null) return;
        pick(DialogConfigs.FILE_AND_DIR_SELECT, workspace, null, "选择要复制的项目", src -> {
            if (!FileOps.isInside(workspace, src)) {
                toast("请选择工作目录内的项目");
                return;
            }
            pick(DialogConfigs.DIR_SELECT, workspace, null, "选择目标文件夹", dstDir -> {
                File target = new File(dstDir, src.getName());
                if (target.exists()) {
                    toast("目标位置已有同名项目");
                    return;
                }
                new Thread(() -> {
                    final boolean ok = FileOps.copyRecursive(src, target);
                    runOnUiThread(() -> toast(ok ? "复制完成" : "复制失败"));
                }, "file-copy").start();
            });
        });
    }

    private void deleteItem() {
        if (workspace == null) return;
        pick(DialogConfigs.FILE_AND_DIR_SELECT, workspace, null, "选择要删除的项目", item -> {
            if (!FileOps.isInside(workspace, item) || item.equals(workspace)) {
                toast("不能删除工作目录本身");
                return;
            }
            new AlertDialog.Builder(this, R.style.DialogDark)
                    .setTitle("删除")
                    .setMessage("确定删除？\n\n" + FileOps.relative(workspace, item)
                            + "\n\n删除后不可恢复。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("删除", (d, w) -> {
                        new Thread(() -> {
                            final boolean ok = FileOps.deleteRecursive(item);
                            runOnUiThread(() -> toast(ok ? "已删除" : "删除失败"));
                        }, "file-delete").start();
                    })
                    .show();
        });
    }

    private void search() {
        if (workspace == null) return;
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setHint("文件名包含…");
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("搜索")
                .setView(wrap(input))
                .setNegativeButton("取消", null)
                .setPositiveButton("搜索", (d, w) -> {
                    String q = input.getText().toString().trim();
                    if (q.isEmpty()) return;
                    final List<File> results = FileOps.search(workspace, q, 6, 500);
                    if (results.isEmpty()) {
                        toast("没有找到匹配项");
                        return;
                    }
                    final String[] names = new String[results.size()];
                    for (int i = 0; i < results.size(); i++) {
                        File f = results.get(i);
                        names[i] = f.getName() + "  ·  " + FileOps.relative(workspace, f)
                                + (f.isDirectory() ? "  [目录]" : "  " + FileOps.sizeText(f));
                    }
                    new AlertDialog.Builder(this, R.style.DialogDark)
                            .setTitle("搜索结果（" + results.size() + "）")
                            .setItems(names, null)
                            .setPositiveButton("关闭", null)
                            .show();
                })
                .show();
    }

    private FrameLayout wrap(EditText input) {
        FrameLayout wrapper = new FrameLayout(this);
        int pad = (int) (getResources().getDisplayMetrics().density * 20);
        wrapper.setPadding(pad, pad / 2, pad, 0);
        wrapper.addView(input);
        return wrapper;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
