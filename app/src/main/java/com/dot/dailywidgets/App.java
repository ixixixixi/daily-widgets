package com.dot.dailywidgets;

import android.app.Application;
import android.content.pm.PackageInfo;

public final class App extends Application {
    // 앱 소유 작업 스레드 (v1.1.11): 액티비티 수명과 분리한다. 종전에는
    // MainActivity가 자기 executor를 onDestroy에서 shutdown해서, OCR·저장
    // 콜백이 그 뒤에 도착하면 RejectedExecutionException으로 죽을 수 있었다.
    // 이 executor는 종료하지 않으므로 콜백은 언제 와도 안전하게 등록된다.
    private static volatile java.util.concurrent.ExecutorService WORKER;
    static java.util.concurrent.ExecutorService worker() {
        java.util.concurrent.ExecutorService w = WORKER;
        if (w == null) {
            synchronized (App.class) {
                if (WORKER == null) WORKER = java.util.concurrent.Executors.newSingleThreadExecutor();
                w = WORKER;
            }
        }
        return w;
    }

    /** ContentProvider 초기화(ML Kit·Firebase·androidx.startup)는 Application.onCreate보다
     *  먼저 돌아서, onCreate에서 핸들러를 달면 그 단계의 크래시는 로그에 안 남는다.
     *  attachBaseContext는 프로바이더 초기화보다 먼저 실행되므로 여기서 먼저 단다. */
    @Override protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        try { AppLog.init(this); } catch (Throwable ignored) {}
    }

    @Override public void onCreate() {
        super.onCreate();
        AppLog.init(this);
        String v = "?";
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            v = pi.versionName + " (" + pi.getLongVersionCode() + ")";
        } catch (Throwable ignored) {}
        AppLog.log(this, "APP START version=" + v);
        // 자정 리셋 알람은 앱이 한 번이라도 실행되면 걸어 둔다 (위젯 활성화·
        // 재부팅·시간 변경 때도 다시 건다).
        try { Widgets.scheduleMidnight(this); } catch (Throwable ignored) {}
        // 주차 자동 감지를 켜 둔 경우 활동 인식 전이 등록을 유지한다
        // (재부팅 뒤 프로세스가 다시 뜨면 여기서 복구된다, v1.1.20).
        try { if (AutoPark.enabled(this)) AutoPark.register(this); }
        catch (Throwable ignored) {}
    }
}
