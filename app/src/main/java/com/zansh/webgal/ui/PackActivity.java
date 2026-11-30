package com.zansh.webgal.ui;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.zansh.webgal.R;
import com.zansh.webgal.data.PackStore;
import com.zansh.webgal.model.Pack;

import java.util.ArrayList;
import java.util.List;

/**
 * 汉化包管理：导入 MTool 翻译 json、启用/禁用、删除、多份叠加。
 *
 * 这里只管理“字典”，实际替换发生在游戏页面的显示层；切换后回到游戏即可生效。
 */
public class PackActivity extends AppCompatActivity {

    private static final String TAG = "PackActivity";
    private static final int REQ_IMPORT = 2001;

    public static final String EXTRA_GAME_ID = "game_id";
    public static final String EXTRA_GAME_NAME = "game_name";

    private String gameId;
    private PackStore store;
    private ListView listView;
    private View emptyView;
    private SwitchCompat master;
    private View busy;
    private TextView busyText;
    private PackAdapter adapter;
    private final List<Pack> items = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pack);

        gameId = getIntent().getStringExtra(EXTRA_GAME_ID);
        String gameName = getIntent().getStringExtra(EXTRA_GAME_NAME);
        if (gameId == null || gameId.isEmpty()) {
            toast("请先选择一个游戏");
            finish();
            return;
        }
        TextView title = findViewById(R.id.title);
        TextView subtitle = findViewById(R.id.subtitle);
        if (title != null) title.setText("汉化库 · " + (gameName == null ? "未命名游戏" : gameName));
        if (subtitle != null) subtitle.setText("只作用于这个游戏，不会影响其他游戏");

        store = PackStore.get(this);
        listView = findViewById(R.id.list);
        emptyView = findViewById(R.id.empty);
        master = findViewById(R.id.switchMaster);
        busy = findViewById(R.id.busy);
        busyText = findViewById(R.id.busyText);
        busy.setClickable(true);

        adapter = new PackAdapter();
        listView.setAdapter(adapter);

        master.setOnCheckedChangeListener(null);
        master.setChecked(store.isMasterEnabled());
        master.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                store.setMasterEnabled(isChecked);
                toast(isChecked ? "已启用汉化" : "已关闭汉化，游戏显示原文");
            }
        });

        findViewById(R.id.btnBack).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        Button btnImport = findViewById(R.id.btnImport);
        btnImport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickJson();
            }
        });
        Button btnDone = findViewById(R.id.btnDone);
        btnDone.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        reload();
    }

    private void reload() {
        items.clear();
        items.addAll(store.list(gameId));
        adapter.notifyDataSetChanged();
        boolean empty = items.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
    }

    private void pickJson() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_IMPORT);
        } catch (Exception e) {
            toast("系统没有可用的文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_IMPORT || resultCode != Activity.RESULT_OK || data == null) return;
        final List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                uris.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        importUris(uris);
    }

    private void importUris(final List<Uri> uris) {
        showBusy(true, uris.size() > 1 ? "正在导入 1/" + uris.size() + "…" : "正在导入…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                int ok = 0;
                String lastError = null;
                for (int i = 0; i < uris.size(); i++) {
                    final int idx = i;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (!isFinishing()) {
                                busyText.setText("正在导入 " + (idx + 1) + "/" + uris.size() + "…");
                            }
                        }
                    });
                    try {
                        store.importPack(gameId, getContentResolver(), uris.get(i), displayName(uris.get(i)));
                        ok++;
                    } catch (Exception e) {
                        Log.w(TAG, "import failed", e);
                        lastError = e.getMessage();
                    }
                }
                final int okCount = ok;
                final String err = lastError;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (isFinishing()) return;
                        showBusy(false, null);
                        reload();
                        if (okCount > 0) {
                            String msg = "已导入 " + okCount + " 份翻译，游戏内即时生效";
                            if (err != null) msg += "（有 1 份失败：" + err + "）";
                            toast(msg);
                        } else {
                            toast("导入失败：" + (err == null ? "文件无法解析" : err));
                        }
                    }
                });
            }
        }, "tr-import").start();
    }

    private String displayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String s = uri.getLastPathSegment();
        return s == null ? "翻译.json" : s;
    }

    private void showBusy(boolean show, String text) {
        busy.setVisibility(show ? View.VISIBLE : View.GONE);
        if (text != null) busyText.setText(text);
    }

    private void confirmDelete(final Pack p) {
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("删除翻译")
                .setMessage(p.name + "\n\n会从 App 内删除这份翻译，不影响手机里的原始 json 文件。")
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> {
                    store.delete(gameId, p.id);
                    reload();
                })
                .show();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ 列表

    private class PackAdapter extends BaseAdapter {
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
                v = LayoutInflater.from(PackActivity.this).inflate(R.layout.item_pack, parent, false);
            }
            final Pack p = items.get(position);
            TextView name = v.findViewById(R.id.name);
            TextView meta = v.findViewById(R.id.meta);
            SwitchCompat sw = v.findViewById(R.id.switchPack);
            View del = v.findViewById(R.id.btnDelete);

            name.setText(p.name);
            meta.setText(p.count + " 条  ·  " + p.sizeText() + (p.enabled ? "" : "  ·  已停用"));
            name.setTextColor(getResources().getColor(p.enabled ? R.color.text_primary : R.color.text_tertiary));

            sw.setOnCheckedChangeListener(null);
            sw.setChecked(p.enabled);
            sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
                @Override
                public void onCheckedChanged(android.widget.CompoundButton buttonView, boolean isChecked) {
                    store.setEnabled(gameId, p.id, isChecked);
                    reload();
                }
            });

            del.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    confirmDelete(p);
                }
            });

            v.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    store.setEnabled(gameId, p.id, !p.enabled);
                    reload();
                }
            });
            return v;
        }
    }
}
