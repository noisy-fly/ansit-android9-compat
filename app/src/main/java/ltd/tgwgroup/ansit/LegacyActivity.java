package ltd.tgwgroup.ansit;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;

public final class LegacyActivity extends Activity {
    private static final int CAPTURE_REQUEST = 1;
    private EditText address;
    private EditText key;
    private EditText model;
    private TextView status;
    private TextView result;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (getResources().getDisplayMetrics().density * 16f);
        page.setPadding(padding, padding, padding, padding);

        TextView title = new TextView(this);
        title.setText("AnsIt 兼容版");
        title.setTextSize(24f);
        page.addView(title);

        status = new TextView(this);
        status.setTextSize(14f);
        page.addView(status);

        TextView info = new TextView(this);
        info.setText("保存接口后授权屏幕捕获。长按右上角电池图标约 3 秒并松开，可开始解答；也可以点击通知。答案显示在通知中。截图会发送到您填写的模型接口，受保护内容可能显示为空白。");
        page.addView(info);

        CheckBox touch = new CheckBox(this);
        touch.setText("启用电池图标长按（需 Root；变更后重新启动服务）");
        touch.setChecked(getSharedPreferences("compat", 0).getBoolean("battery_hold", true));
        touch.setOnCheckedChangeListener((button, enabled) ->
                getSharedPreferences("compat", 0).edit().putBoolean("battery_hold", enabled).apply());
        page.addView(touch);

        address = field(page, "接口地址，例如 https://example.com/v1", false);
        key = field(page, "API Key", true);
        model = field(page, "支持图片输入的模型名称", false);
        try {
            ApiConfig config = ApiConfig.read(new File(getFilesDir(), ApiConfig.FILE_NAME));
            address.setText(config.address);
            key.setText(config.key);
            model.setText(config.model);
        } catch (Exception ignored) {
        }

        button(page, "保存配置", v -> saveConfig());
        button(page, "授权并启动", v -> {
            if (!saveConfig()) return;
            MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(manager.createScreenCaptureIntent(), CAPTURE_REQUEST);
        });
        button(page, "停止", v -> {
            stopService(new Intent(this, LegacyService.class));
            showResult();
        });
        button(page, "打开测试页面", v -> startActivity(new Intent(this, LegacyDemoActivity.class)));
        button(page, "刷新结果", v -> showResult());

        result = new TextView(this);
        result.setTextSize(16f);
        result.setTextIsSelectable(true);
        page.addView(result);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
    }

    private EditText field(LinearLayout page, String hint, boolean secret) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setHint(hint);
        if (secret) field.setInputType(129);
        page.addView(field);
        return field;
    }

    private void button(LinearLayout page, String text, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(action);
        page.addView(button);
    }

    private boolean saveConfig() {
        try {
            ApiConfig config = new ApiConfig(
                    address.getText().toString(),
                    key.getText().toString(),
                    model.getText().toString());
            PrivateSettings.write(new File(getFilesDir(), ApiConfig.FILE_NAME), config.json());
            Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show();
            return true;
        } catch (Exception error) {
            String message = (error instanceof ApiConfig.Invalid) ? error.getMessage() : "保存失败，请重试";
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    @Override
    protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (request != CAPTURE_REQUEST) return;
        if (code != RESULT_OK || data == null) {
            Toast.makeText(this, "未授权屏幕捕获", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent start = new Intent(this, LegacyService.class)
                .setAction(LegacyService.START)
                .putExtra("resultCode", code)
                .putExtra("resultData", data);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(start);
        } else {
            startService(start);
        }
        Toast.makeText(this, "已启动，请从通知栏操作", Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        showResult();
    }

    private void showResult() {
        if (status != null) {
            String stateText = LegacyService.running
                    ? "状态：运行中（" + LegacyService.touchStatus + "）"
                    : "状态：未运行";
            status.setText(stateText);
        }
        if (result != null) {
            String saved = getSharedPreferences(LegacyService.PREFS, 0)
                    .getString(LegacyService.PREF_LAST_RESULT, LegacyService.lastResult);
            result.setText("最近结果：\n" + (saved == null ? LegacyService.lastResult : saved));
        }
    }
}
