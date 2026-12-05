package com.dot.dailywidgets;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 앱 내부 저장소(files/app.log)에 남기는 간단한 파일 로그.
 *  크래시 스택트레이스까지 남겨 다음 장애 때 원인을 확정하기 위한 용도다.
 *  로그 자체가 앱을 죽이면 안 되므로 모든 메서드는 예외를 삼킨다. */
final class AppLog {
    private static final long MAX_BYTES = 200_000;
    private static final long KEEP_BYTES = 100_000;
    private static File file;
    private static boolean handlerInstalled;

    private AppLog() {}

    static synchronized void init(Context c) {
        try {
            if (file == null) file = new File(c.getFilesDir(), "app.log");
            if (!handlerInstalled) {
                handlerInstalled = true;
                final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
                Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
                    append("CRASH thread=" + t.getName() + "\n" + stack(e));
                    if (prev != null && prev != Thread.getDefaultUncaughtExceptionHandler()) prev.uncaughtException(t, e);
                });
            }
        } catch (Throwable ignored) {}
    }

    static void log(Context c, String msg) {
        try { init(c); append(msg); } catch (Throwable ignored) {}
    }

    static void log(Context c, String msg, Throwable e) {
        try { init(c); append(msg + "\n" + stack(e)); } catch (Throwable ignored) {}
    }

    private static String stack(Throwable e) {
        try {
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            return sw.toString().trim();
        } catch (Throwable ignored) { return String.valueOf(e); }
    }

    private static synchronized void append(String msg) {
        if (file == null) return;
        try {
            String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.KOREA).format(new Date());
            byte[] line = (ts + " " + msg + "\n").getBytes("UTF-8");
            try (FileOutputStream out = new FileOutputStream(file, true)) { out.write(line); }
            trim();
        } catch (Throwable ignored) {}
    }

    /** 파일이 MAX_BYTES를 넘으면 마지막 KEEP_BYTES만 남긴다 (줄 경계에서 자름). */
    private static void trim() {
        try {
            if (file.length() <= MAX_BYTES) return;
            byte[] all = readBytes(file);
            int start = (int) Math.max(0, all.length - KEEP_BYTES);
            while (start < all.length && all[start] != '\n') start++;
            if (start < all.length) start++;
            try (FileOutputStream out = new FileOutputStream(file, false)) {
                out.write(all, start, all.length - start);
            }
        } catch (Throwable ignored) {}
    }

    private static byte[] readBytes(File f) throws java.io.IOException {
        byte[] buf = new byte[(int) f.length()];
        int off = 0;
        try (FileInputStream in = new FileInputStream(f)) {
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
        }
        // 읽는 도중 파일이 줄었으면 실제 읽은 만큼만 돌려준다 (뒤쪽 NUL 패딩 방지).
        return off == buf.length ? buf : java.util.Arrays.copyOf(buf, off);
    }

    // read/clear도 append와 같은 락으로 보호한다 (v1.1.11 — 동시 trim과 겹쳐
    // 로그가 손상되거나 NUL이 섞이던 문제).
    static synchronized String read(Context c) {
        try {
            init(c);
            if (file == null || !file.isFile() || file.length() == 0) return "(로그 없음)";
            return new String(readBytes(file), "UTF-8");
        } catch (Throwable e) { return "(로그를 읽지 못했어요: " + e + ")"; }
    }

    /** 표시용 변환 (v1.1.14): 최신 줄이 위로 오게 뒤집는다. 로그 화면에서
     *  최신 기록을 한참 스크롤하지 않고 위에서 바로 확인·복사하기 위한 것.
     *  maxLines>0이면 최신 maxLines줄만, 0 이하이면 전부 뒤집는다. */
    static String newestFirst(String all,int maxLines) {
        if (all == null || all.isEmpty()) return all;
        String[] lines = all.split("\n");
        StringBuilder sb = new StringBuilder(all.length());
        int count = 0;
        for (int i = lines.length - 1; i >= 0; i--) {
            if (i == lines.length - 1 && lines[i].isEmpty()) continue; // 말미 빈 줄
            if (maxLines > 0 && count >= maxLines) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(lines[i]);
            count++;
        }
        return sb.toString();
    }

    static synchronized void clear(Context c) {
        try { init(c); if (file != null && file.exists()) file.delete(); } catch (Throwable ignored) {}
    }
}
