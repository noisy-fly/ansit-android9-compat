package ltd.tgwgroup.ansit;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

public final class LegacyDemoActivity extends Activity {
    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setText("AnsIt 截图测试页面\n\n请点击通知；若通知栏仍展开，请收起通知栏。\n\n测试内容：1 + 1 = ?");
        text.setTextSize(24f);
        text.setGravity(Gravity.CENTER);
        text.setPadding(24, 24, 24, 24);
        setContentView(text);
    }
}
