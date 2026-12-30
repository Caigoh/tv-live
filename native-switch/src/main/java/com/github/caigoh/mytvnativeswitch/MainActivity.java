package com.github.caigoh.mytvnativeswitch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private TextView statusEnabled;
    private TextView statusBoot;
    private TextView statusEpg;
    private TextView statusAgent;
    private TextView tipView;
    private Button btnNative;
    private Button btnBoot;
    private Button btnSync;
    private Button btnReboot;
    private Button btnRefresh;
    private Button btnUninstall;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SwitchManager.Status current = new SwitchManager.Status();
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setBackgroundDrawableResource(R.color.bg);
        setContentView(R.layout.activity_main);

        statusEnabled = (TextView) findViewById(R.id.status_enabled);
        statusBoot = (TextView) findViewById(R.id.status_boot);
        statusEpg = (TextView) findViewById(R.id.status_epg);
        statusAgent = (TextView) findViewById(R.id.status_agent);
        tipView = (TextView) findViewById(R.id.tv_tip);
        btnNative = (Button) findViewById(R.id.btn_native);
        btnBoot = (Button) findViewById(R.id.btn_boot);
        btnSync = (Button) findViewById(R.id.btn_sync);
        btnReboot = (Button) findViewById(R.id.btn_reboot);
        btnRefresh = (Button) findViewById(R.id.btn_refresh);
        btnUninstall = (Button) findViewById(R.id.btn_uninstall);

        btnUninstall.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!busy) confirmUninstall(1); }
        });
        btnNative.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (busy) return;
                if (current.enabled) confirmRestore(); else confirmEnable();
            }
        });
        btnBoot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!busy) toggleBoot(); }
        });
        btnSync.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!busy) doTriggerSync(); }
        });
        btnReboot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!busy) confirmReboot(); }
        });
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (!busy) refresh(); }
        });
        btnNative.requestFocus();
        WatchReceiver.schedule(this);
        new Thread(new Runnable() {
            @Override public void run() {
                // 用户打开应用说明没有要卸载，撤销上一次残留的卸载许可，恢复防卸载守护。
                try { LocalAdbShell.exec("rm -f " + SwitchManager.DIR + "/uninstall.allow 2>/dev/null; true", 3000); } catch (Exception ignored) {}
                AgentManager.ensureStarted(getApplicationContext());
            }
        }, "mytv-agent-start").start();
        refresh();
    }

    private void confirmUninstall(final int step) {
        String title;
        String message;
        String positive;
        if (step == 1) {
            title = "卸载本软件（1/3）";
            message = "卸载后，原生 IP直播开关、开机通道和频道/节目单自动同步都将停止，直播助手相关功能会失效。\n\n确定要继续卸载吗？";
            positive = "继续";
        } else if (step == 2) {
            title = "再次确认卸载（2/3）";
            message = "这是第 2 次确认：卸载后需要重新安装才能恢复本软件。\n\n确认继续？";
            positive = "我确认继续";
        } else {
            title = "最后确认卸载（3/3）";
            message = "这是最后 1 次确认：点击「确认卸载」后将立即移除本软件，操作不可撤销。";
            positive = "确认卸载";
        }
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton(positive, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) {
                        if (step < 3) confirmUninstall(step + 1); else doUninstall();
                    }
                }).show();
    }

    private void doUninstall() {
        setBusy(true);
        tipView.setText("正在卸载…");
        new Thread(new Runnable() {
            @Override public void run() {
                String out = "";
                try {
                    LocalAdbShell.exec("echo 1 > " + SwitchManager.DIR + "/uninstall.allow; chmod 644 " + SwitchManager.DIR + "/uninstall.allow 2>/dev/null; true", 6000);
                    AgentManager.stop(2000);
                    // pm uninstall 会结束本应用进程，放到 root shell 后台执行，避免结果还没返回连接就被系统掐断。
                    LocalAdbShell.exec("( /system/bin/pm uninstall " + SwitchManager.PACKAGE + " > " + SwitchManager.DIR + "/uninstall.log 2>&1 ) >/dev/null 2>&1 &", 3000);
                    Thread.sleep(2200);
                    out = LocalAdbShell.exec("cat " + SwitchManager.DIR + "/uninstall.log 2>/dev/null", 3000);
                } catch (Throwable ignored) {
                }
                final String result = out;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (result != null && result.contains("Success")) {
                            Toast.makeText(MainActivity.this, "已卸载", Toast.LENGTH_SHORT).show();
                            finish();
                            return;
                        }
                        setBusy(false);
                        Toast.makeText(MainActivity.this, "自动卸载失败，改由系统卸载确认", Toast.LENGTH_LONG).show();
                        try {
                            Intent i = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + SwitchManager.PACKAGE));
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                        } catch (Throwable t) {
                            tipView.setText("卸载失败：" + (result == null || result.trim().length() == 0 ? t.getMessage() : result.trim()));
                        }
                    }
                });
            }
        }, "mytv-uninstall").start();
    }

    private void refresh() {
        setBusy(true);
        SwitchManager.get().status(new SwitchManager.Callback() {
            @Override public void onDone(Object result, String error) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        setBusy(false);
                        if (error != null) { tipView.setText("读取状态失败：" + error); return; }
                        current = (SwitchManager.Status) result;
                        render();
                    }
                });
            }
        });
    }

    private void render() {
        if (!current.root) {
            statusEnabled.setText("无法取得 root 权限");
            statusEnabled.setTextColor(Color.parseColor("#F87171"));
            statusAgent.setText("未检测");
            statusAgent.setTextColor(Color.parseColor("#F87171"));
            btnNative.setEnabled(false);
            btnBoot.setEnabled(false);
            btnSync.setEnabled(false);
            btnReboot.setEnabled(false);
            tipView.setText("这台电视需要本机 root adbd 才能切换原生功能，请确认系统未关闭调试。");
            return;
        }
        btnNative.setEnabled(true);
        btnReboot.setEnabled(true);
        btnSync.setEnabled(current.enabled);
        if (current.enabled) {
            statusEnabled.setText("已开启（原生界面播放）");
            statusEnabled.setTextColor(Color.parseColor("#4ADE80"));
            btnNative.setText("一键还原原厂");
        } else {
            statusEnabled.setText("未开启");
            statusEnabled.setTextColor(Color.parseColor("#F87171"));
            btnNative.setText("开启原生 IP直播");
        }

        if (!current.enabled) {
            statusBoot.setText("需先开启原生 IP直播");
            statusBoot.setTextColor(Color.parseColor("#94A3B8"));
            btnBoot.setText("开机通道：原厂方式");
            btnBoot.setEnabled(false);
        } else if (current.bootIplive) {
            statusBoot.setText("IP直播（已写入系统开机源）");
            statusBoot.setTextColor(Color.parseColor("#4ADE80"));
            btnBoot.setText("开机通道：取消 IP直播");
            btnBoot.setEnabled(true);
        } else {
            statusBoot.setText("原厂开机源（按电视原设置）");
            statusBoot.setTextColor(Color.parseColor("#FBBF24"));
            btnBoot.setText("开机通道：设为 IP直播");
            btnBoot.setEnabled(true);
        }

        if (current.enabled && current.channels > 0) {
            String msg = current.syncMessage != null && current.syncMessage.length() > 0 ? " · " + current.syncMessage : "";
            statusEpg.setText("原生频道库 " + current.channels + " 个频道" + msg);
            statusEpg.setTextColor(Color.parseColor("#F1F5F9"));
        } else if (current.enabled) {
            statusEpg.setText("已启用 · 等待首次同步");
            statusEpg.setTextColor(Color.parseColor("#FBBF24"));
        } else {
            statusEpg.setText("原厂频道库");
            statusEpg.setTextColor(Color.parseColor("#94A3B8"));
        }

        if (current.agentRunning) {
            statusAgent.setText("本机服务运行中" + (current.agentVersion != null && current.agentVersion.length() > 0 ? " · " + current.agentVersion : ""));
            statusAgent.setTextColor(Color.parseColor("#4ADE80"));
        } else if (current.enabled) {
            statusAgent.setText("本机服务未运行");
            statusAgent.setTextColor(Color.parseColor("#F87171"));
        } else {
            statusAgent.setText("未启用");
            statusAgent.setTextColor(Color.parseColor("#94A3B8"));
        }
        tipView.setText("原厂备份永久保留：点「一键还原原厂」切回正常电视，之后随时可再点「开启原生 IP直播」切回直播助手。");
    }

    private void confirmEnable() {
        new AlertDialog.Builder(this)
                .setTitle("开启原生 IP直播")
                .setMessage("将启用酷开原生 IP直播，替换为本机服务自动更新的频道与节目单，并自动备份原厂文件（还原时用于切回原厂）。\n\n需要重启电视后生效，是否继续？")
                .setNegativeButton("取消", null)
                .setPositiveButton("开启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { doEnable(); }
                }).show();
    }

    private void confirmRestore() {
        new AlertDialog.Builder(this)
                .setTitle("一键还原原厂")
                .setMessage("将还原原始配置、原始频道库、原始插件、原始直播助手白名单和原厂开机源，关闭直播助手。\n\n原厂备份会保留，之后可随时再点「开启原生 IP直播」切回来。需要重启电视后生效，确定还原吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("一键还原", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { doRestore(); }
                }).show();
    }

    private void doEnable() {
        setBusy(true);
        tipView.setText("正在写入原生配置和频道库…");
        SwitchManager.get().enableNative(this, new SwitchManager.Callback() {
            @Override public void onDone(Object result, String error) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        setBusy(false);
                        if (error != null) { showError("开启失败", error); return; }
                        current = (SwitchManager.Status) result;
                        render();
                        askReboot("原生 IP直播已开启，重启电视后生效。是否现在重启？");
                    }
                });
            }
        });
    }

    private void doRestore() {
        setBusy(true);
        tipView.setText("正在还原原厂配置、频道库、插件与白名单…");
        SwitchManager.get().restoreFactory(new SwitchManager.Callback() {
            @Override public void onDone(Object result, String error) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        setBusy(false);
                        if (error != null) { showError("还原失败", error); return; }
                        current = (SwitchManager.Status) result;
                        render();
                        askReboot("已恢复原厂功能，重启电视后生效。是否现在重启？");
                    }
                });
            }
        });
    }

    private void doTriggerSync() {
        if (!current.enabled) {
            Toast.makeText(this, "请先开启原生 IP直播", Toast.LENGTH_SHORT).show();
            return;
        }
        setBusy(true);
        SwitchManager.get().triggerSync(new SwitchManager.Callback() {
            @Override public void onDone(Object result, String error) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        setBusy(false);
                        if (error != null) { showError("提交同步失败", error); return; }
                        current = (SwitchManager.Status) result;
                        render();
                        Toast.makeText(MainActivity.this, "已提交同步任务", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void toggleBoot() {
        if (!current.enabled) {
            Toast.makeText(this, "请先开启原生 IP直播", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean want = !current.bootIplive;
        setBusy(true);
        SwitchManager.get().setBootIplive(want, new SwitchManager.Callback() {
            @Override public void onDone(Object result, String error) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        setBusy(false);
                        if (error != null) { showError("设置开机通道失败", error); return; }
                        current = (SwitchManager.Status) result;
                        render();
                        Toast.makeText(MainActivity.this,
                                want ? "已写入系统开机源：IP直播，下次开机生效" : "已恢复原厂开机源，下次开机生效",
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        });
    }

    private void confirmReboot() {
        new AlertDialog.Builder(this)
                .setTitle("重启电视")
                .setMessage("确定立即重启电视吗？")
                .setNegativeButton("取消", null)
                .setPositiveButton("重启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { confirmRebootNow(); }
                }).show();
    }

    private void askReboot(String message) {
        new AlertDialog.Builder(this)
                .setTitle("需要重启生效")
                .setMessage(message)
                .setNegativeButton("稍后", null)
                .setPositiveButton("立即重启", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface dialog, int which) { confirmRebootNow(); }
                }).show();
    }

    private void confirmRebootNow() {
        tipView.setText("正在重启电视…");
        SwitchManager.get().reboot(new SwitchManager.Callback() {
            @Override public void onDone(Object result, String error) { }
        });
        Toast.makeText(this, "正在重启电视…", Toast.LENGTH_SHORT).show();
    }

    private void showError(String title, String error) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(error)
                .setPositiveButton("知道了", null)
                .show();
        refresh();
    }

    private void setBusy(boolean value) {
        busy = value;
        btnNative.setEnabled(!value && current.root);
        btnBoot.setEnabled(!value && current.root && current.enabled);
        btnSync.setEnabled(!value && current.root && current.enabled);
        btnReboot.setEnabled(!value && current.root);
        btnRefresh.setEnabled(!value);
        if (btnUninstall != null) btnUninstall.setEnabled(!value);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!busy && current != null) refresh();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}