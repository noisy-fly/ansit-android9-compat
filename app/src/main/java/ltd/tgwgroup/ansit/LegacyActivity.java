package ltd.tgwgroup.ansit;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LegacyActivity extends Activity {
    private static final int CAPTURE_REQUEST = 1;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService probeExecutor = Executors.newSingleThreadExecutor();
    private volatile LlmCall activeProbe;

    private EditText address;
    private EditText key;
    private EditText model;
    private EditText promptInput;
    private CheckBox searchEnabled;
    private EditText searchKey;
    private Button verifyButton;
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
        info.setText("保存接口后授权屏幕捕获。长按右上角电池图标约 3 秒并松开，可立即截图解答；也可以点击通知。答案显示在通知中。截图会发送到您填写的模型接口，受保护内容可能显示为空白。");
        page.addView(info);

        CheckBox touch = new CheckBox(this);
        touch.setText("启用电池图标长按（需 Root；变更后点击“授权并启动”立即生效）");
        touch.setChecked(getSharedPreferences(LegacyService.PREFS, 0).getBoolean(LegacyService.PREF_BATTERY_HOLD, true));
        touch.setOnCheckedChangeListener((button, enabled) ->
                getSharedPreferences(LegacyService.PREFS, 0).edit().putBoolean(LegacyService.PREF_BATTERY_HOLD, enabled).apply());
        page.addView(touch);

        address = field(page, "接口地址，例如 https://example.com/v1", false);
        key = field(page, "API Key", true);
        model = field(page, "支持图片输入的模型名称", false);
        promptInput = field(page, "自定义答题提示词（留空使用默认：只回答答案）", false);
        promptInput.setSingleLine(false);
        promptInput.setMaxLines(3);

        searchEnabled = new CheckBox(this);
        searchEnabled.setText("启用 DeepSeek 联网搜索（需模型支持工具调用）");
        page.addView(searchEnabled);
        searchKey = field(page, "DeepSeek 搜索 API Key（留空则复用上方 API Key）", true);

        loadSavedConfigs();

        button(page, "保存配置", v -> saveConfig());
        verifyButton = button(page, "测试模型（识图/工具自检）", v -> verifyModel());
        button(page, "授权并启动", v -> {
            if (!saveConfig()) return;
            MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(manager.createScreenCaptureIntent(), CAPTURE_REQUEST);
        });
        button(page, "停止", v -> {
            stopService(new Intent(this, LegacyService.class));
            showResult();
        });
        button(page, "刷新结果", v -> showResult());

        result = new TextView(this);
        result.setTextSize(16f);
        result.setTextIsSelectable(true);
        page.addView(result);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        setContentView(scroll);
    }

    private void loadSavedConfigs() {
        try {
            ApiConfig config = ApiConfig.read(new File(getFilesDir(), ApiConfig.FILE_NAME));
            address.setText(config.address);
            key.setText(config.key);
            model.setText(config.model);
        } catch (Exception ignored) {
        }
        try {
            AnswerPromptConfig prompt = AnswerPromptConfig.read(new File(getFilesDir(), AnswerPromptConfig.FILE_NAME));
            if (!prompt.text().isEmpty()) {
                promptInput.setText(prompt.text());
            }
        } catch (Exception ignored) {
        }
        try {
            SearchConfig search = SearchConfig.read(new File(getFilesDir(), SearchConfig.FILE_NAME));
            searchEnabled.setChecked(search.enabled);
            if (!search.key.isEmpty()) {
                searchKey.setText(search.key);
            }
        } catch (Exception ignored) {
        }
    }

    private EditText field(LinearLayout page, String hint, boolean secret) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setHint(hint);
        if (secret) field.setInputType(129);
        page.addView(field);
        return field;
    }

    private Button button(LinearLayout page, String text, View.OnClickListener action) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(action);
        page.addView(button);
        return button;
    }

    private boolean saveConfig() {
        try {
            ApiConfig config = new ApiConfig(
                    address.getText().toString(),
                    key.getText().toString(),
                    model.getText().toString());
            AnswerPromptConfig prompt = new AnswerPromptConfig(promptInput.getText().toString());
            boolean enableSearch = searchEnabled.isChecked();
            String rawSearchKey = searchKey.getText().toString().trim();
            if (enableSearch && rawSearchKey.isEmpty()) {
                rawSearchKey = config.key;
            }
            SearchConfig search = new SearchConfig(enableSearch, rawSearchKey);

            PrivateSettings.write(new File(getFilesDir(), ApiConfig.FILE_NAME), config.json());
            PrivateSettings.write(new File(getFilesDir(), AnswerPromptConfig.FILE_NAME), prompt.json());
            PrivateSettings.write(new File(getFilesDir(), SearchConfig.FILE_NAME), search.json());

            String notice = config.address.toLowerCase(java.util.Locale.ROOT).startsWith("http://")
                    ? "配置已保存（注意：当前使用明文 HTTP）"
                    : "配置已保存";
            Toast.makeText(this, notice, Toast.LENGTH_SHORT).show();
            return true;
        } catch (Exception error) {
            String message = (error instanceof ApiConfig.Invalid
                    || error instanceof SearchConfig.Invalid
                    || error instanceof IllegalArgumentException)
                    ? error.getMessage()
                    : "保存失败，请重试";
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            return false;
        }
    }

    private void verifyModel() {
        if (!saveConfig()) return;
        verifyButton.setEnabled(false);
        verifyButton.setText("正在自检模型…");
        boolean requireTools = searchEnabled.isChecked();
        probeExecutor.execute(() -> {
            LlmCall call = new LlmCall();
            activeProbe = call;
            String outcome;
            try {
                ApiConfig config = ApiConfig.read(new File(getFilesDir(), ApiConfig.FILE_NAME));
                call.limitSeconds(45);
                VisionProbe probe = VisionProbe.create();
                call.verifyModel(config, probe, requireTools);
                outcome = requireTools
                        ? "模型自检通过：支持图片输入与工具调用"
                        : "模型自检通过：支持图片输入";
            } catch (CancellationException cancelled) {
                return;
            } catch (Exception error) {
                outcome = (error instanceof LlmCall.Failure || error instanceof ApiConfig.Invalid)
                        ? "模型自检失败：" + error.getMessage()
                        : "模型自检失败，请检查接口和网络";
            } finally {
                if (activeProbe == call) activeProbe = null;
            }
            String finalOutcome = outcome;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                verifyButton.setEnabled(true);
                verifyButton.setText("测试模型（识图/工具自检）");
                if (status != null) status.setText(finalOutcome);
                Toast.makeText(this, finalOutcome, Toast.LENGTH_LONG).show();
            });
        });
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

    @Override
    protected void onDestroy() {
        LlmCall probe = activeProbe;
        if (probe != null) probe.cancel();
        probeExecutor.shutdownNow();
        super.onDestroy();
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
