package com.dot.dailywidgets;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 메인 화면을 거치지 않는 로그 전용 액티비티 (런처에 별도 아이콘 "생활 위젯 로그").
 *  MainActivity가 크래시로 열리지 않아도 이 화면은 app.log를 보여주고 공유할 수 있다.
 *  의존성을 AppLog(파일 읽기) 하나로 최소화해서, 메인 화면 쪽 코드가 깨져 있어도
 *  이 액티비티는 영향을 받지 않게 한다. */
public final class LogActivity extends Activity {
    private TextView body;
    private Button fold;
    private boolean showAll = false;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        try { AppLog.init(this); AppLog.log(this, "LogActivity 열림"); } catch (Throwable ignored) {}
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(32, 32, 32, 32);

        TextView title = new TextView(this);
        title.setText("생활 위젯 로그");
        title.setTextSize(20);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        root.addView(title);

        LinearLayout row = new LinearLayout(this);
        Button share = new Button(this);
        share.setText("로그 공유");
        share.setOnClickListener(v -> share());
        row.addView(share);
        Button reload = new Button(this);
        reload.setText("새로고침");
        reload.setOnClickListener(v -> show());
        row.addView(reload);
        Button clear = new Button(this);
        clear.setText("지우기");
        clear.setOnClickListener(v -> { AppLog.clear(this); show(); });
        row.addView(clear);
        root.addView(row);

        // 접기/펼치기 (v1.1.14): 기본은 최근 200줄만, 펼치면 전체.
        fold = new Button(this);
        fold.setOnClickListener(v -> { showAll = !showAll; show(); });
        root.addView(fold);

        ScrollView sc = new ScrollView(this);
        body = new TextView(this);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextSize(14);
        body.setTextIsSelectable(true);
        sc.addView(body);
        root.addView(sc);
        setContentView(root);
        show();
    }

    private void show() {
        try {
            // 최신이 위 (v1.1.14): 위에서 바로 확인·복사할 수 있게 뒤집어 보여준다.
            String disp = AppLog.newestFirst(AppLog.read(this), showAll ? 0 : 200);
            body.setText(disp.length() > 50_000 ? disp.substring(0, 50_000) : disp);
            if (fold != null) fold.setText(showAll ? "최근 로그만 보기" : "이전 로그 펼치기");
        } catch (Throwable e) {
            body.setText("(로그를 읽지 못했어요: " + e + ")");
        }
    }

    private void share() {
        try {
            Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "생활 위젯 로그")
                .putExtra(Intent.EXTRA_TEXT, AppLog.read(this));
            startActivity(Intent.createChooser(s, "로그 공유"));
        } catch (Throwable e) {
            Toast.makeText(this, "공유를 열지 못했어요.", Toast.LENGTH_SHORT).show();
        }
    }
}
